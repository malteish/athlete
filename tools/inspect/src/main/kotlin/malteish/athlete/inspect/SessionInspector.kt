package malteish.athlete.inspect

import kotlin.math.abs
import malteish.athlete.backup.ArchivePaths
import malteish.athlete.hrv.RawStatus
import malteish.athlete.hrv.RrInput
import malteish.athlete.hrv.RrNotification
import malteish.athlete.hrv.Span
import malteish.athlete.hrv.analyseHrv
import malteish.athlete.recording.CorrectionField
import malteish.athlete.recording.CorrectionLayer
import malteish.athlete.recording.EventType
import malteish.athlete.recording.Interval
import malteish.athlete.recording.SessionCommand
import malteish.athlete.recording.SessionState
import malteish.athlete.recording.SessionStateMachine
import malteish.athlete.recording.TrackBuilder
import malteish.athlete.recording.TrackFilterParams
import malteish.athlete.recording.TrackSummary
import malteish.athlete.recording.covers
import malteish.athlete.recording.haversineM
import malteish.athlete.recording.hrStats
import malteish.athlete.recording.totalMs

/** Per-session results: grouped figures for the report, plus the per-fix filter decisions for the CSV dump. */
class SessionResult(
    val data: SessionData,
    val stats: LinkedHashMap<String, Any?>,
    val fixDecisions: List<Pair<FixRow, String>>,
    /** Distance filter version of [fixDecisions]. */
    val filterVersion: Int,
)

/**
 * Checks 2 to 6 for one session. Figures go into the returned stats; anything suspicious into [f].
 * Thresholds are deliberately simple and named, so a finding can be traced back to the rule that raised it.
 */
class SessionInspector(
    private val s: SessionData,
    private val f: Findings,
    /** Called before each check runs; tests use it to make a check fail. */
    private val beforeCheck: (check: String, sessionId: String) -> Unit = { _, _ -> },
) {
    private val stats = LinkedHashMap<String, Any?>()
    private var fixDecisions: List<Pair<FixRow, String>> = emptyList()

    /** GPS figures, gap wording and the CSV use the build's current filter, as the app does for new summaries. */
    private val filter: TrackFilterParams = TrackVersions.default

    fun run(): SessionResult {
        group("overview") { overview() }
        group("session") { sessionState() }
        val recorded = !s.manual
        group("sequence", recorded) { sequence() }
        group("rawFiles", recorded) { rawCounters() }
        group("time", recorded) { time() }
        group("gps", recorded && (s.outdoor || s.fixes.isNotEmpty())) { gps() }
        // Raw strap frames (ECG, accelerometer) show a strap was in use even when the session row names no sensor.
        group("heartRate", recorded && (s.hr.isNotEmpty() || s.row.str("sensor_id") != null || s.rawFiles.isNotEmpty())) { heartRate() }
        group("rawContinuity", recorded && s.rawFiles.isNotEmpty()) { s.rawFiles.map { rawContinuity(it) } }
        group("summary") { summary() }
        return SessionResult(s, stats, fixDecisions, filter.version)
    }

    /**
     * Runs check [name] only when every input it reads ([CHECK_INPUTS], the one list for both this gate and the
     * message) was recovered completely. After archive damage a missing row would otherwise look like a recording
     * fault (a missing summary, a sequence gap), so such a check is marked "not evaluated" and raises no findings.
     * [applies] is only looked at when the inputs are complete. An exception inside the check is a tool bug: it
     * becomes an ERROR finding and the other checks still run.
     */
    private fun group(name: String, applies: Boolean = true, block: () -> Any?) {
        val inputs = CHECK_INPUTS.getValue(name)
        val missing = inputs.tables.filter { !s.backup.tableComplete(it) }.map { ArchivePaths.table(it) } + (if (inputs.raw) s.rawIncomplete else emptyList())
        if (missing.isNotEmpty()) {
            stats[name] = "not evaluated (archive damaged: ${missing.joinToString()} incomplete)"
            return
        }
        if (!applies) return
        stats[name] = guarded(f, Area.SESSION, "check $name", s.id) {
            beforeCheck(name, s.id)
            block()
        } ?: "failed (tool bug, see the CHECK_FAILED finding)"
    }

    /**
     * The stored track rebuilt from stored rows exactly as the app's `SessionSummaries.trackOf` does: the core replay
     * [TrackBuilder.fromStored] in delivery (sequence) order against the sequence-bounded active spans. A late fix
     * taken during a pause is ignored without breaking the open segment, as in the live recorder.
     */
    private fun storedTrack(params: TrackFilterParams): TrackSummary =
        TrackBuilder.fromStored(s.sport, s.fixes.map { it.fix() }, s.spans, params).summary()

    /** Fixes in the order [TrackBuilder.fromStored] replays them: by sequence number when all have one, else by time. */
    private val replayOrder: List<FixRow> by lazy { if (s.fixes.all { it.seq >= 0 }) s.fixes.sortedBy { it.seq } else s.fixes.sortedBy { it.utcMs } }

    private fun add(sev: Severity, area: Area, code: String, utcMs: Long?, message: String, causes: List<String> = emptyList()) =
        f.add(sev, area, code, s.id, utcMs, message, causes)

    /** Adds the first [max] findings of a kind and one line for the rest, so a broken session cannot flood the report. */
    private fun <T> capped(items: List<T>, max: Int, code: String, area: Area, each: (T) -> Unit) {
        items.take(max).forEach(each)
        if (items.size > max) add(Severity.INFO, area, code, null, "… and ${items.size - max} more findings of kind $code in this session (see the CSV dump).")
    }

    private fun overview() = linkedMapOf(
        "sport" to s.sportName,
        "outdoor" to s.outdoor,
        "manual" to s.manual,
        "state" to s.stateName,
        "start" to iso(s.startUtcMs),
        "end" to iso(s.endUtcMsStored),
        "timeZone" to s.row.str("time_zone"),
        "sensor" to s.row.str("sensor_name"),
        "program" to (s.row.str("program") != null),
        "events" to s.events.size,
        "hrSamples" to s.hr.size,
        "locationFixes" to s.fixes.size,
        "rawChannels" to s.rawFiles.joinToString(", ") { "${it.channel} (${it.frameCount} frames)" },
    )

    // ---------------------------------------------------------------- 6. session state

    private fun sessionState(): Map<String, Any?> {
        if (s.state == null) add(Severity.ERROR, Area.SESSION, "STATE_UNKNOWN", null, "Stored state '${s.stateName}' is not a known session state.")
        if (s.live) {
            add(
                Severity.WARNING, Area.SESSION, "SESSION_ORPHANED", s.lastPersistedUtcMs,
                "State ${s.stateName} in a backup: no recording runs while a backup is made, so this session lost its recorder and has not been marked INTERRUPTED yet.",
                listOf("the process died and the app has not started recording since (the orphan check runs on the next start)", "backup taken while the recorder state was inconsistent"),
            )
        }
        if (s.state == SessionState.FINISHED && s.endUtcMsStored == null) {
            add(Severity.ERROR, Area.SESSION, "END_MISSING", null, "Finished session without an end time.")
        }
        if (s.endUtcMsStored != null && s.endUtcMsStored < s.startUtcMs) {
            add(Severity.ERROR, Area.SESSION, "END_BEFORE_START", s.endUtcMsStored, "End ${iso(s.endUtcMsStored)} lies before the start.", listOf("wall clock set back between start and end"))
        }
        // Replay the stored events through the state machine the recorder uses.
        var state: SessionState? = null
        val problems = mutableListOf<Pair<Ev, SessionState?>>()
        for (e in s.events) {
            val command = when (e.eventType) {
                EventType.START -> { if (state != null) problems += e to state; state = SessionState.RECORDING; null }
                EventType.PAUSE -> SessionCommand.PAUSE
                EventType.RESUME -> SessionCommand.RESUME
                EventType.STOP -> SessionCommand.STOP
                EventType.INTERRUPTED -> SessionCommand.PROCESS_LOST
                EventType.CONTINUE -> SessionCommand.CONTINUE
                null -> { add(Severity.WARNING, Area.SESSION, "EVENT_UNKNOWN", e.utcMs, "Event type '${e.type}' (seq ${e.seq}) is unknown to this tool."); null }
                else -> null
            } ?: continue
            val next = state?.let { SessionStateMachine.next(it, command) }
            if (next == null) problems += e to state else state = next
        }
        capped(problems, 5, "EVENT_ORDER", Area.SESSION) { (e, before) ->
            add(
                Severity.WARNING, Area.SESSION, "EVENT_ORDER", e.utcMs,
                "Event ${e.type} (seq ${e.seq}) is not allowed in state ${before ?: "(none yet)"}.",
                listOf("events from two recorder instances interleaved", "an event lost while the next one was saved"),
            )
        }
        if (s.events.firstOrNull()?.eventType != EventType.START) {
            add(Severity.WARNING, Area.SESSION, "START_MISSING", s.events.firstOrNull()?.utcMs, "The first event is ${s.events.firstOrNull()?.type ?: "missing"}, not START.")
        }
        if (state != null && s.state != null && state != s.state) {
            add(
                Severity.WARNING, Area.SESSION, "STATE_MISMATCH", s.events.lastOrNull()?.utcMs,
                "Events end in state $state, the session row says ${s.state}.",
                listOf("the state was written but the event was lost (or the reverse); they are saved in different transactions"),
            )
        }
        val interruptions = s.eventsOf(EventType.INTERRUPTED).map { i ->
            val cont = s.eventsOf(EventType.CONTINUE).firstOrNull { it.seq > i.seq }
            linkedMapOf("interrupted" to s.rel(i.utcMs), "detail" to i.detail, "continued" to cont?.let { s.rel(it.utcMs) }, "gap" to cont?.let { dur(it.utcMs - i.utcMs) })
        }
        val activeMs = s.active.totalMs()
        val steps = s.eventsOf(EventType.STEP)
        val stepsWhilePaused = steps.count { !s.active.covers(it.utcMs) && !s.active.any { iv -> iv.endMs == it.utcMs } }
        return linkedMapOf(
            "activeIntervals" to s.active.size,
            "active" to dur(activeMs),
            "elapsed" to dur(s.endUtcMs - s.startUtcMs),
            "paused" to dur(s.endUtcMs - s.startUtcMs - activeMs),
            "pauses" to s.eventsOf(EventType.PAUSE).size,
            "interruptions" to interruptions,
            "continuations" to s.eventsOf(EventType.CONTINUE).size,
            "steps" to steps.size,
            "stepsOutsideActiveTime" to stepsWhilePaused,
            "programDone" to s.eventsOf(EventType.PROGRAM_DONE).isNotEmpty(),
            "recoveryMarks" to s.eventsOf(EventType.RECOVERY_START).size,
        )
    }

    // ---------------------------------------------------------------- 2. sequence numbers and raw counters

    private class SeqItem(val seq: Long, val kind: String, val utcMs: Long, val fingerprint: String)

    private fun sequence(): Map<String, Any?> {
        val items = buildList {
            s.events.forEach { add(SeqItem(it.seq, "event ${it.type}", it.utcMs, "e")) }
            s.hr.forEach { add(SeqItem(it.seq, "hr_sample", it.utcMs, "h")) }
            s.fixes.forEach { add(SeqItem(it.seq, "location_fix", it.utcMs, "g")) }
            s.rawFiles.forEach { r ->
                s.frames(r).forEach { fr -> add(SeqItem(fr.seq, "raw ${r.channel}", fr.receivedUtcMs, fr.digest)) }
            }
        }
        if (items.isEmpty()) return linkedMapOf("items" to 0)
        val bySeq = items.groupBy { it.seq }
        val duplicates = HashMap<String, Int>()
        val reused = mutableListOf<List<SeqItem>>()
        for ((_, group) in bySeq) {
            if (group.size < 2) continue
            if (group.all { it.kind == group[0].kind && it.fingerprint == group[0].fingerprint && it.kind.startsWith("raw ") }) {
                duplicates.merge(group[0].kind, group.size - 1, Int::plus)
            } else {
                reused += group
            }
        }
        for ((kind, n) in duplicates) {
            val late = s.eventsOf(EventType.PERSIST_LATE).size
            add(
                Severity.WARNING, Area.RAW, "RAW_DUPLICATE_FRAME", null,
                "$kind: $n frames are stored twice with the same sequence number and content; readers skip the copies.",
                listOf(
                    "a save was retried after the database write failed: the raw append comes first and is repeated on retry" +
                        if (late > 0) " (this session has $late PERSIST_LATE events)" else "",
                ),
            )
        }
        capped(reused, 10, "SEQ_REUSED", Area.RAW) { g ->
            add(
                Severity.ERROR, Area.RAW, "SEQ_REUSED", g.minOf { it.utcMs },
                "Sequence number ${g[0].seq} is used by different items: ${g.joinToString { it.kind }}" +
                    (if (g.all { it.kind == g[0].kind }) " with different payloads." else "."),
                listOf(
                    "after a continuation the next number was taken from a stale maximum (raw file not read, or a damaged raw tail hid the frames that had used it)",
                    "two different raw frames written with the same number (a retry repeats the identical payload, so this is not a retry)",
                ),
            )
        }
        val seqs = bySeq.keys.sorted()
        val gaps = mutableListOf<LongRange>()
        var prev = 0L
        for (q in seqs) {
            if (q > prev + 1) gaps += (prev + 1) until q
            prev = q
        }
        val trimmed = trimmedChannels()
        capped(gaps, 20, "SEQ_GAP", Area.RAW) { g ->
            val before = bySeq[g.first - 1]?.first()
            val after = bySeq[g.last + 1]?.first()
            val count = g.last - g.first + 1
            add(
                Severity.WARNING, Area.RAW, "SEQ_GAP", before?.utcMs ?: after?.utcMs,
                "Sequence numbers ${g.first}..${g.last} ($count) are missing in every table and raw file, between ${before?.kind ?: "start"} at ${s.rel(before?.utcMs)} and ${after?.kind ?: "end"} at ${s.rel(after?.utcMs)}.",
                buildList {
                    if (trimmed.isNotEmpty()) add("raw channel(s) ${trimmed.joinToString()} are shorter than committed: frames of a damaged tail were cut (by the backup or when the session was continued)")
                    add("items were numbered in memory but their batch was never saved while later batches were (the write-ahead journal retries in order, so this is not expected)")
                    add("rows were deleted afterwards")
                },
            )
        }
        val maxSeq = seqs.last()
        val last = s.lastSeq
        if (last != null && last != maxSeq) {
            if (maxSeq > last) {
                val beyond = items.filter { it.seq > last }
                add(
                    Severity.WARNING, Area.RAW, "LAST_SEQ_BEHIND", beyond.minOf { it.utcMs },
                    "session.last_seq is $last but ${beyond.size} items have higher numbers (${beyond.map { it.kind }.distinct().joinToString()}).",
                    listOf(
                        "raw frames are written before the database transaction: the last batch's commit failed or the process died in between",
                        "the session was continued and last_seq not updated",
                    ),
                )
            } else {
                add(
                    Severity.WARNING, Area.RAW, "LAST_SEQ_AHEAD", null,
                    "session.last_seq is $last but the highest stored number is $maxSeq.",
                    listOf("the newest frames were trimmed as a damaged raw tail", "rows were deleted afterwards"),
                )
            }
        }
        return linkedMapOf(
            "items" to items.size,
            "first" to seqs.first(),
            "highest" to maxSeq,
            "lastSeqStored" to last,
            "gaps" to gaps.size,
            "missingNumbers" to gaps.sumOf { it.last - it.first + 1 },
            "duplicateRawFrames" to duplicates.values.sum(),
            "reusedNumbers" to reused.size,
        )
    }

    /** Channels whose archived file is shorter than the byte count committed in raw_stream. */
    private fun trimmedChannels(): List<String> = s.rawRows.mapNotNull { r ->
        val file = s.rawFiles.firstOrNull { it.channel == r.str("channel") } ?: return@mapNotNull null
        val committed = r.long("byte_count") ?: return@mapNotNull null
        if (file.bytes < committed) file.channel else null
    }

    private fun rawCounters(): List<Map<String, Any?>> = s.rawRows.map { r ->
        val channel = r.str("channel")
        val file = s.rawFiles.firstOrNull { it.channel == channel }
        val frames = file?.let { s.frames(it) }.orEmpty()
        val unique = frames.distinctBy { it.seq }
        val committedFrames = r.long("frame_count")
        val committedSamples = r.long("sample_count")
        val committedBytes = r.long("byte_count")
        val total = frames.size.toLong()
        val samples = frames.sumOf { it.samples.toLong() }
        val uniqueSamples = unique.sumOf { it.samples.toLong() }
        if (file != null) {
            // The store counts every appended frame, retry copies included, until the file is reopened on a
            // continuation; reopening restarts from the distinct frames in the file. After a reopen and a later retry
            // the committed count lies anywhere between the distinct and the physical total.
            val reopened = s.eventsOf(EventType.CONTINUE).isNotEmpty()
            fun fits(c: Long?, distinct: Long, physical: Long) = c == physical || c == distinct || (reopened && c != null && c in distinct..physical)
            val framesOk = fits(committedFrames, unique.size.toLong(), total)
            val samplesOk = fits(committedSamples, uniqueSamples, samples)
            val bytesOk = committedBytes == file.bytes
            if (!framesOk || !samplesOk || !bytesOk) {
                val shorter = committedBytes != null && file.bytes < committedBytes
                add(
                    Severity.WARNING, Area.RAW, "RAW_COUNT_MISMATCH", frames.lastOrNull()?.receivedUtcMs,
                    "$channel: raw_stream says $committedFrames frames / $committedSamples samples / $committedBytes bytes, the archived file has " +
                        "$total frames (${unique.size} distinct) / $samples samples / ${file.bytes} bytes.",
                    if (shorter) {
                        listOf(
                            "backup creation trimmed a damaged tail (power loss before the bytes reached storage, or a half-written frame) and kept the valid prefix",
                            "data lost from the file after the count was committed",
                        )
                    } else {
                        listOf(
                            "raw writes precede the database commit: frames of a batch whose commit failed or was cut by a process death are in the file but not counted",
                            "a duplicated frame from a retried save counted differently (the store counts copies until the file is reopened)",
                        )
                    },
                )
            }
            if (r.str("codec") != file.header["codec"]) {
                add(Severity.WARNING, Area.RAW, "RAW_CODEC_MISMATCH", null, "$channel: raw_stream codec ${r.str("codec")}, file header ${file.header["codec"]}.")
            }
            val settings = r.str("settings").orEmpty().split(';').filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
            val headerSettings = file.header.filterKeys { it != "channel" && it != "codec" }
            if (settings != headerSettings) {
                add(
                    Severity.WARNING, Area.RAW, "RAW_SETTINGS_MISMATCH", null,
                    "$channel: settings in raw_stream ($settings) differ from the file header ($headerSettings).",
                    listOf("a continuation reopened the file with other sensor settings; the header keeps the first ones"),
                )
            }
        }
        linkedMapOf(
            "channel" to channel,
            "settings" to r.str("settings"),
            "committedFrames" to committedFrames,
            "fileFrames" to total,
            "distinctFrames" to unique.size,
            "committedSamples" to committedSamples,
            "fileSamples" to samples,
            "committedBytes" to committedBytes,
            "fileBytes" to file?.bytes,
        )
    }

    // ---------------------------------------------------------------- 3. time bases

    private class Anchor(val seq: Long, val utcMs: Long, val elapsedNs: Long, val fromSeq: Long)

    /** CLOCK_ANCHOR events; each covers the items from the START or CONTINUE written just before it. */
    private val anchors: List<Anchor> by lazy {
        val raw = s.eventsOf(EventType.CLOCK_ANCHOR).mapNotNull { e ->
            val parts = e.detail.orEmpty().split(';').associate { it.substringBefore('=') to it.substringAfter('=') }
            val utc = parts["utcMs"]?.toLongOrNull()
            val el = parts["elapsedNs"]?.toLongOrNull()
            if (utc == null || el == null) {
                add(Severity.WARNING, Area.TIME, "ANCHOR_UNREADABLE", e.utcMs, "CLOCK_ANCHOR seq ${e.seq} has an unreadable detail '${e.detail}'.")
                null
            } else {
                e to (utc to el)
            }
        }
        raw.mapIndexed { i, (e, v) ->
            val previous = if (i == 0) Long.MIN_VALUE else raw[i - 1].first.seq
            val opener = s.events.lastOrNull {
                it.seq in (previous + 1) until e.seq && (it.eventType == EventType.START || it.eventType == EventType.CONTINUE)
            }
            Anchor(e.seq, v.first, v.second, opener?.seq ?: e.seq)
        }
    }

    /** The anchor covering [seq]; null for items before the first anchored range (they are not checked). */
    private fun anchorFor(seq: Long): Anchor? = anchors.lastOrNull { it.fromSeq <= seq }

    /** Recorder segment of [seq]: the START or CONTINUE that opened it (a new recorder per process). */
    private fun segmentOf(seq: Long): Long? = s.events.lastOrNull { it.seq <= seq && (it.eventType == EventType.START || it.eventType == EventType.CONTINUE) }?.seq

    private fun expectedUtc(a: Anchor, elapsedNs: Long) = a.utcMs + Math.floorDiv(elapsedNs - a.elapsedNs, 1_000_000L)

    private class Timed(val seq: Long, val utcMs: Long, val elapsedNs: Long)

    private fun time(): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        out["clockAnchors"] = anchors.map { linkedMapOf("seq" to it.seq, "utc" to iso(it.utcMs), "elapsedNs" to it.elapsedNs) }
        if (anchors.isEmpty() && s.events.any { !it.synthetic }) {
            add(Severity.WARNING, Area.TIME, "ANCHOR_MISSING", s.startUtcMs, "No CLOCK_ANCHOR event: wall times cannot be checked against the monotonic clock.")
        }
        // Wall-clock jumps between process starts: within one boot, wall time and monotonic time must advance alike.
        for ((a, b) in anchors.zipWithNext()) {
            if (b.elapsedNs < a.elapsedNs) {
                add(
                    Severity.INFO, Area.TIME, "DEVICE_RESTART", b.utcMs,
                    "The monotonic clock restarted between anchors (seq ${a.seq} → ${b.seq}): the phone was rebooted. Wall-clock continuity across a reboot cannot be checked.",
                )
                continue
            }
            val drift = (b.utcMs - a.utcMs) - (b.elapsedNs - a.elapsedNs) / 1_000_000L
            if (abs(drift) > CLOCK_JUMP_MS) {
                add(
                    Severity.WARNING, Area.TIME, "CLOCK_JUMP", b.utcMs,
                    "Between anchors seq ${a.seq} and ${b.seq} the wall clock moved ${dur(drift)} relative to the monotonic clock. Times after ${s.rel(b.utcMs)} are on a different wall-clock base.",
                    listOf("the system time was changed by hand", "network/GNSS time synchronisation corrected a wrong clock", "a time zone change does not cause this (times are UTC)"),
                )
            }
        }
        val streams = linkedMapOf(
            "event" to s.events.filter { !it.synthetic && it.eventType != EventType.CLOCK_ANCHOR }.map { Timed(it.seq, it.utcMs, it.elapsedNs) },
            "hr_sample" to s.hr.map { Timed(it.seq, it.utcMs, it.elapsedNs) },
            "location_fix" to s.fixes.map { Timed(it.seq, it.utcMs, it.elapsedNs) },
        )
        s.rawFiles.forEach { r -> streams["raw ${r.channel}"] = s.frames(r).distinctBy { it.seq }.map { Timed(it.seq, it.receivedUtcMs, it.receivedElapsedNs) } }
        val residuals = mutableListOf<Map<String, Any?>>()
        for ((kind, items) in streams) {
            if (items.isEmpty()) continue
            // Events take their wall time and monotonic time in two calls, sometimes around a database write; samples,
            // fixes and frames derive their wall time from their own monotonic time, so they must match exactly.
            val limit = if (kind == "event") EVENT_RESIDUAL_MS else 1L
            var worst = 0L
            var over = 0
            var firstOver: Timed? = null
            var backwards = 0
            var worstBack = 0L
            var outside = 0
            var unanchored = 0
            var prev: Timed? = null
            for (t in items) {
                val a = anchorFor(t.seq)
                if (a == null) unanchored++
                if (a != null) {
                    val r = t.utcMs - expectedUtc(a, t.elapsedNs)
                    if (abs(r) > abs(worst)) worst = r
                    if (abs(r) > limit) { over++; if (firstOver == null) firstOver = t }
                }
                val p = prev
                if (p != null && anchorFor(p.seq) === a && t.elapsedNs < p.elapsedNs) {
                    backwards++
                    worstBack = maxOf(worstBack, (p.elapsedNs - t.elapsedNs) / 1_000_000L)
                }
                if (t.utcMs < s.startUtcMs - 1_000 || t.utcMs > s.endUtcMs + 5_000) outside++
                prev = t
            }
            if (over > 0) {
                add(
                    Severity.WARNING, Area.TIME, "CLOCK_RESIDUAL", firstOver?.utcMs,
                    "$kind: $over items whose wall time differs from their anchored monotonic time by more than ${dur(limit)} (worst ${dur(worst)}).",
                    listOf("an item written with a wall time not derived from the session clock", "the wrong CLOCK_ANCHOR applies (items of two processes interleaved)"),
                )
            }
            if (worstBack > OUT_OF_ORDER_MS) {
                add(
                    Severity.WARNING, Area.TIME, "OUT_OF_ORDER", null,
                    "$kind: $backwards times go backwards in sequence order, by up to ${dur(worstBack)}.",
                    if (kind == "location_fix") {
                        listOf("the location provider delivered an older fix late (a fix's time is its measurement time, not its receipt)")
                    } else {
                        listOf("items numbered on receipt in another order than their receipt timestamps were taken (thread scheduling); more than a second is unusual")
                    },
                )
            }
            if (unanchored > 0 && anchors.isNotEmpty()) {
                add(Severity.INFO, Area.TIME, "UNANCHORED", null, "$kind: $unanchored items come before the first clock anchor's recorder segment and are not checked against it.")
            }
            if (outside > 0) {
                add(Severity.WARNING, Area.TIME, "OUTSIDE_SESSION", null, "$kind: $outside items lie outside the session's start and end.", listOf("a clock jump", "items saved after the end time was set"))
            }
            residuals += linkedMapOf("stream" to kind, "items" to items.size, "worstResidual" to dur(worst), "overLimit" to over, "backwardSteps" to backwards, "worstBackwards" to dur(worstBack))
        }
        out["residuals"] = residuals
        out["gpsTime"] = gpsTime()
        out["persistLate"] = persistLate()
        return out
    }

    /** Receiver time (`Location.getTime()`) against the anchored fix time, per provider and clock anchor. */
    private fun gpsTime(): List<Map<String, Any?>> {
        val result = mutableListOf<Map<String, Any?>>()
        val withTime = s.fixes.filter { it.fixTimeUtcMs != null }
        for ((key, group) in withTime.groupBy { (it.provider ?: "?") to anchorFor(it.seq)?.seq }) {
            val offsets = group.map { it.fixTimeUtcMs!! - it.utcMs }
            val med = median(offsets)!!
            val spread = offsets.max() - offsets.min()
            if (abs(med) > GPS_OFFSET_MS) {
                add(
                    Severity.WARNING, Area.TIME, "GPS_TIME_OFFSET", group.first().utcMs,
                    "GPS receiver time and the session clock disagree by ${dur(med)} (median over ${group.size} fixes of provider ${key.first}). This shows that the two clocks differ, not which one is wrong.",
                    listOf(
                        "the phone's wall clock was off when the session clock was anchored; the anchor keeps that offset for the whole recorder segment",
                        "the receiver had not resolved GNSS time yet",
                    ),
                )
            }
            if (spread > GPS_OFFSET_MS) {
                val jump = group.zipWithNext().maxBy { (a, b) -> abs((b.fixTimeUtcMs!! - b.utcMs) - (a.fixTimeUtcMs!! - a.utcMs)) }
                add(
                    Severity.WARNING, Area.TIME, "GPS_TIME_DRIFT", jump.second.utcMs,
                    "Provider ${key.first}: the disagreement between GPS receiver time and session clock varies by ${dur(spread)} within one clock anchor.",
                    listOf("the receiver had not resolved GNSS time yet in its first fixes", "fix timestamps (elapsedRealtimeNanos) not matching the fix time"),
                )
            }
            result += linkedMapOf("provider" to key.first, "anchorSeq" to key.second, "fixes" to group.size, "medianOffset" to dur(med), "min" to dur(offsets.min()), "max" to dur(offsets.max()))
        }
        return result
    }

    private fun persistLate(): List<Map<String, Any?>> = s.eventsOf(EventType.PERSIST_LATE).map { e ->
        // Only a recovery by the same recorder (same START/CONTINUE segment) ends this late phase.
        val recovered = s.events.firstOrNull { it.seq > e.seq && it.eventType == EventType.PERSIST_RECOVERED && segmentOf(it.seq) == segmentOf(e.seq) }
        add(
            Severity.WARNING, Area.TIME, "PERSIST_LATE", e.utcMs,
            "Saving missed the 5 s deadline${e.detail?.let { " ($it)" } ?: ""}; ${recovered?.let { "recovered after ${dur(it.utcMs - e.utcMs)}" } ?: "no recovery recorded by the same recorder"}.",
            listOf("slow storage or a database lock (e.g. a backup or another write)", "a failing write that was retried"),
        )
        linkedMapOf("at" to s.rel(e.utcMs), "detail" to e.detail, "recoveredAfter" to recovered?.let { dur(it.utcMs - e.utcMs) })
    }

    // ---------------------------------------------------------------- 4. GPS

    private fun gps(): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        val params = filter
        val sorted = s.fixes.sortedBy { it.utcMs }
        // Replays TrackBuilder.fromStored fix by fix (same order, same add(fix, spans)), so each fix's fate can be
        // told from the builder's state. "paused": outside every active span, including a fix delivered late.
        val builder = TrackBuilder(s.sport, params)
        val decisions = ArrayList<Pair<FixRow, String>>(sorted.size)
        for (row in replayOrder) {
            val fix = row.fix()
            val span = s.spans.firstOrNull { it.contains(fix.utcMs, fix.seq) }
            val before = builder.lastAccepted
            builder.add(fix, s.spans)
            decisions += row to when {
                builder.lastAccepted === fix -> "accepted"
                span == null -> "paused"
                fix.horizontalAccuracyM == null || fix.horizontalAccuracyM!! > params.maxAccuracyM -> "accuracy"
                before != null && fix.utcMs <= before.utcMs -> "duplicate"
                else -> "speed"
            }
        }
        fixDecisions = decisions
        val summary = builder.summary()
        val reference = storedTrack(params)
        if (abs(reference.distanceM - summary.distanceM) > 1e-6) {
            add(Severity.INFO, Area.GPS, "REPLAY_DIFFERS", null, "The per-fix replay differs from TrackBuilder.fromStored; per-fix reasons in the CSV are approximate.")
        }
        out["fixes"] = s.fixes.size
        out["filterVersion"] = params.version
        out["decisions"] = decisions.groupingBy { it.second }.eachCount()
        out["distanceM"] = fmt(reference.distanceM)
        out["providers"] = s.fixes.groupingBy { it.provider ?: "?" }.eachCount()

        val acc = s.fixes.mapNotNull { it.accuracyM?.toDouble() }.sorted()
        out["accuracyM"] = linkedMapOf(
            "missing" to s.fixes.count { it.accuracyM == null },
            "p50" to fmt(percentile(acc, 0.5)), "p90" to fmt(percentile(acc, 0.9)), "max" to fmt(acc.lastOrNull()),
            "<=5" to acc.count { it <= 5 }, "5-10" to acc.count { it > 5 && it <= 10 }, "10-25" to acc.count { it > 10 && it <= 25 }, ">25" to acc.count { it > 25 },
        )
        // Acquisition: from each start or continuation to the first fix of that recorder segment. Reported as a figure;
        // a warning only above GPS_ACQUISITION_MS. Gaps before that first fix are acquisition, not reception gaps.
        val gpsAcq = acquisitions(sorted.map { it.seq to it.utcMs }, connect = null)
        out["acquisition"] = gpsAcq.map { a ->
            val good = sorted.firstOrNull { segmentOf(it.seq) == a.opener.seq && it.utcMs >= a.opener.utcMs && (it.accuracyM ?: Float.MAX_VALUE) <= params.maxAccuracyM }
            reportAcquisition(a, Area.GPS, "GPS_ACQUISITION", GPS_ACQUISITION_MS, "fix", listOf("cold start or poor sky view", "location permission or GPS provider off"))
            linkedMapOf(
                "after" to a.opener.type, "at" to s.rel(a.opener.utcMs), "firstFix" to a.firstSample?.let { dur(it - a.opener.utcMs) },
                "firstUsableFix" to good?.let { dur(it.utcMs - a.opener.utcMs) }, "noFixUntilSegmentEnd" to (a.firstSample == null),
            )
        }
        // Reception gaps inside active time, including the edges of each active interval.
        val gaps = mutableListOf<Map<String, Any?>>()
        val bridging = params.version >= 2
        for (span in s.spans) {
            val iv = span.interval
            val inside = sorted.filter { span.contains(it.utcMs, it.seq.takeIf { q -> q >= 0 }) }
            val bounds = listOf<FixRow?>(null) + inside + listOf<FixRow?>(null)
            for ((a, b) in bounds.zipWithNext()) {
                val from = a?.utcMs ?: iv.startMs
                val to = b?.utcMs ?: iv.endMs
                if (to - from <= params.maxGapMs) continue
                if (a == null && isAcquisition(iv, to, gpsAcq)) continue
                val dist = if (a != null && b != null) haversineM(a.fix(), b.fix()) else null
                val lost = s.eventsOf(EventType.GPS_LOST).firstOrNull { it.utcMs in (from - 1_000)..to }
                val edge = when {
                    a == null && b == null -> "whole interval"
                    a == null -> "interval start"
                    b == null -> "interval end"
                    else -> "inside"
                }
                gaps += linkedMapOf("start" to s.rel(from), "duration" to dur(to - from), "straightLineM" to fmt(dist), "edge" to edge, "gpsLost" to lost?.detail)
                val causes = buildList {
                    if (edge == "interval start") add("the receiver was reacquiring satellites after the resume")
                    add("lost sky view (tunnel, dense trees, buildings)")
                    add("the system throttled or stopped location updates (battery saver, background restrictions)")
                    lost?.let { add("a GPS_LOST event was recorded: ${it.detail}") }
                }
                if (edge == "inside") {
                    add(
                        Severity.WARNING, Area.GPS, "GPS_GAP", from,
                        "No fix for ${dur(to - from)} while recording; the fixes on both sides are ${fmt(dist)} m apart in a straight line (" +
                            (if (bridging) "filter v${params.version} counts that line if the implied speed is plausible" else "filter v${params.version} does not count distance across it") + ").",
                        causes,
                    )
                } else {
                    add(
                        if (edge == "interval start") Severity.INFO else Severity.WARNING, Area.GPS, "GPS_EDGE_GAP", from,
                        "No fix for ${dur(to - from)} at the $edge of an active interval (${s.rel(iv.startMs)} … ${s.rel(iv.endMs)}); no distance is counted there.",
                        causes,
                    )
                }
            }
        }
        out["receptionGaps"] = gaps
        out["segments"] = summary.segments.map { seg ->
            linkedMapOf("start" to s.rel(seg.first().utcMs), "duration" to dur(seg.last().utcMs - seg.first().utcMs), "fixes" to seg.size)
        }
        out["gpsEvents"] = s.eventsOf(EventType.GPS_LOST, EventType.GPS_FIX).map { "${it.type} ${s.rel(it.utcMs)} ${it.detail.orEmpty()}" }
        // Every filter version this build implements; the delta shows what another version would change.
        val versions = TrackVersions.available.mapValues { (_, p) -> storedTrack(p).distanceM }
        out["distanceByFilterVersion"] = versions.mapKeys { "v${it.key}" }.mapValues { fmt(it.value) }
        out["distanceByFilterVersionNote"] = "information only: every version here uses the current replay (sequence order, sequence-bounded active spans), not the replay of the app version that introduced it"
        if (versions.size < 2) out["filterNote"] = "only filter version(s) ${versions.keys} implemented in this build; no version comparison"
        return out
    }

    // ---------------------------------------------------------------- 5. heart rate and strap

    private fun heartRate(): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        val points = s.hr.map { it.point() }
        val st = hrStats(points, s.active)
        val activeMs = s.active.totalMs()
        out["samples"] = s.hr.size
        out["validInActiveTime"] = st.validCount
        out["coverage"] = if (activeMs > 0) "${fmt(100.0 * st.validMs / activeMs)} % of active time (${dur(st.validMs)} of ${dur(activeMs)})" else "no active time"
        out["avg"] = fmt(st.averageBpm)
        out["max"] = st.maxBpm
        out["contactNull"] = s.hr.count { it.contact == null }
        out["contactFalse"] = s.hr.count { it.contact == false }
        out["zeroBpm"] = s.hr.count { it.bpm <= 0 }
        val medianInterval = median(s.hr.sortedBy { it.utcMs }.zipWithNext { a, b -> b.utcMs - a.utcMs })
        out["medianInterval"] = dur(medianInterval)
        if (medianInterval != null && (medianInterval < 700 || medianInterval > 1_500)) {
            add(Severity.WARNING, Area.HR, "HR_CADENCE", null, "Heart-rate notifications arrive every ${dur(medianInterval)} (median); a chest strap sends about one per second.", listOf("the strap batches notifications", "the BLE connection interval is unusual"))
        }
        out["acquisition"] = hrAcq.map { a ->
            reportAcquisition(
                a, Area.HR, "HR_ACQUISITION", HR_ACQUISITION_MS, "heart-rate value",
                listOf("the strap was not worn or not moistened yet", "the strap did not connect (out of range, battery, paired elsewhere)", "values were received but lost before saving"),
            )
            linkedMapOf(
                "after" to a.opener.type, "at" to s.rel(a.opener.utcMs), "measuredFrom" to a.fromLabel,
                "firstValue" to a.firstSample?.let { dur(it - a.from) }, "noValueUntilSegmentEnd" to (a.firstSample == null),
            )
        }
        out["dropouts"] = dropouts()
        out["connection"] = s.eventsOf(EventType.SENSOR_LOST, EventType.SENSOR_STREAMING).map { "${it.type} ${s.rel(it.utcMs)} ${it.detail.orEmpty()}" }
        out["reconnects"] = s.eventsOf(EventType.SENSOR_LOST).map { l ->
            val back = s.events.firstOrNull { it.seq > l.seq && it.eventType == EventType.SENSOR_STREAMING && segmentOf(it.seq) == segmentOf(l.seq) }
            linkedMapOf("lost" to s.rel(l.utcMs), "reason" to l.detail, "backAfter" to back?.let { dur(it.utcMs - l.utcMs) })
        }
        out["rr"] = rr()
        return out
    }

    private class Stretch(val from: Long, val to: Long, val kind: String, val edge: String?)

    /**
     * Time a sensor takes to deliver its first sample in a recorder segment (from START or CONTINUE, or from the
     * strap's SENSOR_STREAMING event when it came before the first value). Without any sample, the time up to the
     * end of the segment's active time counts, so a short segment is judged by the same rule.
     */
    private class Acquisition(val opener: Ev, val from: Long, val fromLabel: String, val firstSample: Long?, val until: Long) {
        val ms: Long get() = maxOf(0L, (firstSample ?: until) - from)
    }

    private val hrAcq: List<Acquisition> by lazy { acquisitions(s.hr.map { it.seq to it.utcMs }, connect = EventType.SENSOR_STREAMING) }

    /** The START or CONTINUE event of the recorder segment an active interval belongs to. */
    private fun openerOf(iv: Interval): Ev? {
        val start = s.events.lastOrNull { it.utcMs <= iv.startMs && it.eventType in OPENING } ?: return null
        val seg = segmentOf(start.seq) ?: return null
        return s.events.firstOrNull { it.seq == seg }
    }

    private fun acquisitions(samples: List<Pair<Long, Long>>, connect: EventType?): List<Acquisition> =
        s.eventsOf(EventType.START, EventType.CONTINUE).mapNotNull { op ->
            val intervals = s.active.filter { openerOf(it)?.seq == op.seq }
            if (intervals.isEmpty()) return@mapNotNull null
            val first = samples.filter { (seq, utc) -> segmentOf(seq) == op.seq && utc >= op.utcMs }.minOfOrNull { it.second }
            val connected = connect?.let { t -> s.events.firstOrNull { it.eventType == t && segmentOf(it.seq) == op.seq } }
            val useConnect = connected != null && (first == null || connected.utcMs <= first)
            Acquisition(
                op, if (useConnect) connected!!.utcMs else op.utcMs, if (useConnect) "${connected!!.type} ${s.rel(connected.utcMs)}" else op.type,
                first, intervals.maxOf { it.endMs },
            )
        }

    /** Whether a silence at the start of [iv] ending at [to] lies before the segment's first sample. */
    private fun isAcquisition(iv: Interval, to: Long, acq: List<Acquisition>): Boolean {
        val op = openerOf(iv) ?: return false
        val a = acq.firstOrNull { it.opener.seq == op.seq } ?: return false
        return to <= (a.firstSample ?: Long.MAX_VALUE)
    }

    private fun reportAcquisition(a: Acquisition, area: Area, code: String, limitMs: Long, what: String, causes: List<String>) {
        if (a.ms <= limitMs) return
        add(
            Severity.WARNING, area, code, a.opener.utcMs,
            if (a.firstSample != null) "The first $what came ${dur(a.ms)} after ${a.fromLabel} (limit ${dur(limitMs)})."
            else "No $what in the ${dur(a.ms)} from ${a.fromLabel} to the end of this recorder segment's active time.",
            causes,
        )
    }

    /**
     * Stretches without a usable value, computed separately inside each active interval including its edges: no
     * notification at all, or notifications without contact or with 0 bpm. Time outside active intervals never
     * counts, so a pause or an interruption is not a dropout.
     */
    private fun dropouts(): List<Map<String, Any?>> {
        val sorted = s.hr.sortedBy { it.utcMs }
        val stretches = mutableListOf<Stretch>()
        for (iv in s.active) {
            val inside = sorted.filter { it.utcMs in iv }
            val times = listOf(iv.startMs) + inside.map { it.utcMs } + listOf(iv.endMs)
            val last = times.size - 2
            times.zipWithNext().forEachIndexed { i, (a, b) ->
                if (b - a <= HR_GAP_MS) return@forEachIndexed
                if (i == 0 && isAcquisition(iv, b, hrAcq)) return@forEachIndexed
                val edge = when {
                    inside.isEmpty() -> "whole interval"
                    i == 0 -> "interval start"
                    i == last -> "interval end"
                    else -> null
                }
                stretches += Stretch(a, b, "no notification", edge)
            }
            var runStart: Long? = null
            for (p in inside) {
                if (!p.valid) {
                    if (runStart == null) runStart = p.utcMs
                } else {
                    runStart?.let { if (p.utcMs - it > HR_GAP_MS) stretches += Stretch(it, p.utcMs, "no contact / 0 bpm", null) }
                    runStart = null
                }
            }
            runStart?.let { if (iv.endMs - it > HR_GAP_MS) stretches += Stretch(it, iv.endMs, "no contact / 0 bpm", "interval end") }
        }
        stretches.sortBy { it.from }
        capped(stretches, 20, "HR_DROPOUT", Area.HR) { st ->
            val lost = s.eventsOf(EventType.SENSOR_LOST).firstOrNull { it.utcMs in (st.from - 10_000)..st.to }
            val late = s.eventsOf(EventType.PERSIST_LATE).firstOrNull { it.utcMs in (st.from - 5_000)..st.to }
            val opener = s.eventsOf(EventType.START, EventType.CONTINUE, EventType.RESUME).firstOrNull { it.utcMs == st.from }
            val contactBefore = sorted.lastOrNull { it.utcMs <= st.from }?.contact
            add(
                Severity.WARNING, Area.HR, "HR_DROPOUT", st.from,
                "Heart rate: ${dur(st.to - st.from)} with ${st.kind} while recording, from ${s.rel(st.from)}${st.edge?.let { " ($it)" } ?: ""}.",
                buildList {
                    lost?.let { add("the strap connection was lost (SENSOR_LOST ${s.rel(it.utcMs)}${it.detail?.let { d -> ": $d" } ?: ""})") }
                    opener?.takeIf { it.eventType != EventType.RESUME && (st.edge == "interval start" || st.edge == "whole interval") }?.let { add("the strap was still connecting after ${it.type}") }
                    if (st.edge == "interval end" || st.edge == "whole interval") add("values received before the pause, stop or process death were not saved (write window), or the strap stopped sending")
                    late?.let { add("saving was late at the time (PERSIST_LATE ${s.rel(it.utcMs)})") }
                    if (st.kind != "no notification" || contactBefore == false) add("poor skin contact (dry electrodes, strap loose)")
                    if (lost == null && opener == null) add("BLE notifications stopped without a recorded disconnect (radio interference, phone power saving)")
                },
            )
        }
        return stretches.map { st ->
            val lost = s.eventsOf(EventType.SENSOR_LOST).firstOrNull { it.utcMs in (st.from - 10_000)..st.to }
            linkedMapOf("start" to s.rel(st.from), "duration" to dur(st.to - st.from), "kind" to st.kind, "edge" to st.edge, "sensorLost" to lost?.detail)
        }
    }

    private fun rr(): Map<String, Any?> {
        val sorted = s.hr.sortedBy { it.utcMs }
        val withBpmNoRr = sorted.count { it.bpm > 0 && it.rr.isEmpty() }
        // A run starts at an RR-bearing notification and continues over RR-bearing notifications of the same clock
        // anchor at most RR_RUN_GAP_MS apart (monotonic time). An RR-less notification ends the run: it cannot be
        // part of the comparison, and the next run starts at the next notification with RR intervals.
        var runs = 0
        var rrTotal = 0.0
        var spanTotal = 0L
        val bad = mutableListOf<Map<String, Any?>>()
        var i = 0
        while (i < sorted.size) {
            if (sorted[i].rr.isEmpty()) {
                i++
                continue
            }
            val anchor = anchorFor(sorted[i].seq)
            var j = i
            while (j + 1 < sorted.size) {
                val n = sorted[j + 1]
                val step = n.elapsedNs - sorted[j].elapsedNs
                if (n.rr.isEmpty() || anchorFor(n.seq) !== anchor || step < 0 || step > RR_RUN_GAP_MS * 1_000_000) break
                j++
            }
            if (j > i) {
                val span = (sorted[j].elapsedNs - sorted[i].elapsedNs) / 1_000_000L
                val sum = (i + 1..j).sumOf { k -> sorted[k].rr.sum() } * 1000.0 / 1024.0
                runs++
                rrTotal += sum
                spanTotal += span
                val ratio = if (span > 0) sum / span else Double.NaN
                if (span >= RR_RUN_MIN_MS && (ratio < 0.9 || ratio > 1.1)) {
                    bad += linkedMapOf("start" to s.rel(sorted[i].utcMs), "span" to dur(span), "rrSum" to dur(sum.toLong()), "ratio" to fmt(ratio, 3), "utcMs" to sorted[i].utcMs)
                }
            }
            i = j + 1
        }
        capped(bad, 10, "RR_SUM_MISMATCH", Area.HR) { m ->
            add(
                Severity.WARNING, Area.HR, "RR_SUM_MISMATCH", m["utcMs"] as Long,
                "RR intervals from ${m["start"]} add up to ${m["rrSum"]} over ${m["span"]} of monotonic receipt time (ratio ${m["ratio"]}).",
                listOf(
                    "ratio below 1: intervals missing from notifications (beats not detected with poor contact)",
                    "ratio above 1: notifications buffered and delivered in a burst, so receipt times understate the time covered",
                ),
            )
        }
        val notifications = sorted.map { RrNotification(it.utcMs, it.rr, it.contact) }
        val result = linkedMapOf<String, Any?>(
            "intervals" to sorted.sumOf { it.rr.size },
            "notificationsWithBpmButNoRr" to withBpmNoRr,
            "runs" to runs,
            "overallRatio" to if (spanTotal > 0) fmt(rrTotal / spanTotal, 3) else null,
            "runsOutside10Percent" to bad.map { it - "utcMs" },
        )
        if (notifications.any { it.rr1024.isNotEmpty() }) {
            val hrv = analyseHrv(RrInput(notifications, s.active.map { Span(it.startMs, it.endMs) }))
            val c = hrv.correction
            result["artefactPercent"] = fmt(c.artifactPercent)
            result["byStatus"] = c.raw.groupingBy { it.status.name }.eachCount()
            result["hrvValidity"] = hrv.validity.name
            val noContact = c.raw.count { it.status == RawStatus.NO_CONTACT }
            if ((c.artifactPercent ?: 0.0) > ARTEFACT_WARN_PERCENT) {
                add(
                    Severity.INFO, Area.HR, "RR_ARTEFACTS", null,
                    "RR artefact rate ${fmt(c.artifactPercent)} % (core/hrv correction), $noContact intervals without contact.",
                    listOf("movement and poor electrode contact", "ectopic beats (physiological, not a fault)"),
                )
            }
        }
        return result
    }

    /**
     * ECG and accelerometer: sensor timestamps, per contiguous run, against the rate in the file header. The header
     * records the settings of the first stream; after a reconnect the sensor may run with others, which is why each
     * run is judged on its own.
     */
    private fun rawContinuity(r: RawFile): Map<String, Any?> {
        val rate = r.header["sampleRateHz"]?.toDoubleOrNull()
        val frames = s.frames(r).distinctBy { it.seq }.sortedBy { it.seq }
        val out = linkedMapOf<String, Any?>("channel" to r.channel, "sampleRateHz" to r.header["sampleRateHz"], "frames" to frames.size)
        if (rate == null || rate <= 0 || frames.isEmpty()) {
            if (rate == null) add(Severity.WARNING, Area.RAW, "RAW_RATE_MISSING", null, "${r.channel}: the file header has no sample rate.")
            return out
        }
        val period = 1e9 / rate
        var missing = 0.0
        val gaps = mutableListOf<Pair<FrameInfo, Long>>()
        var overlaps = 0
        var inFrameBad = 0
        class Run(val start: FrameInfo) { var samples = 0L; var firstTs: Long? = null; var lastTs: Long? = null; var frames = 0 }
        val runs = mutableListOf<Run>()
        var run: Run? = null
        var prev: FrameInfo? = null
        for (fr in frames) {
            if ((fr.minDtNs ?: period.toLong()) <= 0 || (fr.maxDtNs ?: 0) > 3 * period) inFrameBad++
            val p = prev
            var breakRun = run == null
            if (p?.lastTsNs != null && fr.firstTsNs != null) {
                val gap = fr.firstTsNs - p.lastTsNs
                if (gap <= 0) {
                    overlaps++
                    breakRun = true
                } else if (gap > 3 * period) {
                    missing += gap / period - 1
                    gaps += p to gap
                    breakRun = true
                }
            }
            if (breakRun) run = Run(fr).also { runs += it }
            val cur = run!!
            if (fr.firstTsNs != null) {
                if (cur.firstTs == null) cur.firstTs = fr.firstTsNs
                cur.lastTs = fr.lastTsNs
            }
            cur.samples += fr.samples
            cur.frames++
            prev = fr
        }
        val longGaps = gaps.filter { it.second > RAW_GAP_REPORT_NS }
        capped(longGaps, 10, "RAW_SAMPLE_GAP", Area.RAW) { (p, gap) ->
            val window = (p.receivedUtcMs - 10_000)..(p.receivedUtcMs + gap / 1_000_000)
            val lost = s.eventsOf(EventType.SENSOR_LOST).firstOrNull { it.utcMs in window }
            // Across an interruption the strap stream necessarily restarts; that gap is expected.
            val interrupted = s.eventsOf(EventType.INTERRUPTED, EventType.CONTINUE).firstOrNull { it.utcMs in window }
            add(
                if (interrupted != null) Severity.INFO else Severity.WARNING, Area.RAW, "RAW_SAMPLE_GAP", p.receivedUtcMs,
                "${r.channel}: sensor timestamps jump by ${dur(gap / 1_000_000)} after seq ${p.seq} (about ${(gap / period - 1).toLong()} samples at the header rate missing).",
                buildList {
                    interrupted?.let { add("the app process ended and the session was continued (${it.type} ${s.rel(it.utcMs)})") }
                    lost?.let { add("the strap connection was lost (SENSOR_LOST ${s.rel(it.utcMs)})") }
                    add("the stream was restarted (reconnect) and the sensor did not deliver the samples in between")
                    add("frames were lost before saving (process death within the write window, or a trimmed damaged tail)")
                },
            )
        }
        if (overlaps > 0) {
            add(Severity.WARNING, Area.RAW, "RAW_TIME_OVERLAP", null, "${r.channel}: $overlaps frames start at or before the end of the previous frame (sensor timestamps going back).", listOf("the strap's clock was reset (reconnect, battery change)", "frames stored out of order"))
        }
        val runRates = runs.mapNotNull { ru ->
            val a = ru.firstTs
            val b = ru.lastTs
            if (a == null || b == null || b <= a || ru.samples < 2) null else ru to (ru.samples - 1) * 1e9 / (b - a)
        }
        val off = runRates.filter { (ru, hz) -> abs(hz - rate) / rate > RATE_TOLERANCE && (ru.lastTs!! - ru.firstTs!!) > RAW_GAP_REPORT_NS }
        capped(off, 10, "RAW_RATE_MISMATCH", Area.RAW) { (ru, hz) ->
            add(
                Severity.WARNING, Area.RAW, "RAW_RATE_MISMATCH", ru.start.receivedUtcMs,
                "${r.channel}: a run of ${ru.frames} frames from seq ${ru.start.seq} has sensor timestamps implying ${fmt(hz, 2)} Hz; the file header says $rate Hz.",
                listOf(
                    "after a reconnect the stream was started with other settings, while the header (and raw_stream) keep the first ones",
                    "the sensor timestamps are not in nanoseconds",
                ),
            )
        }
        // Sensor clock against the phone's monotonic clock over the longest run.
        val longest = runRates.maxByOrNull { (ru, _) -> ru.lastTs!! - ru.firstTs!! }?.first
        out["runs"] = runs.size
        out["rateByRunHz"] = runRates.map { fmt(it.second, 3) }.distinct().take(10)
        out["gapsOver3Periods"] = gaps.size
        out["missingSamplesEstimate"] = missing.toLong()
        out["overlaps"] = overlaps
        out["framesWithIrregularSpacing"] = inFrameBad
        out["sensorVsPhoneClockPpmLongestRun"] = longest?.let { ru ->
            val inRun = frames.filter { it.seq >= ru.start.seq }.take(ru.frames)
            val phone = inRun.last().receivedElapsedNs - inRun.first().receivedElapsedNs
            val sensor = (inRun.last().lastTsNs ?: 0) - (inRun.first().lastTsNs ?: 0)
            if (phone > 60_000_000_000L) fmt((sensor - phone) * 1e6 / phone, 0) else null
        }
        return out
    }

    // ---------------------------------------------------------------- 6. stored summary

    private fun summary(): Map<String, Any?> {
        val row = s.summary
        if (row == null) {
            if (s.state == SessionState.FINISHED) {
                add(Severity.WARNING, Area.SESSION, "SUMMARY_MISSING", s.endUtcMsStored, "Finished session without a stored summary.", listOf("the process died between finishing and storing the summary"))
            }
            return linkedMapOf("stored" to false)
        }
        val version = row.long("algorithm_version")
        val computedAt = row.long("computed_utc_ms")
        val current = TrackVersions.SUMMARY_ALGORITHM
        val corrections = CorrectionLayer(s.corrections)
        fun notCompared(code: String, message: String, why: String): Map<String, Any?> {
            add(Severity.INFO, Area.SESSION, code, computedAt, message)
            return linkedMapOf("stored" to true, "algorithmVersion" to version, "computed" to iso(computedAt), "comparison" to "not evaluated ($why)")
        }
        if (version == 0L) {
            // Every distance correction sets version 0 in its own transaction; the app recomputes the row on view and
            // at the next start. Its figures are stale by design.
            return notCompared("SUMMARY_INVALIDATED", "Stored summary is invalidated (algorithm version 0) and waits to be recalculated by the app; not compared.", "invalidated, being recalculated")
        }
        // The app's SummaryWriter.keepsDistance: a recorded outdoor session without any stored fix keeps its whole
        // summary row (at its old version) while it holds a distance and no distance correction is in force.
        val keptRow = s.outdoor && !s.manual && s.fixRowCount == 0 && version != null && version >= 1 &&
            (row.double("distance_m") ?: 0.0) > 0.0 && corrections.active(CorrectionField.DISTANCE_M) == null
        if (keptRow) {
            return notCompared(
                "SUMMARY_KEPT",
                "Outdoor session without stored fixes: the app keeps its whole stored summary (algorithm v$version, ${fmt(row.double("distance_m"))} m) instead of recomputing it; not compared.",
                "row kept by the app",
            )
        }
        if (version == null || version < 0 || version > current) {
            return notCompared("SUMMARY_NOT_EVALUATED", "Stored summary not compared: this tool does not know summary algorithm version $version.", "unknown algorithm version $version")
        }
        val older = version < current
        if (older) {
            // The app recomputes every finished session to the current version at its first start after an update,
            // so an older row is a leftover. Its distance came from an older replay, so it is not compared.
            add(
                Severity.INFO, Area.SESSION, "SUMMARY_OLDER_VERSION", computedAt,
                "Summary from an older algorithm version (v$version, current v$current): distance not compared; the app recalculates it at its next start.",
            )
        }
        val st = hrStats(s.hr.map { it.point() }, s.active)
        val track = if (!older && (s.outdoor || s.fixes.isNotEmpty())) storedTrack(filter) else null
        // Same formula as the app's SessionSummaries.summaryOf, with the build's current filter.
        val recomputed = linkedMapOf<String, Any?>(
            "elapsed_ms" to (s.endUtcMs - s.startUtcMs).coerceAtLeast(0),
            "active_ms" to s.active.totalMs(),
            "distance_m" to corrections.distanceM(track?.distanceM),
            "avg_hr" to st.averageBpm,
            "max_hr" to st.maxBpm?.toLong(),
            "hr_valid_ms" to st.validMs,
        )
        if (older) recomputed.remove("distance_m")
        val stored = linkedMapOf<String, Any?>(
            "elapsed_ms" to row.long("elapsed_ms"), "active_ms" to row.long("active_ms"), "distance_m" to row.double("distance_m"),
            "avg_hr" to row.double("avg_hr"), "max_hr" to row.long("max_hr"), "hr_valid_ms" to row.long("hr_valid_ms"),
        )
        val diffs = recomputed.keys.filter { k -> !same(stored[k], recomputed[k]) }
        if (diffs.isNotEmpty()) {
            val laterCorrection = s.corrections.any { computedAt != null && (it.createdUtcMs > computedAt || (it.revokedUtcMs ?: 0) > computedAt) }
            val laterData = computedAt != null && (s.events.any { it.utcMs > computedAt } || s.hr.any { it.utcMs > computedAt })
            add(
                Severity.WARNING, Area.SESSION, "SUMMARY_MISMATCH", computedAt,
                "Stored summary (algorithm v$version${if (older) ", distance not compared" else ", distance filter v${filter.version}"}) differs from a recomputation: " +
                    diffs.joinToString { "$it stored ${stored[it]} vs ${recomputed[it]}" } + ".",
                buildList {
                    if (laterCorrection) add("a correction was made or revoked after the summary was computed (${iso(computedAt)})")
                    if (laterData) add("data were added after the summary was computed (continuation, late rows)")
                    add("the computation changed without a new algorithm version")
                },
            )
        }
        return linkedMapOf(
            "stored" to true,
            "algorithmVersion" to version,
            "filterVersion" to if (older) null else filter.version,
            "computed" to iso(computedAt),
            "comparison" to recomputed.keys.map { k -> linkedMapOf("field" to k, "stored" to stored[k], "recomputed" to recomputed[k], "equal" to (k !in diffs)) },
            "distanceCorrected" to corrections.isCorrected(CorrectionField.DISTANCE_M),
        )
    }

    private fun same(a: Any?, b: Any?): Boolean = when {
        a == null || b == null -> a == b
        a is Number && b is Number -> abs(a.toDouble() - b.toDouble()) <= 1e-6 * maxOf(1.0, abs(b.toDouble()))
        else -> a == b
    }

    /** What a check reads: tables, and whether also this session's raw files. */
    class Inputs(val tables: List<String>, val raw: Boolean = false)

    companion object {
        private const val SESSION = "session"
        private const val EVENTS = "session_event"
        private const val HR = "hr_sample"
        private const val GPS = "location_fix"
        private const val RAW_STREAM = "raw_stream"

        /**
         * The single source of truth for every session check's inputs. Every check reads the session row and its
         * events; the rest is listed per check (raw: the session's raw files, see [SessionData.rawIncomplete]).
         */
        val CHECK_INPUTS: Map<String, Inputs> = mapOf(
            "overview" to Inputs(listOf(SESSION, EVENTS, HR, GPS), raw = true),
            "session" to Inputs(listOf(SESSION, EVENTS)),
            "sequence" to Inputs(listOf(SESSION, EVENTS, HR, GPS, RAW_STREAM), raw = true),
            "rawFiles" to Inputs(listOf(SESSION, EVENTS, RAW_STREAM), raw = true),
            "time" to Inputs(listOf(SESSION, EVENTS, HR, GPS), raw = true),
            "gps" to Inputs(listOf(SESSION, EVENTS, GPS)),
            "heartRate" to Inputs(listOf(SESSION, EVENTS, HR)),
            "rawContinuity" to Inputs(listOf(SESSION, EVENTS), raw = true),
            "summary" to Inputs(listOf(SESSION, EVENTS, HR, GPS, "session_summary", "session_correction")),
        )
        const val CLOCK_JUMP_MS = 2_000L
        const val EVENT_RESIDUAL_MS = 2_000L
        const val OUT_OF_ORDER_MS = 1_000L
        const val GPS_OFFSET_MS = 2_000L
        private val OPENING = setOf(EventType.START, EventType.RESUME, EventType.CONTINUE)
        const val HR_ACQUISITION_MS = 60_000L
        const val GPS_ACQUISITION_MS = 120_000L
        const val HR_GAP_MS = 5_000L
        const val RR_RUN_GAP_MS = 3_000L
        const val RR_RUN_MIN_MS = 60_000L
        const val ARTEFACT_WARN_PERCENT = 5.0
        const val RAW_GAP_REPORT_NS = 1_000_000_000L
        const val RATE_TOLERANCE = 0.05
    }
}

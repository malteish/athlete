package malteish.athlete.inspect

import kotlin.math.abs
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
import malteish.athlete.recording.covers
import malteish.athlete.recording.haversineM
import malteish.athlete.recording.hrStats
import malteish.athlete.recording.totalMs

/** Per-session results: grouped figures for the report, plus the per-fix filter decisions for the CSV dump. */
class SessionResult(val data: SessionData, val stats: LinkedHashMap<String, Any?>, val fixDecisions: List<Pair<FixRow, String>>)

/**
 * Checks 2 to 6 for one session. Figures go into the returned stats; anything suspicious into [f].
 * Thresholds are deliberately simple and named, so a finding can be traced back to the rule that raised it.
 */
class SessionInspector(private val s: SessionData, private val f: Findings) {
    private val stats = LinkedHashMap<String, Any?>()
    private var fixDecisions: List<Pair<FixRow, String>> = emptyList()

    fun run(): SessionResult {
        stats["overview"] = overview()
        stats["session"] = sessionState()
        if (!s.manual) {
            stats["sequence"] = sequence()
            stats["rawFiles"] = rawCounters()
            stats["time"] = time()
            if (s.outdoor || s.fixes.isNotEmpty()) stats["gps"] = gps()
            if (s.hr.isNotEmpty() || s.rawFiles.isNotEmpty() || s.row.str("sensor_id") != null) stats["heartRate"] = heartRate()
            if (s.rawFiles.isNotEmpty()) stats["rawContinuity"] = s.rawFiles.map { rawContinuity(it) }
        }
        stats["summary"] = summary()
        return SessionResult(s, stats, fixDecisions)
    }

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
        "rawChannels" to s.rawFiles.joinToString(", ") { "${it.channel} (${it.frames.size} frames)" },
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
                r.frames.forEach { fr -> add(SeqItem(fr.seq, "raw ${r.channel}", fr.receivedUtcMs, "${fr.receivedElapsedNs}/${fr.samples}/${fr.firstTsNs}")) }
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
                "Sequence number ${g[0].seq} is used by different items: ${g.joinToString { it.kind }}.",
                listOf(
                    "after a continuation the next number was taken from a stale maximum (raw file not read, or a damaged raw tail hid the frames that had used it)",
                    "a duplicated raw frame with different content (should not happen)",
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
        val frames = file?.frames.orEmpty()
        val unique = frames.distinctBy { it.seq }
        val committedFrames = r.long("frame_count")
        val committedSamples = r.long("sample_count")
        val committedBytes = r.long("byte_count")
        val total = frames.size.toLong()
        val samples = frames.sumOf { it.samples.toLong() }
        val uniqueSamples = unique.sumOf { it.samples.toLong() }
        if (file != null) {
            val framesOk = committedFrames == total || committedFrames == unique.size.toLong()
            val samplesOk = committedSamples == samples || committedSamples == uniqueSamples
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

    private fun anchorFor(seq: Long): Anchor? = anchors.lastOrNull { it.fromSeq <= seq } ?: anchors.firstOrNull()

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
        s.rawFiles.forEach { r -> streams["raw ${r.channel}"] = r.frames.distinctBy { it.seq }.map { Timed(it.seq, it.receivedUtcMs, it.receivedElapsedNs) } }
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
            var prev: Timed? = null
            for (t in items) {
                val a = anchorFor(t.seq)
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
                    "Provider ${key.first}: receiver time is ${dur(med)} away from the session clock (median over ${group.size} fixes).",
                    listOf("the phone's wall clock was wrong when the session clock was anchored", "the provider reports a non-GNSS time (network/fused location)"),
                )
            }
            if (spread > GPS_OFFSET_MS) {
                val jump = group.zipWithNext().maxBy { (a, b) -> abs((b.fixTimeUtcMs!! - b.utcMs) - (a.fixTimeUtcMs!! - a.utcMs)) }
                add(
                    Severity.WARNING, Area.TIME, "GPS_TIME_DRIFT", jump.second.utcMs,
                    "Provider ${key.first}: the offset between receiver time and session clock varies by ${dur(spread)} within one clock anchor.",
                    listOf("the receiver had not resolved GNSS time yet in its first fixes", "fused provider switching sources", "fix timestamps (elapsedRealtimeNanos) not matching the fix"),
                )
            }
            result += linkedMapOf("provider" to key.first, "anchorSeq" to key.second, "fixes" to group.size, "medianOffset" to dur(med), "min" to dur(offsets.min()), "max" to dur(offsets.max()))
        }
        return result
    }

    private fun persistLate(): List<Map<String, Any?>> = s.eventsOf(EventType.PERSIST_LATE).map { e ->
        val recovered = s.events.firstOrNull { it.seq > e.seq && it.eventType == EventType.PERSIST_RECOVERED }
        add(
            Severity.WARNING, Area.TIME, "PERSIST_LATE", e.utcMs,
            "Saving missed the 5 s deadline${e.detail?.let { " ($it)" } ?: ""}; ${recovered?.let { "recovered after ${dur(it.utcMs - e.utcMs)}" } ?: "no recovery recorded"}.",
            listOf("slow storage or a database lock (e.g. a backup or another write)", "a failing write that was retried"),
        )
        linkedMapOf("at" to s.rel(e.utcMs), "detail" to e.detail, "recoveredAfter" to recovered?.let { dur(it.utcMs - e.utcMs) })
    }

    // ---------------------------------------------------------------- 4. GPS

    private fun gps(): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        val params = TrackFilterParams()
        val sorted = s.fixes.sortedBy { it.utcMs }
        // Replays TrackBuilder.fromStored fix by fix, so each fix's fate can be told from the builder's state.
        val builder = TrackBuilder(s.sport, params)
        var current: Interval? = null
        val decisions = ArrayList<Pair<FixRow, String>>(sorted.size)
        for (row in sorted) {
            val fix = row.fix()
            val interval = s.active.firstOrNull { fix.utcMs in it }
            if (interval != current) {
                builder.breakSegment()
                current = interval
            }
            val before = builder.lastAccepted
            builder.add(fix, active = interval != null)
            decisions += row to when {
                builder.lastAccepted === fix -> "accepted"
                interval == null -> "paused"
                fix.horizontalAccuracyM == null || fix.horizontalAccuracyM!! > params.maxAccuracyM -> "accuracy"
                before != null && fix.utcMs <= before.utcMs -> "duplicate"
                else -> "speed"
            }
        }
        fixDecisions = decisions
        val summary = builder.summary()
        val reference = TrackBuilder.fromStored(s.sport, s.fixes.map { it.fix() }, s.active, params).summary()
        if (abs(reference.distanceM - summary.distanceM) > 1e-6) {
            add(Severity.INFO, Area.GPS, "REPLAY_DIFFERS", null, "The per-fix replay differs from TrackBuilder.fromStored; per-fix reasons in the CSV are approximate.")
        }
        val counts = decisions.groupingBy { it.second }.eachCount()
        out["fixes"] = s.fixes.size
        out["decisions"] = counts
        out["filterVersion"] = reference.filterVersion
        out["distanceM"] = fmt(reference.distanceM)
        out["providers"] = s.fixes.groupingBy { it.provider ?: "?" }.eachCount()

        val acc = s.fixes.mapNotNull { it.accuracyM?.toDouble() }.sorted()
        out["accuracyM"] = linkedMapOf(
            "missing" to s.fixes.count { it.accuracyM == null },
            "p50" to fmt(percentile(acc, 0.5)), "p90" to fmt(percentile(acc, 0.9)), "max" to fmt(acc.lastOrNull()),
            "<=5" to acc.count { it <= 5 }, "5-10" to acc.count { it > 5 && it <= 10 }, "10-25" to acc.count { it > 10 && it <= 25 }, ">25" to acc.count { it > 25 },
        )
        // Time to first fix after every start or continuation.
        out["timeToFirstFix"] = s.eventsOf(EventType.START, EventType.CONTINUE).map { e ->
            val first = sorted.firstOrNull { it.utcMs >= e.utcMs }
            val good = sorted.firstOrNull { it.utcMs >= e.utcMs && (it.accuracyM ?: Float.MAX_VALUE) <= params.maxAccuracyM }
            if (first == null || first.utcMs - e.utcMs > TTFF_WARN_MS) {
                add(Severity.INFO, Area.GPS, "TTFF_LONG", e.utcMs, "After ${e.type} the first fix came ${first?.let { "after ${dur(it.utcMs - e.utcMs)}" } ?: "never"}.", listOf("cold start or poor sky view", "location permission or provider off"))
            }
            linkedMapOf("after" to e.type, "at" to s.rel(e.utcMs), "firstFix" to first?.let { dur(it.utcMs - e.utcMs) }, "firstUsableFix" to good?.let { dur(it.utcMs - e.utcMs) })
        }
        // Reception gaps inside active time.
        val gaps = mutableListOf<Map<String, Any?>>()
        for (iv in s.active) {
            val inside = sorted.filter { it.utcMs in iv }
            val bounds = listOf<FixRow?>(null) + inside + listOf<FixRow?>(null)
            for ((a, b) in bounds.zipWithNext()) {
                val from = a?.utcMs ?: iv.startMs
                val to = b?.utcMs ?: iv.endMs
                if (to - from <= params.maxGapMs) continue
                val dist = if (a != null && b != null) haversineM(a.fix(), b.fix()) else null
                val lost = s.eventsOf(EventType.GPS_LOST).firstOrNull { it.utcMs in (from - 1_000)..to }
                gaps += linkedMapOf(
                    "start" to s.rel(from), "duration" to dur(to - from),
                    "straightLineM" to fmt(dist), "edge" to (if (a == null) "interval start" else if (b == null) "interval end" else "inside"),
                    "gpsLost" to lost?.detail,
                )
                if (a != null && b != null) {
                    add(
                        Severity.WARNING, Area.GPS, "GPS_GAP", from,
                        "No fix for ${dur(to - from)} while recording; the fixes on both sides are ${fmt(dist)} m apart in a straight line" +
                            " (filter v${params.version} does not count distance across it).",
                        buildList {
                            add("lost sky view (tunnel, dense trees, buildings)")
                            add("the system throttled or stopped location updates (battery saver, app in background restrictions)")
                            lost?.let { add("a GPS_LOST event was recorded: ${it.detail}") }
                        },
                    )
                }
            }
        }
        out["receptionGaps"] = gaps
        out["segments"] = summary.segments.map { seg ->
            linkedMapOf("start" to s.rel(seg.first().utcMs), "duration" to dur(seg.last().utcMs - seg.first().utcMs), "fixes" to seg.size)
        }
        out["gpsEvents"] = s.eventsOf(EventType.GPS_LOST, EventType.GPS_FIX).map { "${it.type} ${s.rel(it.utcMs)} ${it.detail.orEmpty()}" }
        // Every filter version this build offers; the delta shows what a newer filter would change.
        val versions = TrackVersions.available.mapValues { (_, p) -> TrackBuilder.fromStored(s.sport, s.fixes.map { it.fix() }, s.active, p).summary().distanceM }
        out["distanceByFilterVersion"] = versions.mapKeys { "v${it.key}" }.mapValues { fmt(it.value) }
        if (versions.size < 2) out["filterNote"] = "only filter version(s) ${versions.keys} available in this build; no version comparison"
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
        out["medianInterval"] = dur(median(s.hr.sortedBy { it.utcMs }.zipWithNext { a, b -> b.utcMs - a.utcMs }))
        val medianInterval = median(s.hr.sortedBy { it.utcMs }.zipWithNext { a, b -> b.utcMs - a.utcMs })
        if (medianInterval != null && (medianInterval < 700 || medianInterval > 1_500)) {
            add(Severity.WARNING, Area.HR, "HR_CADENCE", null, "Heart-rate notifications arrive every ${dur(medianInterval)} (median); a chest strap sends about one per second.", listOf("the strap batches notifications", "the BLE connection interval is unusual"))
        }
        out["dropouts"] = dropouts()
        out["connection"] = s.eventsOf(EventType.SENSOR_LOST, EventType.SENSOR_STREAMING).map { "${it.type} ${s.rel(it.utcMs)} ${it.detail.orEmpty()}" }
        val lost = s.eventsOf(EventType.SENSOR_LOST)
        out["reconnects"] = lost.map { l ->
            val back = s.events.firstOrNull { it.seq > l.seq && it.eventType == EventType.SENSOR_STREAMING }
            linkedMapOf("lost" to s.rel(l.utcMs), "reason" to l.detail, "backAfter" to back?.let { dur(it.utcMs - l.utcMs) })
        }
        out["rr"] = rr()
        return out
    }

    /** Stretches without a usable value: no notification at all, or notifications without contact or with 0 bpm. */
    private fun dropouts(): List<Map<String, Any?>> {
        val sorted = s.hr.sortedBy { it.utcMs }
        val stretches = mutableListOf<Triple<Long, Long, String>>()
        if (sorted.isNotEmpty()) {
            for ((a, b) in sorted.zipWithNext()) if (b.utcMs - a.utcMs > HR_GAP_MS) stretches += Triple(a.utcMs, b.utcMs, "no notification")
            var runStart: Long? = null
            for (p in sorted) {
                if (!p.valid) { if (runStart == null) runStart = p.utcMs } else {
                    runStart?.let { if (p.utcMs - it > HR_GAP_MS) stretches += Triple(it, p.utcMs, "no contact / 0 bpm") }
                    runStart = null
                }
            }
            runStart?.let { if (sorted.last().utcMs - it > HR_GAP_MS) stretches += Triple(it, sorted.last().utcMs, "no contact / 0 bpm") }
        }
        val firstHr = sorted.firstOrNull()?.utcMs
        if (sorted.isEmpty() && s.row.str("sensor_id") != null && s.active.isNotEmpty()) {
            add(
                Severity.WARNING, Area.HR, "HR_NONE", s.startUtcMs, "A strap was connected at the start but no heart-rate value was saved.",
                listOf("the strap never started streaming", "all values were lost before saving"),
            )
        }
        val result = mutableListOf<Map<String, Any?>>()
        val list = stretches.sortedBy { it.first }
        // Only the part inside active time counts: a gap across a pause or an interruption is not a dropout.
        val inActive = list.filter { (a, b, _) -> s.active.sumOf { maxOf(0L, minOf(b, it.endMs) - maxOf(a, it.startMs)) } > HR_GAP_MS }
        capped(inActive, 20, "HR_DROPOUT", Area.HR) { (a, b, kind) ->
            val lost = s.eventsOf(EventType.SENSOR_LOST).firstOrNull { it.utcMs in (a - 10_000)..b }
            val interrupted = s.eventsOf(EventType.INTERRUPTED, EventType.CONTINUE).firstOrNull { it.utcMs in a..b }
            val late = s.eventsOf(EventType.PERSIST_LATE).firstOrNull { it.utcMs in (a - 5_000)..b }
            val contactBefore = sorted.lastOrNull { it.utcMs <= a }?.contact
            add(
                Severity.WARNING, Area.HR, "HR_DROPOUT", a,
                "Heart rate: ${dur(b - a)} with $kind while recording, from ${s.rel(a)}.",
                buildList {
                    lost?.let { add("the strap connection was lost (SENSOR_LOST ${s.rel(it.utcMs)}${it.detail?.let { d -> ": $d" } ?: ""})") }
                    interrupted?.let { add("the app process ended (${it.type} ${s.rel(it.utcMs)})") }
                    late?.let { add("saving was late at the time (PERSIST_LATE); values may have been lost in the process") }
                    if (kind != "no notification" || contactBefore == false) add("poor skin contact (dry electrodes, strap loose)")
                    if (lost == null && interrupted == null) add("BLE notifications stopped without a recorded disconnect (radio interference, phone power saving)")
                },
            )
        }
        for ((a, b, kind) in list) {
            val lost = s.eventsOf(EventType.SENSOR_LOST).firstOrNull { it.utcMs in (a - 10_000)..b }
            result += linkedMapOf("start" to s.rel(a), "duration" to dur(b - a), "kind" to kind, "duringActive" to ((a to b) in inActive.map { it.first to it.second }), "sensorLost" to lost?.detail)
        }
        if (firstHr != null && firstHr - s.startUtcMs > HR_START_MS) {
            add(Severity.INFO, Area.HR, "HR_LATE_START", s.startUtcMs, "First heart-rate value ${dur(firstHr - s.startUtcMs)} after the start.", listOf("the strap was still connecting"))
        }
        return result
    }

    private fun rr(): Map<String, Any?> {
        val sorted = s.hr.sortedBy { it.utcMs }
        val withBpmNoRr = sorted.count { it.bpm > 0 && it.rr.isEmpty() }
        // Over runs of consecutive notifications the RR intervals received must add up to the time that passed.
        var runs = 0
        var rrTotal = 0.0
        var spanTotal = 0L
        val bad = mutableListOf<Map<String, Any?>>()
        var i = 0
        while (i < sorted.size) {
            var j = i
            while (j + 1 < sorted.size && sorted[j + 1].utcMs - sorted[j].utcMs <= RR_RUN_GAP_MS && sorted[j + 1].rr.isNotEmpty()) j++
            if (j > i && sorted[i].rr.isNotEmpty()) {
                val span = sorted[j].utcMs - sorted[i].utcMs
                val sum = (i + 1..j).sumOf { k -> sorted[k].rr.sum() } * 1000.0 / 1024.0
                runs++
                rrTotal += sum
                spanTotal += span
                val ratio = sum / span
                if (span >= RR_RUN_MIN_MS && (ratio < 0.9 || ratio > 1.1)) {
                    bad += linkedMapOf("start" to s.rel(sorted[i].utcMs), "span" to dur(span), "rrSum" to dur(sum.toLong()), "ratio" to fmt(ratio, 3))
                }
            }
            i = j + 1
        }
        capped(bad, 10, "RR_SUM_MISMATCH", Area.HR) { m ->
            add(
                Severity.WARNING, Area.HR, "RR_SUM_MISMATCH", null,
                "RR intervals from ${m["start"]} add up to ${m["rrSum"]} over ${m["span"]} of receipt time (ratio ${m["ratio"]}).",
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
            "runsOutside10Percent" to bad,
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

    /** ECG and accelerometer: sensor timestamps against the channel's sample rate. */
    private fun rawContinuity(r: RawFile): Map<String, Any?> {
        val rate = r.header["sampleRateHz"]?.toDoubleOrNull()
        val frames = r.frames.distinctBy { it.seq }.sortedBy { it.seq }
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
        var runSamples = 0L
        var runStart: Long? = null
        var runEnd: Long? = null
        val rates = mutableListOf<Double>()
        var prev: FrameInfo? = null
        for (fr in frames) {
            if ((fr.minDtNs ?: period.toLong()) <= 0 || (fr.maxDtNs ?: 0) > 3 * period) inFrameBad++
            val p = prev
            if (p?.lastTsNs != null && fr.firstTsNs != null) {
                val gap = fr.firstTsNs - p.lastTsNs
                if (gap <= 0) {
                    overlaps++
                } else if (gap > 3 * period) {
                    missing += gap / period - 1
                    gaps += p to gap
                    if (runStart != null && runEnd != null && runEnd > runStart) rates += (runSamples - 1) * 1e9 / (runEnd - runStart)
                    runStart = null
                    runSamples = 0
                }
            }
            if (fr.firstTsNs != null) {
                if (runStart == null) runStart = fr.firstTsNs
                runEnd = fr.lastTsNs
                runSamples += fr.samples
            }
            prev = fr
        }
        if (runStart != null && runEnd != null && runEnd > runStart) rates += (runSamples - 1) * 1e9 / (runEnd - runStart)
        val longGaps = gaps.filter { it.second > RAW_GAP_REPORT_NS }
        capped(longGaps, 10, "RAW_SAMPLE_GAP", Area.RAW) { (p, gap) ->
            val window = (p.receivedUtcMs - 10_000)..(p.receivedUtcMs + gap / 1_000_000)
            val lost = s.eventsOf(EventType.SENSOR_LOST).firstOrNull { it.utcMs in window }
            // Across an interruption the strap stream necessarily restarts; that gap is expected.
            val interrupted = s.eventsOf(EventType.INTERRUPTED, EventType.CONTINUE).firstOrNull { it.utcMs in window }
            add(
                if (interrupted != null) Severity.INFO else Severity.WARNING, Area.RAW, "RAW_SAMPLE_GAP", p.receivedUtcMs,
                "${r.channel}: sensor timestamps jump by ${dur(gap / 1_000_000)} after seq ${p.seq} (about ${(gap / period - 1).toLong()} samples missing).",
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
        val effective = rates.takeIf { it.isNotEmpty() }?.average()
        if (effective != null && abs(effective - rate) / rate > RATE_TOLERANCE) {
            add(Severity.WARNING, Area.RAW, "RAW_RATE_MISMATCH", null, "${r.channel}: sensor timestamps imply ${fmt(effective, 2)} Hz, the header says $rate Hz.", listOf("the header records other settings than the stream used", "the sensor timestamps are not in nanoseconds"))
        }
        // Sensor clock against the phone's monotonic clock over the whole channel.
        val first = frames.first()
        val last = frames.last()
        val phoneSpan = last.receivedElapsedNs - first.receivedElapsedNs
        val sensorSpan = (last.lastTsNs ?: 0) - (first.lastTsNs ?: 0)
        out["effectiveRateHz"] = fmt(effective, 3)
        out["gapsOver3Periods"] = gaps.size
        out["missingSamplesEstimate"] = missing.toLong()
        out["overlaps"] = overlaps
        out["framesWithIrregularSpacing"] = inFrameBad
        out["sensorVsPhoneClockPpm"] = if (phoneSpan > 60_000_000_000L && gaps.isEmpty()) fmt((sensorSpan - phoneSpan) * 1e6 / phoneSpan, 0) else null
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
        val points = s.hr.map { it.point() }
        val st = hrStats(points, s.active)
        val corrections = CorrectionLayer(s.corrections)
        val track = if (s.outdoor || s.fixes.isNotEmpty()) TrackBuilder.fromStored(s.sport, s.fixes.map { it.fix() }, s.active).summary() else null
        // Same formula as the app's SessionSummaries.store, algorithm version 1.
        val recomputed = linkedMapOf<String, Any?>(
            "elapsed_ms" to (s.endUtcMs - s.startUtcMs).coerceAtLeast(0),
            "active_ms" to s.active.totalMs(),
            "distance_m" to corrections.distanceM(track?.distanceM),
            "avg_hr" to st.averageBpm,
            "max_hr" to st.maxBpm?.toLong(),
            "hr_valid_ms" to st.validMs,
        )
        val stored = linkedMapOf<String, Any?>(
            "elapsed_ms" to row.long("elapsed_ms"), "active_ms" to row.long("active_ms"), "distance_m" to row.double("distance_m"),
            "avg_hr" to row.double("avg_hr"), "max_hr" to row.long("max_hr"), "hr_valid_ms" to row.long("hr_valid_ms"),
        )
        val diffs = recomputed.keys.filter { k -> !same(stored[k], recomputed[k]) }
        val computedAt = row.long("computed_utc_ms")
        if (version != KNOWN_SUMMARY_VERSION) {
            add(Severity.INFO, Area.SESSION, "SUMMARY_VERSION", null, "Summary algorithm version $version; this tool recomputes version $KNOWN_SUMMARY_VERSION, so differences may be expected.")
        } else if (diffs.isNotEmpty()) {
            val laterCorrection = s.corrections.any { computedAt != null && (it.createdUtcMs > computedAt || (it.revokedUtcMs ?: 0) > computedAt) }
            val laterData = computedAt != null && (s.events.any { it.utcMs > computedAt } || s.hr.any { it.utcMs > computedAt })
            add(
                Severity.WARNING, Area.SESSION, "SUMMARY_MISMATCH", computedAt,
                "Stored summary differs from a recomputation: " + diffs.joinToString { "$it stored ${stored[it]} vs ${recomputed[it]}" } + ".",
                buildList {
                    if (laterCorrection) add("a correction was made or revoked after the summary was computed (${iso(computedAt)})")
                    if (laterData) add("data were added after the summary was computed (continuation, late rows)")
                    add("the computation changed without a new algorithm version")
                    if ("distance_m" in diffs) add("the stored distance used another filter version than this build's default")
                },
            )
        }
        return linkedMapOf(
            "stored" to true,
            "algorithmVersion" to version,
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

    companion object {
        const val KNOWN_SUMMARY_VERSION = 1L
        const val CLOCK_JUMP_MS = 2_000L
        const val EVENT_RESIDUAL_MS = 2_000L
        const val OUT_OF_ORDER_MS = 1_000L
        const val GPS_OFFSET_MS = 2_000L
        const val TTFF_WARN_MS = 60_000L
        const val HR_GAP_MS = 5_000L
        const val HR_START_MS = 30_000L
        const val RR_RUN_GAP_MS = 3_000L
        const val RR_RUN_MIN_MS = 60_000L
        const val ARTEFACT_WARN_PERCENT = 5.0
        const val RAW_GAP_REPORT_NS = 1_000_000_000L
        const val RATE_TOLERANCE = 0.05
    }
}

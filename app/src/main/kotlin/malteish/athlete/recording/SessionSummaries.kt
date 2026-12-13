package malteish.athlete.recording

import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import malteish.athlete.data.HrSampleEntity
import malteish.athlete.data.LocationFixEntity
import malteish.athlete.data.RawStreamEntity
import malteish.athlete.data.SessionDao
import malteish.athlete.data.SessionEntity
import malteish.athlete.data.SessionEventEntity
import malteish.athlete.data.SessionSummaryEntity
import malteish.athlete.data.StoredCorrection
import malteish.athlete.data.toCorrection
import malteish.athlete.hrv.HrvResult
import malteish.athlete.hrv.RrInput
import malteish.athlete.hrv.RrNotification
import malteish.athlete.hrv.Span
import malteish.athlete.hrv.analyseHrv

/** Everything the detail screen and the GPX export need, computed from the stored rows. */
class SessionDetails(
    val session: SessionEntity,
    val events: List<SessionEventEntity>,
    val active: List<Interval>,
    val activeMs: Long,
    val elapsedMs: Long,
    val endUtcMs: Long,
    val hr: List<HrPoint>,
    val hrStats: HrStats,
    val hrSampleCount: Int,
    val rrCount: Int,
    val fixCount: Int,
    /** Null for indoor sessions. */
    val track: TrackSummary?,
    val rawStreams: List<RawStreamEntity>,
    val rawBytes: Long,
    /** RR correction and HRV over active time; null without any RR interval. */
    val hrv: HrvResult?,
) {
    val sport: Sport get() = Sport.valueOf(session.sport)
    val state: SessionState get() = SessionState.valueOf(session.state)
}

/** See [SessionSummaries.light]. */
class LightDetails(val session: SessionEntity, val active: List<Interval>, val hr: List<HrPoint>, val track: TrackSummary?) {
    val sport: Sport get() = Sport.valueOf(session.sport)
}

@Singleton
class SessionSummaries @Inject constructor(
    private val dao: SessionDao,
    private val raw: RawStreamStore,
) {
    suspend fun details(id: String, nowUtcMs: Long = System.currentTimeMillis()): SessionDetails? {
        val session = dao.session(id) ?: return null
        val events = dao.events(id)
        val (end, active, spans) = timeline(session, events, nowUtcMs)
        val hrRows = dao.hrSamples(id)
        val hr = hrRows.map { it.toPoint() }
        val fixes = dao.locationFixes(id)
        val track = trackOf(session, fixes, spans)
        return SessionDetails(
            session = session,
            events = events,
            active = active,
            activeMs = active.totalMs(),
            elapsedMs = (end - session.startUtcMs).coerceAtLeast(0),
            endUtcMs = end,
            hr = hr,
            hrStats = hrStats(hr, active),
            hrSampleCount = hrRows.size,
            rrCount = hrRows.sumOf { (it.rr1024?.size ?: 0) / 2 },
            fixCount = fixes.size,
            track = track,
            rawStreams = dao.rawStreams(id),
            rawBytes = raw.sessionBytes(id),
            hrv = hrvOf(hrRows, active),
        )
    }

    /**
     * Only what figures across many sessions need (TRIMP, speed at similar heart rate): heart rate, active intervals
     * and, if [withTrack], the track. Skips raw files and the HRV analysis that [details] does. Null if the session
     * is gone.
     */
    suspend fun light(id: String, withTrack: Boolean = false, nowUtcMs: Long = System.currentTimeMillis()): LightDetails? {
        val session = dao.session(id) ?: return null
        val (_, active, spans) = timeline(session, dao.events(id), nowUtcMs)
        val hr = dao.hrSamples(id).map { it.toPoint() }
        val track = if (withTrack && session.outdoor) trackOf(session, dao.locationFixes(id), spans) else null
        return LightDetails(session, active, hr, track)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var refresh: Job? = null

    /** Starts [refreshStale] once per process in the background; called at app start. */
    @Synchronized
    fun startRefresh() {
        if (refresh == null) {
            refresh = scope.launch {
                val n = runCatching { refreshStale() }.onFailure { Log.e(TAG, "summary refresh", it) }.getOrNull()
                if (n != null && n > 0) Log.i(TAG, "refreshed $n session summaries")
            }
        }
    }

    private val writer = SummaryWriter(DaoSummaryStore(dao), logError = { msg, e -> Log.e(TAG, msg, e) })

    /**
     * Stores the derived figures used by the session list and the plan; called when a session is finished, after a
     * correction, on view of an outdated summary and by [refreshStale]. See [SummaryWriter.store].
     */
    suspend fun store(id: String) {
        writer.store(id)
    }

    /** See [SummaryWriter.refreshStale]. */
    suspend fun refreshStale(): Int = writer.refreshStale()

    private fun hrvOf(rows: List<HrSampleEntity>, active: List<Interval>): HrvResult? {
        val notifications = rows.mapNotNull { r -> r.rr1024?.let { RrNotification(r.utcMs, decodeRr(it), r.contact) } }
        if (notifications.none { it.rr1024.isNotEmpty() }) return null
        return analyseHrv(RrInput(notifications, active.map { Span(it.startMs, it.endMs) }))
    }

    companion object {
        private const val TAG = "SessionSummaries"

        /**
         * Bump when any figure in the summary is computed differently; outdated rows of finished sessions are
         * recomputed at app start ([refreshStale]) and on view. 2: distance filter v2 bridges reception gaps.
         */
        const val ALGORITHM_VERSION = 2

        /**
         * The summary row from the stored rows of a session. A distance entered or corrected afterwards (spec 3.3)
         * takes precedence over the GPS distance; a revoked correction no longer does.
         */
        fun summaryOf(
            session: SessionEntity,
            events: List<SessionEventEntity>,
            hrRows: List<HrSampleEntity>,
            fixes: List<LocationFixEntity>,
            corrections: List<StoredCorrection>,
            computedUtcMs: Long,
        ): SessionSummaryEntity {
            val (end, active, spans) = timeline(session, events, computedUtcMs)
            val track = trackOf(session, fixes, spans)
            val hr = hrStats(hrRows.map { it.toPoint() }, active)
            val layer = CorrectionLayer(corrections.mapNotNull { it.toCorrection() })
            return SessionSummaryEntity(
                sessionId = session.id,
                algorithmVersion = ALGORITHM_VERSION,
                computedUtcMs = computedUtcMs,
                elapsedMs = (end - session.startUtcMs).coerceAtLeast(0),
                activeMs = active.totalMs(),
                distanceM = layer.distanceM(track?.distanceM),
                avgHr = hr.averageBpm,
                maxHr = hr.maxBpm,
                hrValidMs = hr.validMs,
            )
        }

        /** End time, active intervals and spans; a live session runs until [nowUtcMs]. */
        internal fun timeline(session: SessionEntity, events: List<SessionEventEntity>, nowUtcMs: Long): Timeline {
            val timed = events.mapNotNull { it.toTimed() }
            val live = SessionStateMachine.isLive(SessionState.valueOf(session.state))
            val end = session.endUtcMs ?: if (live) nowUtcMs else (session.lastPersistedUtcMs ?: session.startUtcMs)
            val spans = activeSpans(timed, openEndMs = if (live) end else null)
            return Timeline(end, spans.map { it.interval }, spans)
        }

        internal fun trackOf(session: SessionEntity, fixes: List<LocationFixEntity>, spans: List<ActiveSpan>): TrackSummary? =
            if (session.outdoor || fixes.isNotEmpty()) {
                TrackBuilder.fromStored(Sport.valueOf(session.sport), fixes.map { it.toFix() }, spans).summary()
            } else {
                null
            }
    }
}

internal data class Timeline(val endUtcMs: Long, val active: List<Interval>, val spans: List<ActiveSpan>)

fun SessionEventEntity.toTimed(): TimedEvent? = runCatching { TimedEvent(EventType.valueOf(type), utcMs, seq) }.getOrNull()

fun HrSampleEntity.toPoint() = HrPoint(utcMs, bpm, valid = bpm > 0 && contact != false, contact = contact)

fun LocationFixEntity.toFix() = Fix(utcMs, latitude, longitude, horizontalAccuracyM, speedMps, mslAltitudeM, seq)

/** RR intervals in 1/1024 s as unsigned 16-bit little-endian values. */
fun encodeRr(values: IntArray): ByteArray? {
    if (values.isEmpty()) return null
    val buf = ByteBuffer.allocate(values.size * 2).order(ByteOrder.LITTLE_ENDIAN)
    values.forEach { buf.putShort(it.coerceIn(0, 0xFFFF).toShort()) }
    return buf.array()
}

fun decodeRr(bytes: ByteArray?): IntArray {
    if (bytes == null) return IntArray(0)
    val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    return IntArray(bytes.size / 2) { buf.short.toInt() and 0xFFFF }
}

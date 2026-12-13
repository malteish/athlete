package malteish.athlete.recording

import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
        val (end, active) = timeline(session, events, nowUtcMs)
        val hrRows = dao.hrSamples(id)
        val hr = hrRows.map { it.toPoint() }
        val fixes = dao.locationFixes(id)
        val track = trackOf(session, fixes, active)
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
        val timed = dao.events(id).mapNotNull { e -> runCatching { TimedEvent(EventType.valueOf(e.type), e.utcMs) }.getOrNull() }
        val state = SessionState.valueOf(session.state)
        val end = session.endUtcMs ?: if (SessionStateMachine.isLive(state)) nowUtcMs else (session.lastPersistedUtcMs ?: session.startUtcMs)
        val active = activeIntervals(timed, openEndMs = if (SessionStateMachine.isLive(state)) end else null)
        val hr = dao.hrSamples(id).map { it.toPoint() }
        val track = if (withTrack && session.outdoor) {
            TrackBuilder.fromStored(Sport.valueOf(session.sport), dao.locationFixes(id).map { it.toFix() }, active).summary()
        } else {
            null
        }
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

    /** Serialises [store], so the last write always reflects the newest corrections. */
    private val storeLock = Mutex()

    /**
     * Stores the derived figures used by the session list and the plan; called when a session is finished, after a
     * correction and by [refreshStale]. Reads everything inside the lock, so a concurrent call cannot overwrite a
     * newer correction with an older state.
     */
    suspend fun store(id: String) = storeLock.withLock {
        val session = dao.session(id) ?: return@withLock
        dao.upsertSummary(
            summaryOf(session, dao.events(id), dao.hrSamples(id), dao.locationFixes(id), dao.corrections(id), System.currentTimeMillis()),
        )
    }

    /**
     * Recomputes the summaries of finished sessions that are missing or older than [ALGORITHM_VERSION], so history
     * and plan views do not mix figures of different filter versions. Idempotent and safe to interrupt: each
     * session is one upsert, and what was not done is still stale at the next start. Sessions still recording,
     * paused or interrupted are not finished and are left alone. Returns the number of refreshed sessions.
     */
    suspend fun refreshStale(): Int {
        var n = 0
        for (id in dao.staleFinishedSummaries(SessionState.FINISHED.name, ALGORITHM_VERSION)) {
            try {
                store(id)
                n++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // One broken session must not block the others; it stays stale and is tried again next start.
                Log.e(TAG, "summary refresh $id", e)
            }
        }
        return n
    }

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
            val (end, active) = timeline(session, events, computedUtcMs)
            val track = trackOf(session, fixes, active)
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

        /** End time and active intervals; a live session runs until [nowUtcMs]. */
        internal fun timeline(session: SessionEntity, events: List<SessionEventEntity>, nowUtcMs: Long): Pair<Long, List<Interval>> {
            val timed = events.mapNotNull { e -> runCatching { TimedEvent(EventType.valueOf(e.type), e.utcMs) }.getOrNull() }
            val live = SessionStateMachine.isLive(SessionState.valueOf(session.state))
            val end = session.endUtcMs ?: if (live) nowUtcMs else (session.lastPersistedUtcMs ?: session.startUtcMs)
            return end to activeIntervals(timed, openEndMs = if (live) end else null)
        }

        internal fun trackOf(session: SessionEntity, fixes: List<LocationFixEntity>, active: List<Interval>): TrackSummary? =
            if (session.outdoor || fixes.isNotEmpty()) {
                TrackBuilder.fromStored(Sport.valueOf(session.sport), fixes.map { it.toFix() }, active).summary()
            } else {
                null
            }
    }
}

fun HrSampleEntity.toPoint() = HrPoint(utcMs, bpm, valid = bpm > 0 && contact != false, contact = contact)

fun LocationFixEntity.toFix() = Fix(utcMs, latitude, longitude, horizontalAccuracyM, speedMps, mslAltitudeM)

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

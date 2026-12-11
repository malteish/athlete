package malteish.athlete.recording

import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import javax.inject.Singleton
import malteish.athlete.data.HrSampleEntity
import malteish.athlete.data.LocationFixEntity
import malteish.athlete.data.RawStreamEntity
import malteish.athlete.data.SessionDao
import malteish.athlete.data.SessionEntity
import malteish.athlete.data.SessionEventEntity
import malteish.athlete.data.SessionSummaryEntity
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
        val timed = events.mapNotNull { e -> runCatching { TimedEvent(EventType.valueOf(e.type), e.utcMs) }.getOrNull() }
        val state = SessionState.valueOf(session.state)
        val end = session.endUtcMs ?: if (SessionStateMachine.isLive(state)) nowUtcMs else (session.lastPersistedUtcMs ?: session.startUtcMs)
        val active = activeIntervals(timed, openEndMs = if (SessionStateMachine.isLive(state)) end else null)
        val hrRows = dao.hrSamples(id)
        val hr = hrRows.map { it.toPoint() }
        val fixes = dao.locationFixes(id)
        val track = if (session.outdoor || fixes.isNotEmpty()) {
            TrackBuilder.fromStored(Sport.valueOf(session.sport), fixes.map { it.toFix() }, active).summary()
        } else {
            null
        }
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

    /** Stores the derived figures used by the session list; called when a session is finished. */
    suspend fun store(id: String) {
        val d = details(id) ?: return
        // A distance entered or corrected afterwards (spec 3.3) takes precedence over the GPS distance.
        val corrections = CorrectionLayer(dao.corrections(id).mapNotNull { it.toCorrection() })
        dao.upsertSummary(
            SessionSummaryEntity(
                sessionId = id,
                algorithmVersion = ALGORITHM_VERSION,
                computedUtcMs = System.currentTimeMillis(),
                elapsedMs = d.elapsedMs,
                activeMs = d.activeMs,
                distanceM = corrections.distanceM(d.track?.distanceM),
                avgHr = d.hrStats.averageBpm,
                maxHr = d.hrStats.maxBpm,
                hrValidMs = d.hrStats.validMs,
            ),
        )
    }

    private fun hrvOf(rows: List<HrSampleEntity>, active: List<Interval>): HrvResult? {
        val notifications = rows.mapNotNull { r -> r.rr1024?.let { RrNotification(r.utcMs, decodeRr(it), r.contact) } }
        if (notifications.none { it.rr1024.isNotEmpty() }) return null
        return analyseHrv(RrInput(notifications, active.map { Span(it.startMs, it.endMs) }))
    }

    companion object {
        /** Bump when any figure in the summary is computed differently; outdated rows are recomputed on view. */
        const val ALGORITHM_VERSION = 1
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

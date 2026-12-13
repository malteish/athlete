package malteish.athlete.data

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import malteish.athlete.recording.Correction
import malteish.athlete.recording.CorrectionField
import malteish.athlete.recording.CorrectionLayer
import malteish.athlete.recording.EventType
import malteish.athlete.recording.SessionState
import malteish.athlete.recording.SessionSummaries
import malteish.athlete.recording.Sport
import malteish.athlete.recording.Uuid7

/** A session entered afterwards without sensor data (spec 3.3). */
data class ManualSession(
    val sport: Sport,
    val outdoor: Boolean,
    val date: LocalDate,
    val startTime: LocalTime,
    val durationMs: Long,
    val zone: ZoneId,
    /** Already validated stored forms, see [CorrectionField.validate]; null when not entered. */
    val distanceM: String? = null,
    val rpe: String? = null,
    val note: String? = null,
) {
    val startUtcMs: Long get() = date.atTime(startTime).atZone(zone).toInstant().toEpochMilli()
    val endUtcMs: Long get() = startUtcMs + durationMs

    /** Why the entry cannot be saved, or null. */
    fun problem(nowUtcMs: Long): Problem? = when {
        durationMs <= 0 || durationMs > MAX_DURATION_MS -> Problem.DURATION
        endUtcMs > nowUtcMs + FUTURE_TOLERANCE_MS -> Problem.IN_FUTURE
        else -> null
    }

    enum class Problem { DURATION, IN_FUTURE }

    companion object {
        const val MAX_DURATION_MS = 24 * 3600 * 1000L
        const val FUTURE_TOLERANCE_MS = 60_000L
    }
}

fun StoredCorrection.toCorrection(): Correction? = with(row) {
    runCatching { Correction(id, CorrectionField.valueOf(field), value, createdUtcMs, revokedUtcMs, seq) }.getOrNull()
}

/**
 * Entering, correcting and undoing (spec 3.3). Recorded rows are never changed: values entered afterwards and
 * corrections are rows in `session_correction`; undo revokes a row, it does not delete it, so the history stays.
 */
@Singleton
class SessionEditing @Inject constructor(
    private val dao: SessionDao,
    private val summaries: SessionSummaries,
    private val weeks: malteish.athlete.plan.StoredWeekUpdater,
) {
    /** Stores a manual session; its distance, exertion and note are its first correction rows. Returns its id. */
    suspend fun createManual(entry: ManualSession, nowUtcMs: Long): String {
        require(entry.problem(nowUtcMs) == null) { "invalid manual session" }
        val start = entry.startUtcMs
        val end = entry.endUtcMs
        val id = Uuid7.generate(nowUtcMs)
        val session = SessionEntity(
            id = id,
            sport = entry.sport.name,
            outdoor = entry.outdoor,
            state = SessionState.FINISHED.name,
            startUtcMs = start,
            endUtcMs = end,
            timeZone = entry.zone.id,
            localDate = entry.date.toString(),
            lastSeq = 2,
            lastPersistedUtcMs = end,
            sensorId = null,
            sensorName = null,
            manual = true,
        )
        // elapsed_ns -1: no monotonic clock exists for times entered by hand.
        val events = listOf(
            SessionEventEntity(id, 1, EventType.START.name, start, -1, "manual"),
            SessionEventEntity(id, 2, EventType.STOP.name, end, -1, "manual"),
        )
        val values = listOfNotNull(
            entry.distanceM?.let { CorrectionField.DISTANCE_M to it },
            entry.rpe?.let { CorrectionField.RPE to it },
            entry.note?.takeIf { it.isNotEmpty() }?.let { CorrectionField.NOTE to it },
        ).map { (field, value) -> SessionCorrectionEntity(Uuid7.generate(nowUtcMs), id, field.name, value, nowUtcMs, null) }
        // A finished workout dated in a stored plan week updates that week in the same transaction (spec 3.4).
        weeks.insertManualSession(session, events, values)
        summaries.store(id)
        return id
    }

    /** Adds a correction of [field]; [storedValue] must come from [CorrectionField.validate] or be null to clear. */
    suspend fun correct(sessionId: String, field: CorrectionField, storedValue: String?, nowUtcMs: Long) {
        val row = SessionCorrectionEntity(Uuid7.generate(nowUtcMs), sessionId, field.name, storedValue, nowUtcMs, null)
        if (field == CorrectionField.DISTANCE_M) dao.insertDistanceCorrection(row, Uuid7.generate(nowUtcMs)) else dao.insertCorrectionsInvalidating(listOf(row))
        refreshSummary(sessionId)
    }

    /** Takes a correction back; the previous value applies again. */
    suspend fun revoke(sessionId: String, correctionId: String, nowUtcMs: Long) {
        dao.revokeCorrectionInvalidating(sessionId, correctionId, nowUtcMs)
        refreshSummary(sessionId)
    }

    suspend fun layer(sessionId: String): CorrectionLayer = CorrectionLayer(dao.corrections(sessionId).mapNotNull { it.toCorrection() })

    /** Sessions overlapping the given time, offered as possible duplicates before saving (spec 3.3). */
    suspend fun overlapping(startUtcMs: Long, endUtcMs: Long): List<SessionEntity> = dao.overlapping(startUtcMs, endUtcMs)

    /**
     * Recomputes the summary right after the correction committed. Not cancellable, so leaving the screen cannot stop
     * it halfway; should the process die first, the invalidated row shows no distance until the next start recomputes it.
     */
    private suspend fun refreshSummary(sessionId: String) = withContext(NonCancellable) {
        val s = dao.session(sessionId) ?: return@withContext
        if (s.state == SessionState.FINISHED.name) summaries.store(sessionId)
    }
}

package malteish.athlete.recording

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import malteish.athlete.data.DISTANCE_FIELDS
import malteish.athlete.data.HrSampleEntity
import malteish.athlete.data.LocationFixEntity
import malteish.athlete.data.SessionDao
import malteish.athlete.data.SessionEntity
import malteish.athlete.data.SessionEventEntity
import malteish.athlete.data.SessionSummaryEntity
import malteish.athlete.data.StoredCorrection
import malteish.athlete.data.toCorrection

/**
 * The rows the summary cache reads and writes. [DaoSummaryStore] in the app; tests run the same SQL
 * ([malteish.athlete.data.STALE_SUMMARIES_SQL], [malteish.athlete.data.WRITE_SUMMARY_IF_CURRENT_SQL]) on the JVM.
 */
interface SummaryStore {
    suspend fun staleFinished(version: Int): List<String>
    suspend fun session(id: String): SessionEntity?
    suspend fun events(id: String): List<SessionEventEntity>
    suspend fun hrSamples(id: String): List<HrSampleEntity>
    suspend fun locationFixes(id: String): List<LocationFixEntity>
    suspend fun locationFixCount(id: String): Long
    suspend fun corrections(id: String): List<StoredCorrection>
    suspend fun summary(id: String): SessionSummaryEntity?

    /**
     * Writes [row] in one statement, only if the session still exists and its distance corrections still have
     * [correctionCount] rows of which [revokedCount] are revoked (corrections are only appended or revoked, so any
     * change in between alters these counts).
     */
    suspend fun writeIfCurrent(row: SessionSummaryEntity, correctionCount: Int, revokedCount: Int)
}

class DaoSummaryStore(private val dao: SessionDao) : SummaryStore {
    override suspend fun staleFinished(version: Int) = dao.staleFinishedSummaries(SessionState.FINISHED.name, version)
    override suspend fun session(id: String) = dao.session(id)
    override suspend fun events(id: String) = dao.events(id)
    override suspend fun hrSamples(id: String) = dao.hrSamples(id)
    override suspend fun locationFixes(id: String) = dao.locationFixes(id)
    override suspend fun locationFixCount(id: String) = dao.locationFixCount(id)
    override suspend fun corrections(id: String) = dao.corrections(id)
    override suspend fun summary(id: String) = dao.summary(id)
    override suspend fun writeIfCurrent(row: SessionSummaryEntity, correctionCount: Int, revokedCount: Int) = with(row) {
        dao.writeSummaryIfCurrent(
            sessionId, algorithmVersion, computedUtcMs, elapsedMs, activeMs, distanceM, avgHr, maxHr, hrValidMs, correctionCount, revokedCount,
        )
    }
}

/** Outcome of [SummaryWriter.store]. */
enum class StoreOutcome {
    /** The summary was computed and the conditional write issued. */
    WRITTEN,

    /** The session does not exist (any more). */
    GONE,

    /** An outdoor session without any stored fix keeps its non-zero stored distance; see [SummaryWriter.store]. */
    KEPT,
}

/**
 * Computes and writes cached session summaries. Writes are serialised and conditional: a write never recreates the
 * summary of a deleted session and never stores a figure computed from corrections that changed in the meantime
 * (every correction mutation also invalidates the summary in its own transaction, see
 * [malteish.athlete.data.SessionDao.insertCorrectionsInvalidating]).
 */
class SummaryWriter(
    private val db: SummaryStore,
    private val nowUtcMs: () -> Long = System::currentTimeMillis,
    private val logError: (String, Throwable) -> Unit = { _, _ -> },
) {
    private val lock = Mutex()

    /**
     * Recomputes the summary of [id]. One exception: a recorded outdoor session that has no stored fix at all (not
     * expected; possible after external damage) while its summary holds a non-zero distance and no distance
     * correction is in force keeps that row untouched, at its old version, instead of having its distance replaced
     * by zero. This check reads only counts, so repeating it at every start costs little. Only a distance
     * correction invalidates a summary (version 0); after one, the stored distance may be the corrected value, so it
     * is not kept: once a correction replaced the figure of such a session, revoking it leaves the GPS distance
     * that can still be computed (zero), never the revoked value.
     */
    suspend fun store(id: String): StoreOutcome = lock.withLock {
        val session = db.session(id) ?: return@withLock StoreOutcome.GONE
        val corrections = db.corrections(id)
        if (keepsDistance(session, corrections)) return@withLock StoreOutcome.KEPT
        val row = SessionSummaries.summaryOf(session, db.events(id), db.hrSamples(id), db.locationFixes(id), corrections, nowUtcMs())
        val distance = corrections.filter { it.row.field in DISTANCE_FIELDS }
        db.writeIfCurrent(row, distance.size, distance.count { it.row.revokedUtcMs != null })
        StoreOutcome.WRITTEN
    }

    private suspend fun keepsDistance(session: SessionEntity, corrections: List<StoredCorrection>): Boolean {
        if (!session.outdoor || session.manual || db.locationFixCount(session.id) > 0) return false
        val old = db.summary(session.id) ?: return false
        if (old.algorithmVersion < 1 || (old.distanceM ?: 0.0) <= 0.0) return false
        return CorrectionLayer(corrections.mapNotNull { it.toCorrection() }).active(CorrectionField.DISTANCE_M) == null
    }

    /**
     * Recomputes the summaries of finished sessions that are missing, invalidated or older than
     * [SessionSummaries.ALGORITHM_VERSION], so history and plan views do not mix figures of different filter
     * versions. Idempotent and safe to interrupt: each session is one write, and what was not done is still stale at
     * the next start. Recording, paused and interrupted sessions are not finished and are left alone. Returns the
     * number of sessions written.
     */
    suspend fun refreshStale(): Int {
        var n = 0
        for (id in db.staleFinished(SessionSummaries.ALGORITHM_VERSION)) {
            try {
                if (store(id) == StoreOutcome.WRITTEN) n++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // One broken session must not block the others; it stays stale and is tried again next start.
                logError("summary refresh $id", e)
            }
        }
        return n
    }
}

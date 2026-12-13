package malteish.athlete.morning

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import malteish.athlete.data.MorningDao
import malteish.athlete.data.MorningHrSampleEntity
import malteish.athlete.data.MorningMeasurementEntity
import malteish.athlete.data.MorningProtocolEntity
import malteish.athlete.data.MorningResultEntity
import malteish.athlete.hrv.Breathing
import malteish.athlete.hrv.HrvParams
import malteish.athlete.hrv.MeasurementTiming
import malteish.athlete.hrv.MorningParams
import malteish.athlete.hrv.MorningProtocol
import malteish.athlete.hrv.MorningResult
import malteish.athlete.hrv.Posture
import malteish.athlete.hrv.RawStatus
import malteish.athlete.hrv.RrCorrectionParams
import malteish.athlete.hrv.RrNotification
import malteish.athlete.hrv.analyseMorning
import malteish.athlete.recording.decodeRr

/** Lifecycle of a morning measurement. An aborted measurement is deleted, so it has no state. */
enum class MeasurementState {
    RECORDING,

    /** Ran to the end of its window. */
    COMPLETE,

    /** The app was ended during the measurement; kept, but never valid. */
    INTERRUPTED,
}

/** A protocol with its version number. */
data class VersionedProtocol(val version: Int, val protocol: MorningProtocol)

/** Everything the result screen needs; the analysis is recomputed from the stored samples. */
class MorningDetails(
    val measurement: MorningMeasurementEntity,
    val protocol: VersionedProtocol,
    val notifications: List<RrNotification>,
    val result: MorningResult,
    val bpm: List<Pair<Long, Int>>,
)

@Singleton
class MorningRepository @Inject constructor(private val dao: MorningDao, private val blindMode: HrvBlindMode) {
    /** The protocol for the next measurement; version 1 is the default and is created on first use. */
    suspend fun currentProtocol(): VersionedProtocol = withContext(Dispatchers.IO) {
        dao.latestProtocol()?.toVersioned() ?: run {
            dao.insertProtocol(MorningProtocol.DEFAULT.toEntity(1, System.currentTimeMillis()))
            VersionedProtocol(1, MorningProtocol.DEFAULT)
        }
    }

    fun observeCurrentProtocol(): Flow<VersionedProtocol?> = dao.observeLatestProtocol().map { it?.toVersioned() }

    fun observeProtocols(): Flow<List<VersionedProtocol>> = dao.observeProtocols().map { list -> list.map { it.toVersioned() } }

    /** Saves [protocol] as the new default. Unchanged: keeps the current version; changed: the next version. */
    suspend fun saveProtocol(protocol: MorningProtocol): VersionedProtocol = withContext(Dispatchers.IO) {
        val current = currentProtocol()
        if (current.protocol == protocol) return@withContext current
        val next = VersionedProtocol(current.version + 1, protocol)
        dao.insertProtocol(protocol.toEntity(next.version, System.currentTimeMillis()))
        next
    }

    suspend fun details(id: String): MorningDetails? = withContext(Dispatchers.IO) {
        val m = dao.measurement(id) ?: return@withContext null
        val protocol = dao.protocol(m.protocolVersion)?.toVersioned() ?: return@withContext null
        val samples = dao.samples(id)
        val notifications = samples.map { it.toNotification() }
        MorningDetails(m, protocol, notifications, analyse(m, notifications), samples.map { it.utcMs to it.bpm })
    }

    /** Computes the figures of an ended measurement from its samples and stores them. */
    suspend fun computeAndStore(id: String) = withContext(Dispatchers.IO) {
        val m = dao.measurement(id) ?: return@withContext
        if (m.state == MeasurementState.RECORDING.name) return@withContext
        val result = analyse(m, dao.samples(id).map { it.toNotification() })
        dao.upsertResult(result.toEntity(id, System.currentTimeMillis()))
    }

    /** Recomputes every ended measurement whose figures are missing or stem from an older method version. */
    suspend fun recomputeOutdated() = withContext(Dispatchers.IO) {
        dao.outdated(RrCorrectionParams.VERSION, HrvParams.VERSION, MorningParams.VERSION).forEach { computeAndStore(it) }
    }

    /**
     * Saves the note. While the measurement's values have not been shown (blind mode, spec 3.11) it is also kept as the
     * blind note; a later edit leaves that untouched and records when it was made.
     */
    suspend fun setNote(id: String, note: String?, nowUtcMs: Long = System.currentTimeMillis()) = withContext(Dispatchers.IO) {
        val m = dao.measurement(id) ?: return@withContext
        val current = NoteFields(m.note, m.blindNote, m.blindNoteUtcMs, m.noteEditedUtcMs)
        val next = BlindNotes.update(current, note, BlindNotes.stillBlind(m.blind, m.startUtcMs, blindMode.current()), nowUtcMs)
        if (next != current) dao.setNote(id, next.note, next.blindNote, next.blindNoteUtcMs, next.noteEditedUtcMs)
    }

    /** The validity of a measurement without any figure, for blind mode; null if it does not exist. */
    suspend fun blindView(id: String): BlindResultView? = withContext(Dispatchers.IO) {
        val m = dao.measurement(id) ?: return@withContext null
        val r = dao.result(id)
        BlindResultView(m, dao.protocol(m.protocolVersion)?.toVersioned(), BlindOutcome.of(r?.validity, r?.noContactCount ?: 0))
    }

    /** Every ended measurement with its figures and notes, whatever is shown on screen (for an explicit export). */
    suspend fun listAll() = withContext(Dispatchers.IO) { dao.list() }

    suspend fun delete(id: String) = withContext(Dispatchers.IO) { dao.deleteMeasurement(id) }

    private fun analyse(m: MorningMeasurementEntity, notifications: List<RrNotification>): MorningResult =
        analyseMorning(notifications, m.windowStartUtcMs, m.windowEndUtcMs, completed = m.state == MeasurementState.COMPLETE.name)
}

fun MorningHrSampleEntity.toNotification() = RrNotification(utcMs, decodeRr(rr1024), contact)

fun MorningProtocolEntity.toVersioned() = VersionedProtocol(
    version,
    MorningProtocol(
        posture = Posture.valueOf(posture),
        timing = MeasurementTiming.valueOf(timing),
        breathing = Breathing.valueOf(breathing),
        pacedBreathsPerMin = pacedBreathsPerMin,
        stabilisationS = stabilisationS,
        measurementS = measurementS,
    ),
)

fun MorningProtocol.toEntity(version: Int, createdUtcMs: Long) = MorningProtocolEntity(
    version = version,
    createdUtcMs = createdUtcMs,
    posture = posture.name,
    timing = timing.name,
    breathing = breathing.name,
    pacedBreathsPerMin = pacedBreathsPerMin,
    stabilisationS = stabilisationS,
    measurementS = measurementS,
)

/** The stored, re-computable summary of [MorningResult] (counts refer to intervals received in the window). */
fun MorningResult.toEntity(id: String, computedUtcMs: Long): MorningResultEntity {
    val c = correction
    val inWindow = c.raw.count { it.status != RawStatus.INACTIVE }
    return MorningResultEntity(
        measurementId = id,
        correctionVersion = RrCorrectionParams.VERSION,
        hrvVersion = HrvParams.VERSION,
        morningVersion = MorningParams.VERSION,
        computedUtcMs = computedUtcMs,
        validity = validity.name,
        restingHrValid = restingHrValid,
        restingHrBpm = restingHrBpm,
        rmssdMs = rmssdMs,
        lnRmssd = lnRmssd,
        sdnnMs = hrv.sdnnMs,
        meanNnMs = hrv.meanNnMs,
        receivedCount = inWindow,
        analysedCount = c.analysedRawCount,
        correctedCount = c.correctedRawCount,
        missedCount = c.count(RawStatus.MISSED_SPLIT),
        extraCount = c.count(RawStatus.EXTRA_MERGED),
        longCount = c.count(RawStatus.LONG_REPLACED),
        shortCount = c.count(RawStatus.SHORT_REPLACED),
        removedCount = c.count(RawStatus.REMOVED_IMPOSSIBLE),
        noContactCount = c.count(RawStatus.NO_CONTACT),
        shortSegmentCount = c.count(RawStatus.SHORT_SEGMENT),
        artifactPercent = c.artifactPercent,
        validMs = c.validMs,
        longestMs = c.longestSegmentMs,
    )
}

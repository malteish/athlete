package malteish.athlete.hrv

/*
 * The morning measurement (spec 3.11): resting heart rate and HRV under a documented protocol, method version
 * [MorningParams.VERSION]. Method sheet: docs/methods/morning-measurement.md; keep both in step.
 */

enum class Posture { LYING, SITTING, STANDING }

/** When the measurement is taken. The actual clock time is stored with every measurement. */
enum class MeasurementTiming {
    /** Right after waking, after the toilet, before coffee, food, messages or exercise. */
    AFTER_WAKING,

    /** Some other fixed routine, described in the measurement's note. */
    OTHER,
}

enum class Breathing {
    /** Relaxed, unpaced breathing: the usual choice for daily monitoring. */
    SPONTANEOUS,

    /** Breathing to a fixed rate; changes RMSSD markedly, so it is a different test. */
    PACED,
}

/**
 * The conditions a measurement is taken under. A protocol is immutable: changing any field creates a new
 * protocol version, which makes the change visible in the trend and restarts the baseline.
 */
data class MorningProtocol(
    val posture: Posture = Posture.LYING,
    val timing: MeasurementTiming = MeasurementTiming.AFTER_WAKING,
    val breathing: Breathing = Breathing.SPONTANEOUS,
    /** Breaths per minute; set exactly when [breathing] is [Breathing.PACED]. */
    val pacedBreathsPerMin: Double? = null,
    /** Settling time before the measurement window; recorded, but not analysed. */
    val stabilisationS: Int = 60,
    /** Length of the analysed window. */
    val measurementS: Int = 120,
) {
    init {
        require(stabilisationS in 0..600) { "stabilisation must be 0..600 s" }
        require(measurementS in 60..600) { "measurement window must be 60..600 s" }
        require((breathing == Breathing.PACED) == (pacedBreathsPerMin != null)) { "a breathing rate belongs to paced breathing only" }
        pacedBreathsPerMin?.let { require(it in 3.0..30.0) { "breathing rate must be 3..30 per minute" } }
    }

    val totalS: Int get() = stabilisationS + measurementS

    companion object {
        /** Research report 02, 1.2–1.4: lying, right after waking, free breathing, 60 s settling, 120 s analysed. */
        val DEFAULT = MorningProtocol()
        val STABILISATION_CHOICES_S = listOf(60, 90, 120)
        val MEASUREMENT_CHOICES_S = listOf(60, 120, 180, 300)
    }
}

/**
 * Validity rule of the morning measurement. On top of the HRV rule (at most 5 % corrected intervals, a product
 * convention) the longest uninterrupted stretch must reach [minLongestStretchMs]: 60 s of contiguous data is the
 * shortest recording with good agreement to 5 min at rest (Esco & Flatt 2014), and the window must be complete.
 */
data class MorningParams(
    val minLongestStretchMs: Long = 60_000,
    val correction: RrCorrectionParams = RrCorrectionParams(),
    val hrv: HrvParams = HrvParams(),
) {
    companion object {
        /** Bump whenever a default above, the window rule or the resting-HR definition changes. */
        const val VERSION = 1
    }
}

enum class MorningValidity {
    VALID,

    /** The measurement did not run to the end of its window (the app was ended). */
    INTERRUPTED,

    /** No RR intervals in the window. */
    NO_RR,

    /** More than [HrvParams.maxArtifactPercent] of the analysed intervals were corrected. */
    TOO_MANY_ARTIFACTS,

    /** The longest uninterrupted stretch is shorter than [MorningParams.minLongestStretchMs]. */
    TOO_SHORT,
}

class MorningResult(
    val params: MorningParams,
    /** The analysis of the window only; beats before it are [RawStatus.INACTIVE]. */
    val hrv: HrvResult,
    val validity: MorningValidity,
    val windowStartMs: Long,
    val windowEndMs: Long,
) {
    val isValid: Boolean get() = validity == MorningValidity.VALID

    /**
     * Resting heart rate: 60 000 / mean corrected RR interval in the window, in beats per minute. This equals the
     * number of beats divided by the time they cover. Null without analysed beats.
     */
    val restingHrBpm: Double? get() = hrv.meanNnMs?.let { 60_000.0 / it }
    val rmssdMs: Double? get() = hrv.rmssdMs
    val lnRmssd: Double? get() = hrv.lnRmssd
    val correction: RrCorrection get() = hrv.correction
}

/**
 * Analyses the window [windowStartMs, windowEndMs) of a morning measurement. Notifications received before the
 * window (stabilisation) are kept in [RrCorrection.raw] as [RawStatus.INACTIVE] and do not take part. [completed]
 * is false if the measurement ended before the window was over.
 */
fun analyseMorning(
    notifications: List<RrNotification>,
    windowStartMs: Long,
    windowEndMs: Long,
    completed: Boolean,
    params: MorningParams = MorningParams(),
): MorningResult {
    val input = RrInput(notifications, active = listOf(Span(windowStartMs, windowEndMs)))
    val hrv = analyseHrv(correctRr(input, params.correction), params.hrv)
    val validity = when {
        !completed -> MorningValidity.INTERRUPTED
        hrv.validity == HrvValidity.NO_RR -> MorningValidity.NO_RR
        hrv.validity == HrvValidity.TOO_MANY_ARTIFACTS -> MorningValidity.TOO_MANY_ARTIFACTS
        hrv.validity == HrvValidity.TOO_SHORT -> MorningValidity.TOO_SHORT
        hrv.correction.longestSegmentMs < params.minLongestStretchMs -> MorningValidity.TOO_SHORT
        else -> MorningValidity.VALID
    }
    return MorningResult(params, hrv, validity, windowStartMs, windowEndMs)
}

/** What the measuring screen shows about signal quality while recording. */
data class LiveQuality(
    /** Intervals received since [fromMs]. */
    val received: Int,
    /** Of those, in stretches long enough to judge (at least [RrCorrectionParams.minSegmentBeats]). */
    val analysed: Int,
    val corrected: Int,
    /** Received without skin contact. */
    val noContact: Int,
) {
    val artifactPercent: Double? get() = if (analysed == 0) null else 100.0 * corrected / analysed
}

/** Signal quality of the notifications received since [fromMs], judged with the same correction as the result. */
fun liveQuality(notifications: List<RrNotification>, fromMs: Long, params: RrCorrectionParams = RrCorrectionParams()): LiveQuality {
    val c = correctRr(RrInput(notifications.filter { it.utcMs >= fromMs }), params)
    return LiveQuality(c.raw.size, c.analysedRawCount, c.correctedRawCount, c.count(RawStatus.NO_CONTACT))
}

/** Share of corrected intervals during stabilisation above which the app suggests checking the strap. */
const val STRAP_CHECK_PERCENT = 10.0

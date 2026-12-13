package malteish.athlete.recording

/**
 * Fields of a session that can be entered or corrected afterwards (spec 3.1, 3.3). Stored by name; do not rename.
 * Plan assignment follows with plans (stage 3).
 */
enum class CorrectionField {
    /** Metres, decimal with a point. Overrides the GPS distance; indoor sessions have only this one. */
    DISTANCE_M,

    /** Rating of perceived exertion, an integer 0–10. */
    RPE,

    /** Free text note on the session. */
    NOTE,

    /**
     * Metres. Not a user edit: the recorded distance, kept by the app. Written once, in the same transaction as the
     * first distance correction of a recorded session whose stored fixes cannot reproduce its cached distance (see
     * [CorrectionLayer.distanceToPreserve]), so that revoking the correction brings the recorded value back. A
     * [DISTANCE_M] correction in force takes precedence; this row is never revoked (the revoke statement skips it).
     */
    RECORDED_DISTANCE_M,
    ;

    /** Normalised stored form of [input], or null if the input is not a valid value for this field. */
    fun validate(input: String): String? = when (this) {
        DISTANCE_M, RECORDED_DISTANCE_M -> input.trim().replace(',', '.').toDoubleOrNull()
            ?.takeIf { it.isFinite() && it >= 0 && it <= MAX_DISTANCE_M }?.let { formatMetres(it) }
        RPE -> input.trim().toIntOrNull()?.takeIf { it in 0..10 }?.toString()
        NOTE -> input.trim().takeIf { it.length <= MAX_NOTE_LENGTH }
    }

    companion object {
        const val MAX_DISTANCE_M = 1_000_000.0
        const val MAX_NOTE_LENGTH = 10_000

        /** Metres with at most one decimal, no exponent, no trailing ".0". */
        fun formatMetres(m: Double): String {
            val rounded = Math.round(m * 10) / 10.0
            return if (rounded % 1.0 == 0.0) rounded.toLong().toString() else rounded.toString()
        }
    }
}

data class Correction(
    val id: String,
    val field: CorrectionField,
    val value: String?,
    val createdUtcMs: Long,
    val revokedUtcMs: Long?,
    /**
     * Storage order: rises with every stored row and does not depend on the wall clock, so setting the clock back
     * cannot make an older correction win. In the database this is the row's SQLite rowid.
     */
    val seq: Long,
)

/** The correction layer of one session. */
class CorrectionLayer(rows: List<Correction>) {
    /** Oldest first, in storage order ([Correction.seq]), not by wall-clock time. */
    val history: List<Correction> = rows.sortedBy { it.seq }

    /** The correction in force for [field], or null when the recorded value applies. */
    fun active(field: CorrectionField): Correction? = history.lastOrNull { it.field == field && it.revokedUtcMs == null }

    /** Effective value: the correction in force, else [recorded]. A correction with null value removes the value. */
    fun value(field: CorrectionField, recorded: String? = null): String? {
        val c = active(field) ?: return recorded
        return c.value
    }

    /**
     * The distance in force: a correction, else [recordedM], else a kept recorded distance. The kept value is only a
     * fallback for a session whose stored fixes give no distance; where fixes do give one (for example in a restored
     * backup that holds both), the recomputed figure wins.
     */
    fun distanceM(recordedM: Double?): Double? {
        active(CorrectionField.DISTANCE_M)?.let { return it.value?.toDoubleOrNull() }
        if (recordedM != null && recordedM > 0) return recordedM
        val kept = history.lastOrNull { it.field == CorrectionField.RECORDED_DISTANCE_M } ?: return recordedM
        return kept.value?.toDoubleOrNull() ?: recordedM
    }

    /**
     * The value to keep as [CorrectionField.RECORDED_DISTANCE_M] before a distance correction is applied, or null.
     * Only for a recorded (not manual) outdoor session without any stored fix whose valid cached summary
     * ([cachedVersion] at least 1) holds a distance above zero, while no distance correction is in force and none was
     * kept before: then the cached figure is the only copy of the recorded distance and the correction would
     * overwrite it.
     */
    fun distanceToPreserve(manual: Boolean, outdoor: Boolean, fixCount: Long, cachedVersion: Int?, cachedDistanceM: Double?): String? {
        if (manual || !outdoor || fixCount > 0 || cachedVersion == null || cachedVersion < 1) return null
        if (cachedDistanceM == null || !(cachedDistanceM > 0)) return null
        if (active(CorrectionField.DISTANCE_M) != null || history.any { it.field == CorrectionField.RECORDED_DISTANCE_M }) return null
        // Unrounded, so that revoking the correction restores exactly the figure that was cached.
        return cachedDistanceM.toString()
    }

    fun rpe(): Int? = value(CorrectionField.RPE)?.toIntOrNull()
    fun note(): String? = value(CorrectionField.NOTE)?.takeIf { it.isNotEmpty() }

    /** Whether the value of [field] differs from what was recorded because of a correction. */
    fun isCorrected(field: CorrectionField): Boolean = active(field) != null
}

package malteish.athlete.strength

import java.math.BigDecimal
import java.math.RoundingMode
import malteish.athlete.plan.LEVEL_UNIT
import malteish.athlete.plan.MeasurementProfile
import malteish.athlete.plan.PROFILE_RULES

/**
 * What one set measured. Loads are stored exactly as thousandths of their unit ([loadMilli]): grams for mass
 * profiles, thousandths of a level for `machine_level`. Decimal loads such as 1.25 kg are therefore exact
 * (spec 11, stage 2: "Dezimallast"). For `bodyweight_reps` the load is added weight, negative for assistance.
 */
data class SetValues(
    val loadMilli: Long? = null,
    val reps: Int? = null,
    val durationS: Int? = null,
    val distanceM: Int? = null,
) {
    /** Exchange field names that are set, as the plan format names them. */
    fun presentFields(): Set<String> = buildSet {
        if (loadMilli != null) add("load")
        if (reps != null) add("reps")
        if (durationS != null) add("durationSeconds")
        if (distanceM != null) add("distanceMeters")
    }
}

/** Combinable properties of a set (spec 3.2). A drop part belongs to the set before it. */
data class SetFlags(val warmup: Boolean = false, val drop: Boolean = false, val failure: Boolean = false) {
    fun encode(): String = listOfNotNull("warmup".takeIf { warmup }, "drop".takeIf { drop }, "failure".takeIf { failure }).joinToString(",")

    companion object {
        val NAMES = listOf("warmup", "drop", "failure")

        fun decode(text: String?): SetFlags? {
            val parts = text.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
            if (parts.any { it !in NAMES }) return null
            return SetFlags("warmup" in parts, "drop" in parts, "failure" in parts)
        }
    }
}

/** Limits of what a set may hold. */
object SetLimits {
    const val MAX_REPS = 1000
    const val MAX_DURATION_S = 86_400
    const val MAX_DISTANCE_M = 1_000_000
    const val MAX_LOAD_MILLI = 2_000_000_000L // 2000 kg or 2 million levels
    const val MAX_RIR = 10.0
}

/** Unit of the load of an exercise with [profile]: kg for mass, level for machine levels, null if it has none. */
fun loadUnit(profile: MeasurementProfile): String? = PROFILE_RULES.getValue(profile).loadUnits.let {
    when {
        it.isEmpty() -> null
        LEVEL_UNIT in it -> LEVEL_UNIT
        else -> "kg"
    }
}

/** Fields a set of this profile must have. */
fun requiredFields(profile: MeasurementProfile): List<String> = PROFILE_RULES.getValue(profile).required

/** Fields a set of this profile may have (required ones included). */
fun allowedFields(profile: MeasurementProfile): List<String> {
    val forbidden = PROFILE_RULES.getValue(profile).forbidden
    return listOf("load", "reps", "durationSeconds", "distanceMeters").filter { it !in forbidden && (it != "load" || loadUnit(profile) != null) }
}

/** Whether a load may be negative (assistance). */
fun allowsNegativeLoad(profile: MeasurementProfile): Boolean = profile == MeasurementProfile.BODYWEIGHT_REPS

/** Why [values] are not a valid set for [profile], or null. Used for input and for import. */
fun problem(values: SetValues, profile: MeasurementProfile): String? {
    val present = values.presentFields()
    requiredFields(profile).firstOrNull { it !in present }?.let { return "missing:$it" }
    present.firstOrNull { it !in allowedFields(profile) }?.let { return "not_allowed:$it" }
    values.loadMilli?.let { if (it < 0 && !allowsNegativeLoad(profile) || kotlin.math.abs(it) > SetLimits.MAX_LOAD_MILLI) return "range:load" }
    values.reps?.let { if (it !in 0..SetLimits.MAX_REPS) return "range:reps" }
    values.durationS?.let { if (it !in 0..SetLimits.MAX_DURATION_S) return "range:durationSeconds" }
    values.distanceM?.let { if (it !in 0..SetLimits.MAX_DISTANCE_M) return "range:distanceMeters" }
    return null
}

/** Decimal text of thousandths, e.g. 62500 → "62.5", 1250 → "1.25", -5000 → "-5". No exponent, no trailing zeros. */
fun formatMilli(milli: Long): String = BigDecimal.valueOf(milli, 3).stripTrailingZeros().toPlainString()

/**
 * Parses a decimal entered by hand or read from a file into thousandths. Accepts a decimal comma (spec 6). Returns
 * null for text that is not a number or has more than three decimals.
 */
fun parseMilli(text: String): Long? {
    val t = text.trim().replace(',', '.')
    if (t.isEmpty() || !Regex("-?[0-9]*\\.?[0-9]*").matches(t) || t == "-" || t == "." || t == "-.") return null
    return runCatching { BigDecimal(t).movePointRight(3).longValueExact() }.getOrNull()
}

/** Pounds as written in a file, converted to grams (1 lb = 453.59237 g), rounded to the gram. */
fun poundsToGrams(pounds: BigDecimal): Long = pounds.multiply(BigDecimal("453.59237")).setScale(0, RoundingMode.HALF_UP).longValueExact()

/** RIR is kept in half steps between 0 and 10; returns the normalised value or null. */
fun normaliseRir(value: Double): Double? =
    value.takeIf { it.isFinite() && it >= 0 && it <= SetLimits.MAX_RIR && (it * 2) % 1.0 == 0.0 }

fun formatRir(value: Double): String = if (value % 1.0 == 0.0) value.toLong().toString() else value.toString()

package malteish.athlete.strength

import malteish.athlete.plan.MeasurementProfile

/** Namespace of the exercises shipped with the app. Their texts are written for this project. */
const val BUILTIN_NAMESPACE = "athlete"

/** Namespace of exercises the user creates (spec 3.2: "eigene Übungen und Varianten"). */
const val LOCAL_NAMESPACE = "local"

/** Whether a load is the total moved or the load of one of two implements, e.g. one dumbbell (spec 3.2). */
enum class LoadConvention(val id: String) {
    TOTAL("total"),
    PER_SIDE("per_side"),
    ;

    companion object {
        fun byId(id: String): LoadConvention? = entries.firstOrNull { it.id == id }
    }
}

/** Coarse muscle groups for the weekly count of working sets (spec 3.2, Kennzahlen). */
enum class Muscle(val id: String) {
    CHEST("chest"),
    BACK("back"),
    SHOULDERS("shoulders"),
    BICEPS("biceps"),
    TRICEPS("triceps"),
    FOREARMS("forearms"),
    CORE("core"),
    LOWER_BACK("lower_back"),
    GLUTES("glutes"),
    QUADRICEPS("quadriceps"),
    HAMSTRINGS("hamstrings"),
    CALVES("calves"),
    ;

    companion object {
        fun byId(id: String): Muscle? = entries.firstOrNull { it.id == id }
    }
}

/** A text with where it comes from and under which licence it may be passed on (spec 4, Katalogtexte; spec 7). */
data class SourcedText(
    val text: String,
    val source: String,
    val author: String,
    val licence: String,
    val link: String? = null,
    /** Note on changes made to the original, if any. */
    val edited: String? = null,
)

/**
 * One exercise or variant. Comparisons ("last time", personal bests) are kept per [ref], so a variant or a different
 * piece of equipment is its own entry (spec 3.2).
 */
data class Exercise(
    /** `namespace:id`, as in the plan exchange. */
    val ref: String,
    /** Name per language tag (`en`, `de`). Exercises created by the user have one name under [ANY_LANGUAGE]. */
    val names: Map<String, String>,
    val profile: MeasurementProfile,
    val loadConvention: LoadConvention,
    val primaryMuscles: List<Muscle> = emptyList(),
    val secondaryMuscles: List<Muscle> = emptyList(),
    /** Free text, e.g. "barbell" or "cable station 2". */
    val equipment: String? = null,
    /** The exercise this one is a variant of. */
    val variantOf: String? = null,
    /** Instructions per language tag; for the user's own exercises under [ANY_LANGUAGE]. */
    val instructions: Map<String, SourcedText> = emptyMap(),
    val custom: Boolean = false,
    /** Hidden from pickers; past sets stay. */
    val archived: Boolean = false,
    /** Creation time of a custom exercise; 0 for built-in ones. */
    val createdUtcMs: Long = 0,
) {
    fun name(language: String): String = names[language] ?: names[ANY_LANGUAGE] ?: names["en"] ?: names.values.first()
    fun instruction(language: String): SourcedText? = instructions[language] ?: instructions[ANY_LANGUAGE] ?: instructions["en"]

    companion object {
        const val ANY_LANGUAGE = "und"
    }
}

/** Built-in and custom exercises together; a custom exercise never shadows a built-in reference. */
class Catalogue(custom: List<Exercise>) {
    val all: List<Exercise> = BuiltinCatalogue.exercises + custom.filter { it.ref !in BuiltinCatalogue.refs }
    private val byRef = all.associateBy { it.ref }

    operator fun get(ref: String): Exercise? = byRef[ref]
    val refs: List<String> get() = all.map { it.ref }

    /** Exercises for pickers: not archived, sorted by name in [language]. */
    fun active(language: String): List<Exercise> = all.filter { !it.archived }.sortedBy { it.name(language).lowercase() }

    /** Simple search over names in both languages and the reference. */
    fun search(query: String, language: String): List<Exercise> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return active(language)
        return active(language).filter { e -> e.ref.contains(q) || e.names.values.any { it.lowercase().contains(q) } }
    }

    /** The plan exchange's catalog excerpt for exercises (spec 3.5). */
    fun planCatalog(language: String = "en"): List<malteish.athlete.plan.CatalogExercise> =
        all.filter { !it.archived }.map { malteish.athlete.plan.CatalogExercise(it.ref, it.name(language), it.profile) }
}

/** Turns a name into the id part of a `local:` reference: lower case, words joined by '-', at most 48 characters. */
fun slug(name: String): String {
    val normalized = java.text.Normalizer.normalize(name.lowercase().replace("ß", "ss"), java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{M}"), "")
    val s = normalized.replace(Regex("[^a-z0-9]+"), "-").trim('-').take(48).trim('-')
    return s.ifEmpty { "exercise" }
}

/** A free `local:` reference for a new exercise called [name]. */
fun newLocalRef(name: String, taken: Set<String>): String {
    val base = "$LOCAL_NAMESPACE:${slug(name)}"
    if (base !in taken) return base
    return generateSequence(2) { it + 1 }.map { "$base-$it" }.first { it !in taken }
}

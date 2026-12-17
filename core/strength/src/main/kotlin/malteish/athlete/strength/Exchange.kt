package malteish.athlete.strength

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import malteish.athlete.plan.ErrorCode
import malteish.athlete.plan.KEY_PATTERN
import malteish.athlete.plan.MASS_UNITS
import malteish.athlete.plan.MeasurementProfile
import malteish.athlete.plan.PROFILE_RULES
import malteish.athlete.plan.PlanError
import malteish.athlete.plan.REF_PATTERN
import malteish.athlete.plan.TableCsv
import malteish.athlete.plan.suggest

/** Version of the strength data format this build reads and writes (docs/formats/strength-format.md). */
const val STRENGTH_SCHEMA_VERSION = 1
const val STRENGTH_FORMAT = "athlete-strength"

/** Error code of the strength format in addition to the plan exchange codes: the id exists with other content. */
const val CONFLICT = "conflict"

/** Instruction texts of the user's own exercises carry this source. */
val OWN_TEXT_SOURCE = SourcedText(text = "", source = "own", author = "", licence = "")

fun ownInstruction(text: String) = OWN_TEXT_SOURCE.copy(text = text)

private val pretty = Json {
    prettyPrint = true
    explicitNulls = false
}

private fun instant(ms: Long): String = Instant.ofEpochMilli(ms).toString()

/** A load as `{"value": number, "unit": …}`; integers are written without a decimal point. */
private fun loadJson(milli: Long, unit: String): JsonObject = buildJsonObject {
    put("value", if (milli % 1000 == 0L) JsonPrimitive(milli / 1000) else JsonPrimitive(BigDecimal.valueOf(milli, 3).toDouble()))
    put("unit", unit)
}

// ---------------------------------------------------------------- export

/**
 * Writes [data] in the strength format. [catalogue] provides the catalog excerpt (every exercise with its profile,
 * units and the source and licence of each text, spec 4 "Katalogtexte"); the excerpt is ignored on import.
 */
fun exportStrength(data: StrengthData, catalogue: Catalogue, exportedUtcMs: Long): String {
    val d = data.canonical()
    val root = buildJsonObject {
        put("format", STRENGTH_FORMAT)
        put("schemaVersion", STRENGTH_SCHEMA_VERSION)
        put("exported", instant(exportedUtcMs))
        put("exercises", JsonArray(d.exercises.map(::exerciseJson)))
        put("templates", JsonArray(d.templates.map { templateJson(it, catalogue) }))
        put("workouts", JsonArray(d.workouts.map { workoutJson(it, catalogue) }))
        put("catalog", catalogJson(catalogue))
    }
    return pretty.encodeToString(JsonElement.serializer(), root) + "\n"
}

private fun exerciseJson(e: Exercise): JsonObject = buildJsonObject {
    put("ref", e.ref)
    put("name", e.name(Exercise.ANY_LANGUAGE))
    put("profile", profileId(e.profile))
    put("loadConvention", e.loadConvention.id)
    if (e.primaryMuscles.isNotEmpty()) put("primaryMuscles", JsonArray(e.primaryMuscles.map { JsonPrimitive(it.id) }))
    if (e.secondaryMuscles.isNotEmpty()) put("secondaryMuscles", JsonArray(e.secondaryMuscles.map { JsonPrimitive(it.id) }))
    e.equipment?.let { put("equipment", it) }
    e.variantOf?.let { put("variantOf", it) }
    e.instruction(Exercise.ANY_LANGUAGE)?.text?.takeIf { it.isNotEmpty() }?.let { put("instructions", it) }
    if (e.archived) put("archived", true)
    put("created", instant(e.createdUtcMs))
}

fun profileId(p: MeasurementProfile): String = p.name.lowercase()
fun profileById(id: String): MeasurementProfile? = MeasurementProfile.entries.firstOrNull { profileId(it) == id }

private fun profileOf(ref: String, catalogue: Catalogue): MeasurementProfile? = catalogue[ref]?.profile

private fun putValues(o: MutableMap<String, JsonElement>, v: SetValues, profile: MeasurementProfile?) {
    v.loadMilli?.let { o["load"] = loadJson(it, profile?.let(::loadUnit) ?: "kg") }
    v.reps?.let { o["reps"] = JsonPrimitive(it) }
    v.durationS?.let { o["durationSeconds"] = JsonPrimitive(it) }
    v.distanceM?.let { o["distanceMeters"] = JsonPrimitive(it) }
}

private fun templateJson(t: Template, catalogue: Catalogue): JsonObject = buildJsonObject {
    put("id", t.id)
    put("name", t.name)
    t.note?.let { put("note", it) }
    if (t.archived) put("archived", true)
    put("created", instant(t.createdUtcMs))
    put("exercises", JsonArray(t.items.map { item ->
        val o = linkedMapOf<String, JsonElement>("exercise" to JsonPrimitive(item.exerciseRef))
        item.supersetGroup?.let { o["superset"] = JsonPrimitive(it) }
        o["sets"] = JsonPrimitive(item.sets)
        putValues(o, item.values, profileOf(item.exerciseRef, catalogue))
        item.note?.let { o["note"] = JsonPrimitive(it) }
        JsonObject(o)
    }))
}

private fun correctionJson(c: StrengthCorrection): JsonObject = buildJsonObject {
    put("id", c.id)
    put("field", c.field.id)
    put("value", c.value?.let(::JsonPrimitive) ?: JsonNull)
    put("created", instant(c.createdUtcMs))
    c.revokedUtcMs?.let { put("revoked", instant(it)) }
}

private fun workoutJson(w: Workout, catalogue: Catalogue): JsonObject {
    val corrections = StrengthCorrections(w.corrections)
    return buildJsonObject {
        put("id", w.id)
        put("state", w.state.id)
        put("start", instant(w.startUtcMs))
        w.endUtcMs?.let { put("end", instant(it)) }
        put("timeZone", w.timeZone)
        put("localDate", w.localDate)
        w.templateId?.let { put("template", it) }
        w.note?.let { put("note", it) }
        w.bodyWeightG?.let { put("bodyWeight", loadJson(it, "kg")) }
        if (w.manual) put("manual", true)
        corrections.forTarget(w.id).takeIf { it.isNotEmpty() }?.let { put("corrections", JsonArray(it.map(::correctionJson))) }
        put("exercises", JsonArray(w.entries.map { e ->
            val profile = profileOf(e.exerciseRef, catalogue)
            val o = linkedMapOf<String, JsonElement>("id" to JsonPrimitive(e.id), "exercise" to JsonPrimitive(e.exerciseRef))
            e.sourceEntryId?.let { o["sourceEntry"] = JsonPrimitive(it) }
            e.supersetGroup?.let { o["superset"] = JsonPrimitive(it) }
            e.note?.let { o["note"] = JsonPrimitive(it) }
            o["sets"] = JsonArray(e.sets.map { s ->
                val so = linkedMapOf<String, JsonElement>("id" to JsonPrimitive(s.id), "confirmed" to JsonPrimitive(instant(s.confirmedUtcMs)))
                putValues(so, s.values, profile)
                s.rir?.let { so["rir"] = if (it % 1.0 == 0.0) JsonPrimitive(it.toLong()) else JsonPrimitive(it) }
                if (s.flags.warmup) so["warmup"] = JsonPrimitive(true)
                if (s.flags.drop) so["drop"] = JsonPrimitive(true)
                if (s.flags.failure) so["failure"] = JsonPrimitive(true)
                if (s.addedLater) so["addedLater"] = JsonPrimitive(true)
                corrections.forTarget(s.id).takeIf { it.isNotEmpty() }?.let { so["corrections"] = JsonArray(it.map(::correctionJson)) }
                JsonObject(so)
            })
            corrections.forTarget(e.id).takeIf { it.isNotEmpty() }?.let { o["corrections"] = JsonArray(it.map(::correctionJson)) }
            JsonObject(o)
        }))
    }
}

private fun textJson(t: SourcedText): JsonObject = buildJsonObject {
    put("text", t.text)
    put("source", t.source)
    if (t.author.isNotEmpty()) put("author", t.author)
    if (t.licence.isNotEmpty()) put("licence", t.licence)
    t.link?.let { put("link", it) }
    t.edited?.let { put("edited", it) }
}

private fun catalogJson(catalogue: Catalogue): JsonObject = buildJsonObject {
    put("exercises", JsonArray(catalogue.all.map { e ->
        buildJsonObject {
            put("ref", e.ref)
            put("name", e.name("en"))
            put("names", JsonObject(e.names.mapValues { JsonPrimitive(it.value) }))
            put("profile", profileId(e.profile))
            put("requires", JsonArray(requiredFields(e.profile).map(::JsonPrimitive)))
            put("loadUnits", JsonArray(PROFILE_RULES.getValue(e.profile).loadUnits.map(::JsonPrimitive)))
            put("loadConvention", e.loadConvention.id)
            put("primaryMuscles", JsonArray(e.primaryMuscles.map { JsonPrimitive(it.id) }))
            put("secondaryMuscles", JsonArray(e.secondaryMuscles.map { JsonPrimitive(it.id) }))
            e.variantOf?.let { put("variantOf", it) }
            if (e.archived) put("archived", true)
            if (e.instructions.isNotEmpty()) put("instructions", JsonObject(e.instructions.mapValues { textJson(it.value) }))
        }
    }))
}

// ---------------------------------------------------------------- CSV

private fun csv(raw: String?): String {
    if (raw == null) return ""
    // Notes and names are free text: one starting with = + - @ would run as a formula in a spreadsheet.
    val field = TableCsv.guardFormula(raw)
    return if (field.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + field.replace("\"", "\"\"") + "\"" else field
}

val CSV_COLUMNS = listOf(
    "workout_id", "local_date", "start_utc", "time_zone", "exercise", "exercise_name", "superset", "exercise_position",
    "set_position", "load", "load_unit", "reps", "duration_s", "distance_m", "rir", "warmup", "drop", "failure",
    "withdrawn", "corrected", "added_later", "confirmed_utc", "exercise_note",
)

/**
 * One row per set with the values in force after corrections, for reading in a spreadsheet (spec 3.2, 4). Not
 * read back; the JSON is the exchange format. UTF-8, comma separated, decimal point, empty field = no value.
 */
fun exportStrengthCsv(data: StrengthData, catalogue: Catalogue, language: String = "en"): String = buildString {
    append(CSV_COLUMNS.joinToString(",")).append("\r\n")
    for (w in data.canonical().workouts) {
        w.effectiveEntries().forEachIndexed { ei, e ->
            val exercise = catalogue[e.exerciseRef]
            for (s in e.sets) {
                val v = s.values
                val row = listOf(
                    w.id, w.localDate, instant(w.startUtcMs), w.timeZone, e.exerciseRef, exercise?.name(language),
                    e.entry.supersetGroup?.toString(), (ei + 1).toString(), (s.position + 1).toString(),
                    v.loadMilli?.let(::formatMilli), v.loadMilli?.let { exercise?.profile?.let(::loadUnit) ?: "kg" },
                    v.reps?.toString(), v.durationS?.toString(), v.distanceM?.toString(), s.rir?.let(::formatRir),
                    flag(s.flags.warmup), flag(s.flags.drop), flag(s.flags.failure), flag(s.withdrawn),
                    s.corrected.map { it.id }.sorted().joinToString(" ").ifEmpty { null }, flag(s.set.addedLater),
                    instant(s.set.confirmedUtcMs), e.entry.note,
                )
                append(row.joinToString(",") { csv(it) }).append("\r\n")
            }
        }
    }
}

private fun flag(b: Boolean) = if (b) "1" else "0"

// ---------------------------------------------------------------- import

sealed interface StrengthImport {
    /** Nothing was changed; the errors use the plan exchange's error form. */
    data class Invalid(val errors: List<PlanError>) : StrengthImport

    /** [toAdd] is what is new; [unchanged] counts objects that already exist with the same content. */
    data class Ready(val toAdd: StrengthData, val unchanged: Int) : StrengthImport {
        val isEmpty: Boolean get() = toAdd.exercises.isEmpty() && toAdd.templates.isEmpty() && toAdd.workouts.isEmpty()
    }
}

fun errorReport(errors: List<PlanError>): String = pretty.encodeToString(
    JsonElement.serializer(),
    JsonObject(mapOf("errors" to JsonArray(errors.map { pretty.encodeToJsonElement(PlanError.serializer(), it) }))),
) + "\n"

private val TOP_FIELDS = listOf("format", "schemaVersion", "exported", "exercises", "templates", "workouts", "catalog")
private val EXERCISE_FIELDS = listOf("ref", "name", "profile", "loadConvention", "primaryMuscles", "secondaryMuscles", "equipment", "variantOf", "instructions", "archived", "created")
private val TEMPLATE_FIELDS = listOf("id", "name", "note", "archived", "created", "exercises")
private val ITEM_FIELDS = listOf("exercise", "superset", "sets", "load", "reps", "durationSeconds", "distanceMeters", "note")
private val WORKOUT_FIELDS = listOf("id", "state", "start", "end", "timeZone", "localDate", "template", "note", "bodyWeight", "manual", "corrections", "exercises")
private val ENTRY_FIELDS = listOf("id", "exercise", "sourceEntry", "superset", "note", "sets", "corrections")
private val SET_FIELDS = listOf("id", "confirmed", "load", "reps", "durationSeconds", "distanceMeters", "rir", "warmup", "drop", "failure", "addedLater", "corrections")
private val CORRECTION_FIELDS = listOf("id", "field", "value", "created", "revoked")

/** Field names, codes and values the format uses; the format guide must mention each (FormatDocsTest). */
val STRENGTH_WORDS: List<String> = (TOP_FIELDS + EXERCISE_FIELDS + TEMPLATE_FIELDS + ITEM_FIELDS + WORKOUT_FIELDS + ENTRY_FIELDS + SET_FIELDS +
    CORRECTION_FIELDS + StrengthField.entries.map { it.id } + WorkoutState.entries.map { it.id } + LoadConvention.entries.map { it.id } +
    Muscle.entries.map { it.id } + CONFLICT).distinct()

private const val TEXT_MAX = 10_000
private const val NAME_MAX = 200

/** Reads JSON values at a path and collects errors in the plan exchange's form. */
private class Reader(val errors: MutableList<PlanError>) {
    fun obj(path: String, element: JsonElement?, fields: List<String>, required: List<String>): JsonObject? {
        if (element !is JsonObject) {
            errors += PlanError(path, ErrorCode.WRONG_TYPE, "Expected an object.", element, expected = "object")
            return null
        }
        for (name in element.keys) if (name !in fields) {
            errors += PlanError("$path/$name", ErrorCode.UNKNOWN_FIELD, "There is no field '$name' here.", expected = "one of the allowed fields", allowed = fields)
        }
        for (name in required) if (element[name] == null || element[name] is JsonNull) {
            errors += PlanError(path, ErrorCode.MISSING_FIELD, "The field '$name' is required.", expected = name)
        }
        return element
    }

    fun array(path: String, element: JsonElement?): JsonArray? = when (element) {
        null, is JsonNull -> JsonArray(emptyList())
        is JsonArray -> element
        else -> null.also { errors += PlanError(path, ErrorCode.WRONG_TYPE, "Expected a list.", element, expected = "array") }
    }

    fun string(path: String, element: JsonElement?, max: Int = NAME_MAX, allowBlank: Boolean = false): String? {
        if (element == null || element is JsonNull) return null
        val p = element as? JsonPrimitive
        if (p == null || !p.isString) {
            errors += PlanError(path, ErrorCode.WRONG_TYPE, "Expected a string.", element, expected = "string")
            return null
        }
        if ((p.content.isBlank() && !allowBlank) || p.content.length > max) {
            errors += PlanError(path, ErrorCode.INVALID_VALUE, "Expected a non-empty string of at most $max characters.", element, expected = "string of 1 to $max characters")
            return null
        }
        return p.content
    }

    fun key(path: String, element: JsonElement?): String? = string(path, element)?.also {
        if (!KEY_PATTERN.matches(it)) {
            errors += PlanError(path, ErrorCode.INVALID_VALUE, "'$it' is not a valid id.", element, expected = "string of 1-64 characters: lower-case letters, digits, '.', '_' or '-', starting with a letter or digit")
            return null
        }
    }

    fun int(path: String, element: JsonElement?, min: Int, max: Int): Int? {
        if (element == null || element is JsonNull) return null
        val p = element as? JsonPrimitive
        val n = p?.takeIf { !it.isString }?.intOrNull
        if (n == null) {
            errors += PlanError(path, ErrorCode.WRONG_TYPE, "Expected an integer.", element, expected = "integer")
            return null
        }
        if (n < min || n > max) {
            errors += PlanError(path, ErrorCode.INVALID_VALUE, "Expected an integer between $min and $max.", element, expected = "integer between $min and $max")
            return null
        }
        return n
    }

    fun bool(path: String, element: JsonElement?): Boolean {
        if (element == null || element is JsonNull) return false
        val b = (element as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
        if (b == null) errors += PlanError(path, ErrorCode.WRONG_TYPE, "Expected true or false.", element, expected = "boolean")
        return b ?: false
    }

    fun instant(path: String, element: JsonElement?): Long? {
        val text = string(path, element) ?: return null
        return runCatching { Instant.parse(text).toEpochMilli() }.getOrElse {
            errors += PlanError(path, ErrorCode.INVALID_VALUE, "'$text' is not a UTC time.", element, expected = "UTC time written as 2026-12-01T17:30:00Z")
            null
        }
    }

    fun enumValue(path: String, element: JsonElement?, values: List<String>): String? = string(path, element)?.also {
        if (it !in values) {
            errors += PlanError(path, ErrorCode.INVALID_VALUE, "'$it' is not one of the allowed values.", element, expected = "one of the allowed values", allowed = values)
            return null
        }
    }

    fun ref(path: String, element: JsonElement?, known: List<String>): String? {
        val text = string(path, element) ?: return null
        if (!REF_PATTERN.matches(text) || text !in known) {
            errors += PlanError(
                path, ErrorCode.UNKNOWN_REFERENCE, "'$text' is not in the catalog of exercise entries. Use one of the allowed references.",
                element, expected = "catalog reference written as namespace:id", allowed = suggest(text, known),
            )
            return null
        }
        return text
    }

    /** A load object; mass units are converted to grams, levels to thousandths. */
    fun load(path: String, element: JsonElement?, units: List<String>): Long? {
        if (element == null || element is JsonNull) return null
        val o = element as? JsonObject
        val value = (o?.get("value") as? JsonPrimitive)?.takeIf { !it.isString }
        val unit = (o?.get("unit") as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (o == null || value == null || unit == null || o.keys != setOf("value", "unit")) {
            errors += PlanError(path, ErrorCode.WRONG_TYPE, "Expected an object with exactly a numeric 'value' and a string 'unit'.", element, expected = "object with exactly a numeric 'value' and a string 'unit'")
            return null
        }
        if (unit !in units) {
            errors += PlanError("$path/unit", ErrorCode.WRONG_UNIT, "'$unit' is not a unit this load can have.", JsonPrimitive(unit), expected = "unit of the load", allowed = units)
            return null
        }
        // Bounded before converting: an exponent such as 1e999999999 would otherwise expand to a billion digits.
        val number = runCatching { BigDecimal(value.content) }.getOrNull()?.takeIf { it.scale() <= 20 && it.precision() - it.scale() <= 16 }
        val milli = number?.let {
            runCatching { if (unit == "lb") poundsToGrams(it) else it.movePointRight(3).longValueExact() }.getOrNull()
        }
        if (milli == null || kotlin.math.abs(milli) > SetLimits.MAX_LOAD_MILLI) {
            errors += PlanError("$path/value", ErrorCode.INVALID_VALUE, "Expected a number with at most three decimals.", value, expected = "number with at most three decimals")
            return null
        }
        return milli
    }
}

/**
 * Reads a strength document and decides what it adds to [existing] (spec 3.2). All or nothing: any error rejects the
 * whole document. An object whose id already exists with the same content is left alone, so importing an export
 * again changes nothing; the same id with other content is a [CONFLICT] error, because merging is the user's
 * decision (spec 4). Exercise references follow the plan exchange: `namespace:id` from the catalog.
 */
fun importStrength(text: String, existing: StrengthData, nowUtcMs: Long): StrengthImport {
    val root = try {
        Json.parseToJsonElement(text)
    } catch (e: Exception) {
        val detail = e.message?.lineSequence()?.firstOrNull().orEmpty()
        return StrengthImport.Invalid(listOf(PlanError("", ErrorCode.INVALID_JSON, "The document is not valid JSON. $detail".trim(), expected = "one JSON object")))
    }
    val errors = mutableListOf<PlanError>()
    val r = Reader(errors)
    if (root !is JsonObject) return StrengthImport.Invalid(listOf(PlanError("", ErrorCode.WRONG_TYPE, "The document must be a JSON object.", expected = "object")))
    val version = (root["schemaVersion"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
    when {
        root["schemaVersion"] == null -> errors += PlanError("", ErrorCode.MISSING_FIELD, "The document needs 'schemaVersion'.", expected = "schemaVersion")
        version == null -> errors += PlanError("/schemaVersion", ErrorCode.WRONG_TYPE, "Expected integer.", root["schemaVersion"], expected = "integer")
        version != STRENGTH_SCHEMA_VERSION.toLong() -> errors += PlanError(
            "/schemaVersion", ErrorCode.UNSUPPORTED_SCHEMA_VERSION, "This version of the strength format is not supported.",
            root["schemaVersion"], expected = "schemaVersion $STRENGTH_SCHEMA_VERSION", allowed = listOf(STRENGTH_SCHEMA_VERSION.toString()),
        )
    }
    if (errors.isNotEmpty()) return StrengthImport.Invalid(errors)
    r.obj("", root, TOP_FIELDS, listOf("format", "schemaVersion"))
    r.enumValue("/format", root["format"], listOf(STRENGTH_FORMAT))

    // Exercises first: templates and workouts may refer to the ones in the same document.
    val exerciseArray = r.array("/exercises", root["exercises"]) ?: JsonArray(emptyList())
    val existingCustom = existing.exercises.associateBy { it.ref }
    val declaredRefs = exerciseArray.mapNotNull { ((it as? JsonObject)?.get("ref") as? JsonPrimitive)?.content }
    val knownRefs = (BuiltinCatalogue.refs + existingCustom.keys + declaredRefs.filter { it.startsWith("$LOCAL_NAMESPACE:") }).toList()
    val exercises = mutableListOf<Exercise>()
    val seenRefs = hashSetOf<String>()
    exerciseArray.forEachIndexed { i, el ->
        val p = "/exercises/$i"
        val o = r.obj(p, el, EXERCISE_FIELDS, listOf("ref", "name", "profile")) ?: return@forEachIndexed
        val ref = r.string("$p/ref", o["ref"])
        if (ref != null && (!REF_PATTERN.matches(ref) || !ref.startsWith("$LOCAL_NAMESPACE:"))) {
            errors += PlanError("$p/ref", ErrorCode.INVALID_VALUE, "Own exercises are written local:<id>.", o["ref"], expected = "reference local:<id> with a lower-case id")
        } else if (ref != null && !seenRefs.add(ref)) {
            errors += PlanError("$p/ref", ErrorCode.DUPLICATE_ID, "'$ref' is listed twice.", o["ref"], expected = "a reference not used before in this document")
        }
        val name = r.string("$p/name", o["name"])
        val profile = r.enumValue("$p/profile", o["profile"], MeasurementProfile.entries.map(::profileId))?.let(::profileById)
        val convention = o["loadConvention"]?.let { r.enumValue("$p/loadConvention", it, LoadConvention.entries.map { c -> c.id }) }
            ?.let(LoadConvention::byId) ?: LoadConvention.TOTAL
        fun muscles(field: String): List<Muscle> = r.array("$p/$field", o[field])?.mapIndexedNotNull { j, m ->
            r.enumValue("$p/$field/$j", m, Muscle.entries.map { it.id })?.let(Muscle::byId)
        }.orEmpty()
        val primary = muscles("primaryMuscles")
        val secondary = muscles("secondaryMuscles")
        val equipment = r.string("$p/equipment", o["equipment"])
        val variantOf = o["variantOf"]?.let { r.ref("$p/variantOf", it, knownRefs) }
        val instructions = r.string("$p/instructions", o["instructions"], TEXT_MAX)
        val archived = r.bool("$p/archived", o["archived"])
        val created = o["created"]?.let { r.instant("$p/created", it) } ?: nowUtcMs
        if (ref != null && name != null && profile != null) {
            exercises += Exercise(
                ref = ref, names = mapOf(Exercise.ANY_LANGUAGE to name), profile = profile, loadConvention = convention,
                primaryMuscles = primary, secondaryMuscles = secondary, equipment = equipment, variantOf = variantOf,
                instructions = instructions?.let { mapOf(Exercise.ANY_LANGUAGE to ownInstruction(it)) }.orEmpty(),
                custom = true, archived = archived, createdUtcMs = created,
            )
        }
    }
    val catalogue = Catalogue(existing.exercises.filter { it.ref !in seenRefs } + exercises)
    fun profile(ref: String?) = ref?.let { catalogue[it]?.profile }

    fun values(p: String, o: JsonObject, profile: MeasurementProfile?): SetValues {
        val units = profile?.let { PROFILE_RULES.getValue(it).loadUnits } ?: MASS_UNITS
        val v = SetValues(
            loadMilli = r.load("$p/load", o["load"], units),
            reps = r.int("$p/reps", o["reps"], 0, SetLimits.MAX_REPS),
            durationS = r.int("$p/durationSeconds", o["durationSeconds"], 0, SetLimits.MAX_DURATION_S),
            distanceM = r.int("$p/distanceMeters", o["distanceMeters"], 0, SetLimits.MAX_DISTANCE_M),
        )
        if (profile != null) {
            val notAllowed = v.presentFields().filter { it !in allowedFields(profile) }
            notAllowed.forEach {
                errors += PlanError("$p/$it", ErrorCode.INVALID_COMBINATION, "An exercise with profile '${profileId(profile)}' has no '$it'.", o[it], expected = "only the fields of the profile", allowed = allowedFields(profile))
            }
            if (v.loadMilli != null && v.loadMilli < 0 && !allowsNegativeLoad(profile)) {
                errors += PlanError("$p/load/value", ErrorCode.INVALID_VALUE, "Only bodyweight_reps exercises may have a negative load (assistance).", o["load"], expected = "number of at least 0")
            }
        }
        return v
    }

    // Templates
    val templates = mutableListOf<Template>()
    val seenTemplates = hashSetOf<String>()
    r.array("/templates", root["templates"])?.forEachIndexed { i, el ->
        val p = "/templates/$i"
        val o = r.obj(p, el, TEMPLATE_FIELDS, listOf("id", "name")) ?: return@forEachIndexed
        val id = r.key("$p/id", o["id"])
        if (id != null && !seenTemplates.add(id)) errors += PlanError("$p/id", ErrorCode.DUPLICATE_ID, "The template id '$id' is used twice.", o["id"], expected = "an id not used before in this document")
        val name = r.string("$p/name", o["name"])
        val note = r.string("$p/note", o["note"], TEXT_MAX)
        val archived = r.bool("$p/archived", o["archived"])
        val created = o["created"]?.let { r.instant("$p/created", it) } ?: nowUtcMs
        val items = r.array("$p/exercises", o["exercises"])?.mapIndexedNotNull { j, itemEl ->
            val ip = "$p/exercises/$j"
            val io = r.obj(ip, itemEl, ITEM_FIELDS, listOf("exercise", "sets")) ?: return@mapIndexedNotNull null
            val ref = r.ref("$ip/exercise", io["exercise"], catalogue.refs)
            val sets = r.int("$ip/sets", io["sets"], 1, 50)
            val group = r.int("$ip/superset", io["superset"], 1, 1000)
            val v = values(ip, io, profile(ref))
            val itemNote = r.string("$ip/note", io["note"], TEXT_MAX)
            if (ref != null && sets != null) TemplateItem(ref, group, sets, v, itemNote) else null
        }.orEmpty()
        if (id != null && name != null) templates += Template(id, name, note, created, archived, items)
    }

    // Workouts
    val workouts = mutableListOf<Workout>()
    val seenWorkouts = hashSetOf<String>()
    val seenObjects = hashSetOf<String>() // entries and sets: corrections address both by id
    val seenCorrections = hashSetOf<String>()
    fun unique(seen: MutableSet<String>, id: String?, path: String, element: JsonElement?) {
        if (id != null && !seen.add(id)) errors += PlanError(path, ErrorCode.DUPLICATE_ID, "The id '$id' is used twice.", element, expected = "an id not used before in this document")
    }
    fun corrections(p: String, element: JsonElement?, targetId: String?, onEntry: Boolean, profile: MeasurementProfile?, onWorkout: Boolean = false): List<StrengthCorrection> =
        r.array(p, element)?.mapIndexedNotNull { k, cEl ->
            val cp = "$p/$k"
            val co = r.obj(cp, cEl, CORRECTION_FIELDS, listOf("id", "field", "created")) ?: return@mapIndexedNotNull null
            if (co["value"] == null) errors += PlanError(cp, ErrorCode.MISSING_FIELD, "The field 'value' is required; write null to remove a value.", expected = "value")
            val id = r.key("$cp/id", co["id"])
            unique(seenCorrections, id, "$cp/id", co["id"])
            val allowed = StrengthField.entries.filter { it.onEntry == onEntry && it.onWorkout == onWorkout }.map { it.id }
            val field = r.enumValue("$cp/field", co["field"], allowed)?.let(StrengthField::byId)
            val raw = co["value"].takeIf { it !is JsonNull }
            val value = raw?.let { r.string("$cp/value", it, TEXT_MAX, allowBlank = true) }
            if (field != null && value != null && !validCorrectionValue(field, value, profile, catalogue)) {
                errors += PlanError("$cp/value", ErrorCode.INVALID_VALUE, "'$value' is not a valid value for '${field.id}'.", raw, expected = correctionExpectation(field))
            }
            val created = r.instant("$cp/created", co["created"])
            val revoked = co["revoked"]?.let { r.instant("$cp/revoked", it) }
            if (id != null && field != null && created != null && targetId != null) StrengthCorrection(id, targetId, field, value, created, revoked) else null
        }.orEmpty()

    r.array("/workouts", root["workouts"])?.forEachIndexed { i, el ->
        val p = "/workouts/$i"
        val o = r.obj(p, el, WORKOUT_FIELDS, listOf("id", "start", "timeZone", "localDate")) ?: return@forEachIndexed
        val id = r.key("$p/id", o["id"])
        unique(seenWorkouts, id, "$p/id", o["id"])
        val state = o["state"]?.let { r.enumValue("$p/state", it, WorkoutState.entries.map { s -> s.id }) }?.let(WorkoutState::byId) ?: WorkoutState.FINISHED
        val start = r.instant("$p/start", o["start"])
        val end = o["end"]?.let { r.instant("$p/end", it) }
        if (start != null && end != null && end < start) errors += PlanError("$p/end", ErrorCode.INVALID_VALUE, "The workout ends before it starts.", o["end"], expected = "a time at or after 'start'")
        val zone = r.string("$p/timeZone", o["timeZone"])?.also {
            if (runCatching { ZoneId.of(it) }.isFailure || '/' !in it) errors += PlanError("$p/timeZone", ErrorCode.INVALID_VALUE, "Expected an IANA time zone.", o["timeZone"], expected = "IANA time zone such as Europe/Berlin")
        }
        val date = r.string("$p/localDate", o["localDate"])?.also {
            if (runCatching { LocalDate.parse(it) }.isFailure) errors += PlanError("$p/localDate", ErrorCode.INVALID_VALUE, "Expected a date.", o["localDate"], expected = "date written as YYYY-MM-DD")
        }
        val templateId = o["template"]?.let { r.key("$p/template", it) }
        val note = r.string("$p/note", o["note"], TEXT_MAX)
        val bodyWeight = r.load("$p/bodyWeight", o["bodyWeight"], MASS_UNITS)?.also {
            if (it <= 0) errors += PlanError("$p/bodyWeight/value", ErrorCode.INVALID_VALUE, "A body weight is above 0.", o["bodyWeight"], expected = "number above 0")
        }
        val manual = r.bool("$p/manual", o["manual"])
        val corrections = mutableListOf<StrengthCorrection>()
        corrections += corrections("$p/corrections", o["corrections"], id, onEntry = false, profile = null, onWorkout = true)
        val entries = r.array("$p/exercises", o["exercises"])?.mapIndexedNotNull { j, eEl ->
            val ep = "$p/exercises/$j"
            val eo = r.obj(ep, eEl, ENTRY_FIELDS, listOf("id", "exercise")) ?: return@mapIndexedNotNull null
            val entryId = r.key("$ep/id", eo["id"])
            unique(seenObjects, entryId, "$ep/id", eo["id"])
            val ref = r.ref("$ep/exercise", eo["exercise"], catalogue.refs)
            val profile = profile(ref)
            val group = r.int("$ep/superset", eo["superset"], 1, 1000)
            val sourceEntryId = eo["sourceEntry"]?.let { r.key("$ep/sourceEntry", it) }
            val entryNote = r.string("$ep/note", eo["note"], TEXT_MAX)
            val sets = r.array("$ep/sets", eo["sets"])?.mapIndexedNotNull { k, sEl ->
                val sp = "$ep/sets/$k"
                val so = r.obj(sp, sEl, SET_FIELDS, listOf("id", "confirmed")) ?: return@mapIndexedNotNull null
                val setId = r.key("$sp/id", so["id"])
                unique(seenObjects, setId, "$sp/id", so["id"])
                val confirmed = r.instant("$sp/confirmed", so["confirmed"])
                val v = values(sp, so, profile)
                if (profile != null) {
                    requiredFields(profile).filter { it !in v.presentFields() && so[it] == null }.forEach {
                        errors += PlanError(sp, ErrorCode.MISSING_FIELD, "A set of a '${profileId(profile)}' exercise needs '$it'.", expected = it)
                    }
                }
                val rir = so["rir"]?.takeIf { it !is JsonNull }?.let { raw ->
                    val d = (raw as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toDoubleOrNull()?.let(::normaliseRir)
                    if (d == null) errors += PlanError("$sp/rir", ErrorCode.INVALID_VALUE, "RIR is a number from 0 to 10 in half steps.", raw, expected = "number from 0 to 10 in steps of 0.5")
                    d
                }
                val flags = SetFlags(r.bool("$sp/warmup", so["warmup"]), r.bool("$sp/drop", so["drop"]), r.bool("$sp/failure", so["failure"]))
                val addedLater = r.bool("$sp/addedLater", so["addedLater"])
                corrections += corrections("$sp/corrections", so["corrections"], setId, onEntry = false, profile = profile)
                if (setId != null && confirmed != null) LoggedSet(setId, v, rir, flags, confirmed, addedLater) else null
            }.orEmpty()
            corrections += corrections("$ep/corrections", eo["corrections"], entryId, onEntry = true, profile = profile)
            if (entryId != null && ref != null) WorkoutEntry(entryId, ref, group, entryNote, sets, sourceEntryId) else null
        }.orEmpty()
        if (id != null && start != null && zone != null && date != null) {
            workouts += Workout(id, state, start, end, zone, date, templateId, note, bodyWeight, manual, entries, corrections)
        }
    }
    if (errors.isNotEmpty()) return StrengthImport.Invalid(errors)

    // Against what exists: identical objects are skipped, different ones with the same id are conflicts.
    val existingTemplates = existing.templates.associateBy { it.id }
    val existingWorkouts = existing.workouts.associateBy { it.id }
    val existingObjects = existing.workouts.flatMap { w -> w.entries.flatMap { e -> listOf(e.id to w.id) + e.sets.map { it.id to w.id } } }.toMap()
    val existingCorrections = existing.workouts.flatMap { w -> w.corrections.map { it.id to w.id } }.toMap()
    var unchanged = 0
    val newExercises = exercises.filterIndexed { i, e ->
        val old = existingCustom[e.ref]
        when {
            old == null -> true
            old == e -> false.also { unchanged++ }
            else -> false.also { errors += conflict("/exercises/$i", "exercise '${e.ref}'") }
        }
    }
    val newTemplates = templates.filterIndexed { i, t ->
        val old = existingTemplates[t.id]
        when {
            old == null -> true
            old == t -> false.also { unchanged++ }
            else -> false.also { errors += conflict("/templates/$i", "template '${t.id}'") }
        }
    }
    var hasActive = existing.workouts.any { it.state == WorkoutState.ACTIVE }
    val newWorkouts = workouts.filterIndexed { i, w ->
        val old = existingWorkouts[w.id]
        when {
            old != null && old.canonical() == w.canonical() -> false.also { unchanged++ }
            old != null -> false.also { errors += conflict("/workouts/$i", "workout '${w.id}'") }
            else -> {
                val clash = w.entries.flatMap { e -> listOf(e.id) + e.sets.map { it.id } }.filter { it in existingObjects } +
                    w.corrections.map { it.id }.filter { it in existingCorrections }
                if (clash.isNotEmpty()) errors += conflict("/workouts/$i", "ids ${clash.take(3).joinToString()} of another workout")
                if (w.state == WorkoutState.ACTIVE) {
                    if (hasActive) errors += conflict("/workouts/$i/state", "an active workout (only one can be active)")
                    hasActive = true
                }
                true
            }
        }
    }
    if (errors.isNotEmpty()) return StrengthImport.Invalid(errors)
    return StrengthImport.Ready(StrengthData(newExercises, newTemplates, newWorkouts), unchanged)
}

private fun conflict(path: String, what: String) = PlanError(
    path, CONFLICT, "The app already has $what with other content. Nothing was imported; change the id to import it as a new object.",
    expected = "an id that is new, or the same content as in the app",
)

private fun validCorrectionValue(field: StrengthField, value: String, profile: MeasurementProfile?, catalogue: Catalogue): Boolean = when (field) {
    StrengthField.LOAD -> parseMilli(value)?.let { profile == null || it >= 0 || allowsNegativeLoad(profile) } == true && formatMilli(parseMilli(value)!!) == value
    StrengthField.REPS -> value.toIntOrNull()?.let { it in 0..SetLimits.MAX_REPS && it.toString() == value } == true
    StrengthField.DURATION -> value.toIntOrNull()?.let { it in 0..SetLimits.MAX_DURATION_S && it.toString() == value } == true
    StrengthField.DISTANCE -> value.toIntOrNull()?.let { it in 0..SetLimits.MAX_DISTANCE_M && it.toString() == value } == true
    StrengthField.RIR -> value.toDoubleOrNull()?.let(::normaliseRir)?.let { formatRir(it) == value } == true
    StrengthField.FLAGS -> SetFlags.decode(value)?.encode() == value
    StrengthField.WITHDRAWN -> value == "true" || value == "false"
    StrengthField.EXERCISE -> catalogue[value]?.let { profile == null || it.profile == profile } == true
    StrengthField.RPE -> value.toIntOrNull()?.let { it in 0..10 && it.toString() == value } == true
}

private fun correctionExpectation(field: StrengthField): String = when (field) {
    StrengthField.LOAD -> "decimal in the exercise's load unit with a point, e.g. \"62.5\""
    StrengthField.REPS, StrengthField.DURATION, StrengthField.DISTANCE -> "whole number as text, e.g. \"8\""
    StrengthField.RIR -> "number from 0 to 10 in half steps as text, e.g. \"2.5\""
    StrengthField.FLAGS -> "comma-separated list of warmup, drop, failure in this order, or \"\""
    StrengthField.WITHDRAWN -> "\"true\" or \"false\""
    StrengthField.EXERCISE -> "reference of an exercise with the same measurement profile"
    StrengthField.RPE -> "whole number from 0 to 10 as text, e.g. \"6\""
}

package malteish.athlete.plan

import java.time.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/*
 * The evaluation export (spec 3.5, "Auswertungs-Export"; format in docs/formats/evaluation-format.md): a compact
 * summary of a period for whoever updates the plan. The user picks the period and the parts and sees a preview
 * first. By default it contains plan-vs-actual, sets, session figures and notes; location is left out.
 */

data class EvaluationOptions(
    val from: LocalDate,
    val to: LocalDate,
    val planVsActual: Boolean = true,
    val sets: Boolean = true,
    val metrics: Boolean = true,
    val notes: Boolean = true,
    /** Off by default (spec 3.5). Only the start point of outdoor sessions, never the track. */
    val location: Boolean = false,
) {
    fun contains(date: LocalDate): Boolean = !date.isBefore(from) && !date.isAfter(to)
}

data class EvalSet(
    val reps: Int? = null,
    val durationSeconds: Int? = null,
    val distanceMeters: Int? = null,
    val load: Double? = null,
    val loadUnit: String? = null,
    val warmup: Boolean = false,
    val drop: Boolean = false,
    val failure: Boolean = false,
    /** A value of the set comes from a later correction. */
    val corrected: Boolean = false,
)

data class EvalExercise(val ref: String, val name: String, val note: String?, val sets: List<EvalSet>)

/** The planned session a workout is linked to, with the target it was pinned with. */
data class EvalPlanned(
    val planId: String,
    val sessionKey: String,
    val planRevision: String,
    val title: String,
    val plannedDate: String,
    val comparison: SessionComparison,
)

/** The weekly quota a workout counted for, and how (started, assigned or automatic). */
data class EvalQuotaCount(val planId: String, val quotaKey: String, val title: String, val countedBy: CountedBy)

data class EvalActivity(
    val id: String,
    /** `endurance` or `strength`. */
    val kind: String,
    val localDate: LocalDate,
    val timeZone: String,
    val startUtcMs: Long,
    val sport: String? = null,
    val outdoor: Boolean? = null,
    val manual: Boolean = false,
    val activeSeconds: Long? = null,
    val elapsedSeconds: Long? = null,
    val distanceMeters: Double? = null,
    val avgHeartRate: Double? = null,
    val maxHeartRate: Int? = null,
    val rpe: Int? = null,
    val note: String? = null,
    val program: String? = null,
    val movementSeconds: Map<String, Long> = emptyMap(),
    val exercises: List<EvalExercise> = emptyList(),
    val startLatitude: Double? = null,
    val startLongitude: Double? = null,
    val planned: EvalPlanned? = null,
    val quota: EvalQuotaCount? = null,
)

/** Planned sessions of a plan week as the weekly balance sees them. */
data class EvalWeek(
    val planId: String,
    val weekStart: LocalDate,
    val completed: Int,
    val planned: Int,
    /** Sessions still open: key, date, title. */
    val open: List<Triple<String, String, String>>,
    /** Open sessions on days marked as a pause; not part of [planned]. */
    val paused: List<Triple<String, String, String>> = emptyList(),
    /** Weekly quotas as they applied in the week, with what counted. */
    val quotas: List<QuotaBalance> = emptyList(),
    /** Last day of the week (Weeks.kt); it can be shorter than seven days next to a plan week. */
    val weekEnd: LocalDate = weekStart.plusDays(6),
)

data class EvalVolume(val weekStart: LocalDate, val runSeconds: Long, val walkSeconds: Long, val aerobicSeconds: Long, val activities: Int)

object Evaluation {
    const val FORMAT = "athlete-evaluation/1"

    private val pretty = Json { prettyPrint = true }

    fun write(
        options: EvaluationOptions,
        activities: List<EvalActivity>,
        weeks: List<EvalWeek>,
        volumes: List<EvalVolume>,
        createdUtcMs: Long,
    ): String {
        val included = buildList {
            if (options.planVsActual) add("planVsActual")
            if (options.sets) add("sets")
            if (options.metrics) add("metrics")
            if (options.notes) add("notes")
            if (options.location) add("location")
        }
        val root = linkedMapOf<String, JsonElement>(
            "format" to JsonPrimitive(FORMAT),
            "createdUtcMs" to JsonPrimitive(createdUtcMs),
            "period" to obj("from" to JsonPrimitive(options.from.toString()), "to" to JsonPrimitive(options.to.toString())),
            "included" to JsonArray(included.map(::JsonPrimitive)),
            "units" to obj(
                "time" to JsonPrimitive("s"), "distance" to JsonPrimitive("m"), "heartRate" to JsonPrimitive("1/min"),
                "load" to JsonPrimitive("as given in loadUnit"), "date" to JsonPrimitive("local date of the session, yyyy-MM-dd"),
            ),
            "weeklyVolumes" to JsonArray(volumes.filter { !it.weekStart.plusDays(6).isBefore(options.from) && !it.weekStart.isAfter(options.to) }.map { v ->
                obj(
                    "weekStart" to JsonPrimitive(v.weekStart.toString()), "runSeconds" to JsonPrimitive(v.runSeconds),
                    "walkSeconds" to JsonPrimitive(v.walkSeconds), "aerobicSeconds" to JsonPrimitive(v.aerobicSeconds),
                    "activities" to JsonPrimitive(v.activities),
                )
            }),
        )
        if (options.planVsActual) {
            root["planWeeks"] = JsonArray(weeks.filter { !it.weekEnd.isBefore(options.from) && !it.weekStart.isAfter(options.to) }.map { w ->
                obj(
                    "planId" to JsonPrimitive(w.planId), "weekStart" to JsonPrimitive(w.weekStart.toString()),
                    "weekEnd" to JsonPrimitive(w.weekEnd.toString()),
                    "completed" to JsonPrimitive(w.completed), "planned" to JsonPrimitive(w.planned),
                    "open" to JsonArray(w.open.map { (key, date, title) -> obj("sessionKey" to JsonPrimitive(key), "localDate" to JsonPrimitive(date), "title" to JsonPrimitive(title)) }),
                ).let { o ->
                    if (w.paused.isEmpty()) o
                    else JsonObject(o + ("paused" to JsonArray(w.paused.map { (key, date, title) -> obj("sessionKey" to JsonPrimitive(key), "localDate" to JsonPrimitive(date), "title" to JsonPrimitive(title)) })))
                }.let { o ->
                    if (w.quotas.isEmpty()) o
                    else JsonObject(o + ("quotas" to JsonArray(w.quotas.map { quota(it, options) })))
                }
            })
        }
        root["activities"] = JsonArray(activities.filter { options.contains(it.localDate) }.sortedBy { it.startUtcMs }.map { activity(it, options) })
        return pretty.encodeToString(JsonElement.serializer(), JsonObject(root)) + "\n"
    }

    private fun activity(a: EvalActivity, o: EvaluationOptions): JsonObject {
        val out = linkedMapOf<String, JsonElement>(
            "id" to JsonPrimitive(a.id),
            "kind" to JsonPrimitive(a.kind),
            "localDate" to JsonPrimitive(a.localDate.toString()),
            "timeZone" to JsonPrimitive(a.timeZone),
        )
        a.sport?.let { out["sport"] = JsonPrimitive(it) }
        a.outdoor?.let { out["outdoor"] = JsonPrimitive(it) }
        if (a.manual) out["enteredAfterwards"] = JsonPrimitive(true)
        if (o.metrics) {
            a.activeSeconds?.let { out["activeSeconds"] = JsonPrimitive(it) }
            a.elapsedSeconds?.let { out["elapsedSeconds"] = JsonPrimitive(it) }
            a.distanceMeters?.let { out["distanceMeters"] = JsonPrimitive(TableCsv.number(it, 1)!!.toBigDecimal()) }
            a.avgHeartRate?.let { out["avgHeartRate"] = JsonPrimitive(TableCsv.number(it, 1)!!.toBigDecimal()) }
            a.maxHeartRate?.let { out["maxHeartRate"] = JsonPrimitive(it) }
            a.rpe?.let { out["rpe"] = JsonPrimitive(it) }
            a.program?.let { out["program"] = JsonPrimitive(it) }
            if (a.movementSeconds.isNotEmpty()) out["movementSeconds"] = JsonObject(a.movementSeconds.mapValues { JsonPrimitive(it.value) })
        }
        if (o.notes && !a.note.isNullOrBlank()) out["note"] = JsonPrimitive(a.note)
        if (o.location && a.startLatitude != null && a.startLongitude != null) {
            out["start"] = obj("latitude" to JsonPrimitive(a.startLatitude), "longitude" to JsonPrimitive(a.startLongitude))
        }
        if (a.exercises.isNotEmpty() && (o.sets || o.notes)) {
            out["exercises"] = JsonArray(a.exercises.map { e ->
                val ex = linkedMapOf<String, JsonElement>("ref" to JsonPrimitive(e.ref), "name" to JsonPrimitive(e.name))
                if (o.notes && !e.note.isNullOrBlank()) ex["note"] = JsonPrimitive(e.note)
                if (o.sets) ex["sets"] = JsonArray(e.sets.map(::set))
                JsonObject(ex)
            })
        }
        val p = a.planned
        if (o.planVsActual && p != null) {
            out["planned"] = obj(
                "planId" to JsonPrimitive(p.planId), "sessionKey" to JsonPrimitive(p.sessionKey),
                "planRevision" to JsonPrimitive(p.planRevision), "title" to JsonPrimitive(p.title),
                "plannedDate" to JsonPrimitive(p.plannedDate),
                "comparison" to JsonArray(p.comparison.lines.map { l ->
                    obj(
                        "subject" to JsonPrimitive(l.subject), "quantity" to JsonPrimitive(l.quantity), "unit" to JsonPrimitive(l.unit),
                        "planned" to num(l.planned), "actual" to num(l.actual),
                    )
                }),
            )
        }
        val q = a.quota
        if (o.planVsActual && q != null) {
            out["quota"] = obj(
                "planId" to JsonPrimitive(q.planId), "quotaKey" to JsonPrimitive(q.quotaKey), "title" to JsonPrimitive(q.title),
                "countedBy" to JsonPrimitive(q.countedBy.id),
            )
        }
        return JsonObject(out)
    }

    /**
     * One quota of a week. The numbers are for the whole week; the workouts listed are only those inside the chosen
     * period, so the export never names a workout outside it.
     */
    private fun quota(q: QuotaBalance, o: EvaluationOptions): JsonObject {
        val out = linkedMapOf<String, JsonElement>(
            "quotaKey" to JsonPrimitive(q.quotaKey), "title" to JsonPrimitive(q.quota.title),
            "kind" to JsonPrimitive(q.quota.kind.name.lowercase()), "timesPerWeek" to JsonPrimitive(q.times),
            "counted" to JsonPrimitive(q.count),
        )
        if (q.paused) out["paused"] = JsonPrimitive(true)
        if (!q.owed) out["removed"] = JsonPrimitive(true)
        out["activities"] = JsonArray(
            q.counted.filter { o.contains(it.localDate) }.map {
                obj("id" to JsonPrimitive(it.activityId), "kind" to JsonPrimitive(it.activity.kind), "countedBy" to JsonPrimitive(it.countedBy.id))
            },
        )
        return JsonObject(out)
    }

    private fun set(s: EvalSet): JsonObject {
        val out = linkedMapOf<String, JsonElement>()
        s.reps?.let { out["reps"] = JsonPrimitive(it) }
        s.durationSeconds?.let { out["durationSeconds"] = JsonPrimitive(it) }
        s.distanceMeters?.let { out["distanceMeters"] = JsonPrimitive(it) }
        if (s.load != null) {
            out["load"] = num(s.load)
            out["loadUnit"] = JsonPrimitive(s.loadUnit)
        }
        val flags = listOfNotNull("warmup".takeIf { s.warmup }, "drop".takeIf { s.drop }, "failure".takeIf { s.failure })
        if (flags.isNotEmpty()) out["flags"] = JsonArray(flags.map(::JsonPrimitive))
        if (s.corrected) out["corrected"] = JsonPrimitive(true)
        return JsonObject(out)
    }

    private fun num(value: Double?): JsonElement = TableCsv.number(value, 3)?.let { JsonPrimitive(it.toBigDecimal()) } ?: JsonNull

    private fun obj(vararg pairs: Pair<String, JsonElement>) = JsonObject(linkedMapOf(*pairs))
}

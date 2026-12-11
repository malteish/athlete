package malteish.athlete.plan

import java.time.LocalDate
import malteish.athlete.data.EnduranceRow
import malteish.athlete.data.StoredCorrection
import malteish.athlete.data.toCorrection
import malteish.athlete.recording.ActiveTime
import malteish.athlete.recording.CorrectionLayer
import malteish.athlete.recording.IntervalProgram
import malteish.athlete.recording.Movement
import malteish.athlete.recording.SessionState
import malteish.athlete.recording.Sport
import malteish.athlete.recording.Volumes
import malteish.athlete.strength.Catalogue
import malteish.athlete.strength.StrengthData
import malteish.athlete.strength.Workout
import malteish.athlete.strength.WorkoutState
import malteish.athlete.strength.effectiveEntries
import malteish.athlete.strength.loadDurationMs
import malteish.athlete.strength.loadUnit
import malteish.athlete.strength.rating
import malteish.athlete.strength.rpe

const val KIND_ENDURANCE = "endurance"
const val KIND_STRENGTH = "strength"

/** One logged workout of either kind, with corrections applied, as plan-vs-actual, volumes and the calendar see it. */
data class Activity(
    val id: String,
    val kind: String,
    val localDate: LocalDate,
    val timeZone: String,
    val startUtcMs: Long,
    val finished: Boolean,
    val manual: Boolean,
    val sport: Sport? = null,
    val outdoor: Boolean? = null,
    val program: IntervalProgram? = null,
    val activeMs: Long? = null,
    val elapsedMs: Long? = null,
    val distanceM: Double? = null,
    val avgHr: Double? = null,
    val maxHr: Int? = null,
    val rpe: Int? = null,
    /** When the rating in force was entered (spec 3.9: "Der Zeitpunkt der Erhebung wird gespeichert"). */
    val rpeRatedUtcMs: Long? = null,
    val note: String? = null,
    val workout: Workout? = null,
    val lastRecordedSequence: Long? = null,
) {
    /**
     * Duration for the subjective load (spec 3.9): active time of an endurance session (explicit pauses out, rests
     * between steps in); start to end of a finished strength workout (rests between sets in). Null if unknown.
     */
    val loadDurationMs: Long? get() = if (kind == KIND_STRENGTH) workout?.loadDurationMs() else activeMs

    /** Run, walk and aerobic time; null for strength workouts. */
    val time: ActiveTime? get() = if (kind == KIND_ENDURANCE && sport != null) Volumes.activeTime(sport, program, activeMs ?: 0) else null

    fun actualEndurance(): ActualEndurance? {
        if (kind != KIND_ENDURANCE || sport == null) return null
        val active = activeMs ?: 0
        val seconds = linkedMapOf<String, Long>()
        val withinProgram = program?.movementTotals(active).orEmpty()
        for ((m, ms) in withinProgram) seconds[m.code] = (seconds[m.code] ?: 0) + ms / 1000
        val beyond = if (program == null) active else (active - program.totalMs).coerceAtLeast(0)
        if (beyond > 0) {
            val code = sportMovement(sport).code
            seconds[code] = (seconds[code] ?: 0) + beyond / 1000
        }
        return ActualEndurance(active / 1000, seconds, distanceM)
    }

    fun actualStrength(catalogue: Catalogue): ActualStrength? {
        val w = workout ?: return null
        return ActualStrength(
            w.effectiveEntries().flatMap { e ->
                val profile = catalogue[e.exerciseRef]?.profile
                val unit = profile?.let(::loadUnit)
                e.sets.filter { it.isWorkingSet }.map { s ->
                    ActualSet(e.exerciseRef, s.values.reps, s.values.durationS, s.values.distanceM, s.values.loadMilli?.let { it / 1000.0 }, unit)
                }
            },
        )
    }

    companion object {
        fun sportMovement(sport: Sport): Movement = when (sport) {
            Sport.RUNNING -> Movement.RUN
            Sport.WALKING -> Movement.WALK
            Sport.CYCLING -> Movement.BIKE
            Sport.OTHER -> Movement.OTHER
        }

        /** Endurance sessions (not the one still recording) and strength workouts, oldest first. */
        fun build(endurance: List<EnduranceRow>, corrections: List<StoredCorrection>, strength: StrengthData?): List<Activity> {
            val layers = corrections.groupBy { it.row.sessionId }.mapValues { (_, rows) -> CorrectionLayer(rows.mapNotNull { it.toCorrection() }) }
            val e = endurance.filter { it.state == SessionState.FINISHED.name || it.state == SessionState.INTERRUPTED.name }.mapNotNull { r ->
                val sport = runCatching { Sport.valueOf(r.sport) }.getOrNull() ?: return@mapNotNull null
                val layer = layers[r.id] ?: CorrectionLayer(emptyList())
                Activity(
                    id = r.id, kind = KIND_ENDURANCE, localDate = LocalDate.parse(r.localDate), timeZone = r.timeZone, startUtcMs = r.startUtcMs,
                    finished = r.state == SessionState.FINISHED.name, manual = r.manual, sport = sport, outdoor = r.outdoor,
                    program = r.program?.let { runCatching { IntervalProgram.decode(it) }.getOrNull() },
                    activeMs = r.activeMs ?: if (r.manual && r.endUtcMs != null) r.endUtcMs - r.startUtcMs else null,
                    elapsedMs = r.elapsedMs, distanceM = layer.distanceM(r.distanceM), avgHr = r.avgHr, maxHr = r.maxHr,
                    lastRecordedSequence = r.lastSeq,
                    rpe = layer.rpe(), rpeRatedUtcMs = layer.active(malteish.athlete.recording.CorrectionField.RPE)?.createdUtcMs, note = layer.note(),
                )
            }
            val s = strength?.workouts.orEmpty().map { w ->
                Activity(
                    id = w.id, kind = KIND_STRENGTH, localDate = LocalDate.parse(w.localDate), timeZone = w.timeZone, startUtcMs = w.startUtcMs,
                    finished = w.state == WorkoutState.FINISHED, manual = w.manual,
                    elapsedMs = w.endUtcMs?.let { it - w.startUtcMs }, note = w.note, workout = w,
                    rpe = w.rpe(), rpeRatedUtcMs = w.rating()?.createdUtcMs,
                )
            }
            return (e + s).sortedBy { it.startUtcMs }
        }
    }
}

/** Interval program of a planned session's steps, or null if it has none (spec 3.4: start from the plan). */
fun Session.toProgram(): IntervalProgram? {
    fun nodes(steps: List<Step>): List<malteish.athlete.recording.ProgramNode> = steps.mapNotNull { s ->
        when (s.type) {
            StepType.INTERVAL -> malteish.athlete.recording.ProgramNode.Step(
                Movement.ofCode(s.movement ?: "other") ?: Movement.OTHER, s.durationSeconds ?: return@mapNotNull null,
            )
            StepType.REPEAT -> nodes(s.steps).takeIf { it.isNotEmpty() }?.let { malteish.athlete.recording.ProgramNode.Repeat(s.count ?: 1, it) }
        }
    }
    val list = nodes(steps)
    return if (list.isEmpty()) null else runCatching { IntervalProgram(list) }.getOrNull()
}

/** The recording sport for a planned session's sport. */
fun Session.recordingSport(): Sport = when (sport) {
    "run" -> Sport.RUNNING
    "walk", "hike" -> Sport.WALKING
    "bike" -> Sport.CYCLING
    else -> steps.firstOrNull()?.let { if (it.movement == "run") Sport.RUNNING else null } ?: Sport.OTHER
}

/** A strength template for a planned session's set specifications; values start from the plan (spec 3.4). */
fun Session.toTemplate(id: String, nowUtcMs: Long): malteish.athlete.strength.Template = malteish.athlete.strength.Template(
    id = id, name = title, createdUtcMs = nowUtcMs,
    items = sets.map { spec ->
        malteish.athlete.strength.TemplateItem(
            exerciseRef = spec.exercise, sets = spec.sets, note = spec.note,
            values = malteish.athlete.strength.SetValues(
                loadMilli = spec.load?.let { l -> if (l.unit == "lb") malteish.athlete.strength.poundsToGrams(java.math.BigDecimal.valueOf(l.value)) else Math.round(l.value * 1000) },
                reps = spec.reps, durationS = spec.durationSeconds, distanceM = spec.distanceMeters,
            ),
        )
    },
)

package malteish.athlete.plan

import androidx.room3.withWriteTransaction
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import malteish.athlete.data.AppDatabase
import malteish.athlete.data.PlanWeekEntity
import malteish.athlete.data.SessionCorrectionEntity
import malteish.athlete.data.SessionEntity
import malteish.athlete.data.SessionEventEntity
import malteish.athlete.data.StrengthRows
import malteish.athlete.data.StrengthWorkoutEntity
import malteish.athlete.recording.SessionState
import malteish.athlete.strength.WorkoutState

/**
 * The one path by which a stored (finished) plan week changes after it was stored (core:plan Quotas.kt, spec 3.4): every
 * action of the user on workouts or days runs through [change], and the stored weeks containing the dates it touched
 * are counted again ([StoredWeeks.update]) in the same database transaction, with the weeks' stored quotas only.
 *
 * Writers: finishing a recording or strength workout, entering one by hand, importing workouts, deleting a workout
 * (all below), pause markers (DayRepository), and in [PlanStore] assigning, detaching and "do not count". A workout's
 * date never changes once stored, so there is no re-dating.
 */
@Singleton
class StoredWeekUpdater @Inject constructor(private val database: AppDatabase) {
    /** The dates an action touches; a workout's date is read when [activity] is called (before deleting it). */
    class Touched internal constructor(private val database: AppDatabase) {
        internal val dates = HashSet<LocalDate>()

        fun day(date: LocalDate) {
            dates += date
        }

        fun days(list: Collection<LocalDate>) {
            dates += list
        }

        /** The date of workout [kind]/[id] as it is stored now. */
        suspend fun activity(kind: String, id: String) {
            database.planDao().activityDate(kind, id)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }?.let { dates += it }
        }
    }

    // ---------------------------------------------------------------- the writers (each in one transaction)

    /** A recording is finished (also after an interruption). */
    suspend fun finishSession(id: String, endUtcMs: Long) = change {
        database.sessionDao().setState(id, SessionState.FINISHED.name, endUtcMs)
        activity(ACTIVITY_ENDURANCE, id)
    }

    /** An endurance session entered by hand. */
    suspend fun insertManualSession(session: SessionEntity, events: List<SessionEventEntity>, corrections: List<SessionCorrectionEntity>) = change {
        database.sessionDao().insertManual(session, events, corrections)
        activity(ACTIVITY_ENDURANCE, session.id)
    }

    /** An endurance session is deleted with its plan links. */
    suspend fun deleteSession(id: String) = change {
        activity(ACTIVITY_ENDURANCE, id)
        database.sessionDao().deleteSession(id)
    }

    /** A strength workout entered by hand. */
    suspend fun insertManualWorkout(workout: StrengthWorkoutEntity) = change {
        database.strengthDao().insertWorkout(workout)
        activity(ACTIVITY_STRENGTH, workout.id)
    }

    /** A strength workout is finished. */
    suspend fun finishWorkout(id: String, endUtcMs: Long) = change {
        database.strengthDao().setWorkoutState(id, WorkoutState.FINISHED.id, endUtcMs)
        activity(ACTIVITY_STRENGTH, id)
    }

    /** A strength workout is deleted with its plan links. */
    suspend fun deleteWorkout(id: String) = change {
        activity(ACTIVITY_STRENGTH, id)
        database.strengthDao().deleteWorkout(id)
    }

    /** Workouts (and templates, exercises) from a strength import, counted like workouts recorded late. */
    suspend fun importStrength(rows: StrengthRows) = change {
        database.strengthDao().insertAll(rows)
        for (w in rows.workouts) activity(ACTIVITY_STRENGTH, w.id)
    }

    /** Runs [block] and counts again the stored weeks it touched, all in one write transaction. */
    suspend fun <T> change(block: suspend Touched.() -> T): T = database.withWriteTransaction {
        val touched = Touched(database)
        val result = touched.block()
        updateLocked(touched.dates)
        result
    }

    /** Counts again the stored weeks containing [dates]; the caller is inside a write transaction. */
    internal suspend fun updateLocked(dates: Set<LocalDate>) {
        if (dates.isEmpty()) return
        val dao = database.planDao()
        val rows = dao.weeks()
        // A row that cannot be read is never written over; it keeps its boundaries (PlanStore.repository).
        val stored = rows.mapNotNull { r -> runCatching { closedWeekFromJson(r.content) }.getOrNull() }
        if (StoredWeeks.touching(stored, dates).isEmpty()) return
        val facts = facts()
        val changed = withContext(Dispatchers.Default) { StoredWeeks.update(stored, dates, facts) }
        if (changed.isNotEmpty()) dao.upsertWeeks(changed.map { it.toRow() })
    }

    /** The facts stored weeks are counted from, read now (inside the caller's transaction). */
    internal suspend fun facts(): WeekFacts {
        val dao = database.planDao()
        val paused = database.dayDao().pausedDates().mapNotNull { runCatching { LocalDate.parse(it) }.getOrNull() }.toSet()
        return PlanStore.weekFacts(dao.links(), dao.activities(), paused)
    }
}

fun ClosedWeek.toRow(): PlanWeekEntity = PlanWeekEntity(planId, start, end, toJson(), closedUtcMs)

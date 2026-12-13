package malteish.athlete.plan

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import java.time.Instant
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import malteish.athlete.data.AppDatabase
import malteish.athlete.data.LINK_QUOTA
import malteish.athlete.data.PlanWeekEntity
import malteish.athlete.data.SessionEntity
import malteish.athlete.data.StrengthRows
import malteish.athlete.data.StrengthWorkoutEntity
import malteish.athlete.training.DayRepository
import org.junit.After
import org.junit.Test

/**
 * Stored plan weeks through the production store path (review 3, finding 16): a real Room database in memory, the
 * real [PlanStore], [StoredWeekUpdater] and [DayRepository], and the writers the app uses. Each test checks that the
 * writer stores or updates finished weeks at the right moment, and only then.
 */
class PlanStoreTest {
    private val db = Room.inMemoryDatabaseBuilder<AppDatabase>().setDriver(BundledSQLiteDriver()).setQueryCoroutineContext(Dispatchers.IO).build()
    private val weeks = StoredWeekUpdater(db)
    private val days = DayRepository(db.dayDao(), weeks)
    private var clock = ms("2027-01-27T12:00:00Z")
    private val store = PlanStore(db.planDao(), db.strengthDao(), days, db, weeks).also { it.now = { clock } }

    private val planId = "weekly"
    private val week = PlanWeek(d("2027-02-01"), d("2027-02-07"))

    /** Two runs and two strength workouts (any) per week; one dated run on Wednesday 3 February. */
    private val plan = """
        {"schemaVersion":1,"mode":"snapshot","planId":"weekly","baseRevision":null,"plan":{"name":"Weekly","timeZone":"Europe/Berlin",
         "sessions":[{"key":"run-1","title":"Tempo run","kind":"endurance","sport":"run","localDate":"2027-02-03"}],
         "quotas":[{"key":"easy-run","title":"Easy run","kind":"endurance","timesPerWeek":2,"sport":"run"},
                   {"key":"strength","title":"Strength","kind":"strength","timesPerWeek":2}]}}
    """.trimIndent()

    @After
    fun close() = db.close()

    private fun ms(text: String) = Instant.parse(text).toEpochMilli()
    private fun d(text: String) = LocalDate.parse(text)

    private fun importPlan(text: String = plan) = runBlocking {
        val preview = (store.preview(text) as? PreviewResult.Ready)?.preview ?: fail("not importable")
        assertTrue(store.apply(preview, emptyMap()) is ApplyResult.Applied)
    }

    private fun run(id: String, date: String, finished: Boolean = true, hour: Int = 17) = SessionEntity(
        id, "RUNNING", false, if (finished) "FINISHED" else "RECORDING", ms("${date}T%02d:00:00Z".format(hour)), ms("${date}T%02d:30:00Z".format(hour)),
        "Europe/Berlin", date, 0, null, null, null, manual = true,
    )

    private fun lift(id: String, date: String) =
        StrengthWorkoutEntity(id, "finished", ms("${date}T07:00:00Z"), ms("${date}T08:00:00Z"), "Europe/Berlin", date, null, null, null, true)

    private fun stored(): List<ClosedWeek> = runBlocking { db.planDao().weeks().map { closedWeekFromJson(it.content) } }
    private fun storedWeek(): ClosedWeek = stored().single { it.week == week }
    private fun storedJson(): String = runBlocking { db.planDao().weeks().single { it.startDate == "2027-02-01" }.content }
    private fun data(): PlanData = runBlocking { store.data.first() }
    private fun counted(w: ClosedWeek = storedWeek()): List<Pair<String, String>> {
        val keys = w.quotas.associate { it.internalId to it.quota.key }
        return w.counts.map { it.id to (keys[it.quotaInternalId] ?: "?") }
    }
    private fun links() = runBlocking { db.planDao().links() }

    /** The week of 1 to 7 February with a run and a strength workout, stored at the first evaluation after it. */
    private fun storedWithWorkouts() = runBlocking {
        importPlan()
        clock = ms("2027-02-05T12:00:00Z")
        weeks.insertManualSession(run("r1", "2027-02-02"), emptyList(), emptyList())
        weeks.insertManualWorkout(lift("w1", "2027-02-03"))
        clock = ms("2027-02-09T12:00:00Z")
        store.closeWeeks()
        assertEquals(listOf("r1" to "easy-run", "w1" to "strength"), counted())
    }

    @Test
    fun aPlanChangeClosesTheWeeksAndCreatesItsRevisionAtOneInstant() = runBlocking {
        // Finding 3: the edit samples the clock at 23:59:59.999 Berlin on Sunday; every later reading is past midnight.
        importPlan()
        val head = data().plan(planId)!!.head.state
        val before = ms("2027-02-07T22:59:59.999Z")
        var first = true
        store.now = { if (first) before.also { first = false } else ms("2027-02-07T23:00:00.001Z") }
        assertTrue(store.edit(planId, PlanEdits.putWeek(head, Week("w5", "2027-02-05", WeekType.LOAD))) is ApplyResult.Applied)
        assertEquals(before, data().plan(planId)!!.head.createdAtUtcMs, "the revision has the operation's instant")
        assertTrue(stored().none { it.start == "2027-02-01" }, "at that instant the week had not ended")
        // The edit happened in the running week: Monday to Thursday became a short week, 5 to 11 February a plan week.
        store.closeWeeks()
        assertEquals(listOf("2027-02-01" to "2027-02-04"), stored().filter { it.start >= "2027-02-01" }.map { it.start to it.end })
    }

    @Test
    fun aWorkoutImportUpdatesTheStoredWeekItIsDatedIn() = runBlocking {
        // Finding 2: a strength file with a finished workout dated in a stored week.
        storedWithWorkouts()
        weeks.importStrength(StrengthRows(workouts = listOf(lift("w2", "2027-02-04"))))
        assertEquals(listOf("r1" to "easy-run", "w1" to "strength", "w2" to "strength"), counted())
        assertTrue(links().none { it.targetType == LINK_QUOTA }, "counts of a stored week are in the week, not links")
        // A row written past the update never reaches the stored week, neither now nor at the next evaluation.
        val json = storedJson()
        db.strengthDao().insertWorkout(lift("w3", "2027-02-05"))
        clock = ms("2027-02-20T12:00:00Z")
        store.closeWeeks()
        assertEquals(json, storedJson())
        assertNull(data().quotaCount(KIND_STRENGTH, "w3"))
    }

    @Test
    fun deletingAWorkoutUpdatesItsStoredWeekAndRemovesItsLinks() = runBlocking {
        storedWithWorkouts()
        weeks.insertManualSession(run("r2", "2027-02-04"), emptyList(), emptyList())
        store.linkQuota("r2", KIND_ENDURANCE, store.pinQuota(planId, "easy-run", d("2027-02-04"), CountedBy.ASSIGNED)!!)
        assertEquals(listOf("r1" to "easy-run", "w1" to "strength", "r2" to "easy-run"), counted())
        weeks.deleteSession("r2")
        weeks.deleteWorkout("w1")
        assertEquals(listOf("r1" to "easy-run"), counted())
        assertTrue(links().none { it.activityId == "r2" })
    }

    @Test
    fun linkUnlinkAndDoNotCountUpdateTheStoredWeek() = runBlocking {
        storedWithWorkouts()
        // Assign the run to the strength quota of that week (as stored), then take it back.
        store.linkQuota("r1", KIND_ENDURANCE, store.pinQuota(planId, "strength", d("2027-02-02"), CountedBy.ASSIGNED)!!)
        assertEquals(listOf("r1" to "strength", "w1" to "strength"), counted())
        store.unlink(KIND_ENDURANCE, "r1")
        assertEquals(listOf("w1" to "strength"), counted(), "detached: it keeps a revoked row and never counts automatically")
        // "Do not count" on an automatic count of the stored week.
        store.detachAutomatic("w1", KIND_STRENGTH, d("2027-02-03"))
        assertEquals(emptyList(), counted())
        // A link to a dated session of the week is an action on the workout too.
        weeks.insertManualSession(run("r3", "2027-02-03"), emptyList(), emptyList())
        assertEquals(listOf("r3" to "easy-run"), counted())
        store.link("r3", KIND_ENDURANCE, store.pin(planId, "run-1")!!)
        assertEquals(emptyList(), counted())
    }

    @Test
    fun pauseMarkersOnItsDaysUpdateTheStoredWeek() = runBlocking {
        // Finding 4.
        storedWithWorkouts()
        days.setPause(week.start, week.end, PauseKind.SICK)
        assertEquals(week.days.map { it.toString() }, storedWeek().pausedDays)
        val row = data().quotas.balance(planId, week, emptySet()).first { it.quotaKey == "easy-run" }
        assertTrue(row.paused, "read from the stored week")
        days.setDay(d("2027-02-04"), null, null)
        assertEquals((week.days - d("2027-02-04")).map { it.toString() }, storedWeek().pausedDays)
        val json = storedJson()
        days.setPause(d("2027-02-10"), d("2027-02-11"), PauseKind.SICK)
        assertEquals(json, storedJson(), "a marker on another week leaves it alone")
    }

    @Test
    fun aPlanEditPinsTheRunningWeekAndLeavesTheStoredWeekUnchanged() = runBlocking {
        // Findings 6 and 16 (plan edit).
        storedWithWorkouts()
        weeks.insertManualSession(run("r9", "2027-02-09"), emptyList(), emptyList())
        val json = storedJson()
        val head = data().plan(planId)!!.head.state
        val quota = head.toQuota(EntityId(EntityKind.QUOTA, "easy-run"))
        assertTrue(store.edit(planId, PlanEdits.putQuota(head, quota.copy(timesPerWeek = 1, sport = null, title = "Any"))) is ApplyResult.Applied)
        assertEquals(json, storedJson())
        val pinned = links().filter { it.targetType == LINK_QUOTA }.map { it.activityId to quotaTargetFromJson(it.target).countedBy }
        assertEquals(listOf("r9" to CountedBy.AUTOMATIC.id), pinned, "the running week's automatic count is pinned with the change")
        assertTrue(store.edit(planId, PlanEdits.setPlanField("timeZone", kotlinx.serialization.json.JsonPrimitive("America/New_York"))) is ApplyResult.Applied)
        assertTrue(store.revert(planId) is ApplyResult.Applied)
        assertEquals(json, storedJson(), "zone change and undo leave the stored week alone")
    }

    @Test
    fun deletingAPlanRemovesItsWeeksAndItsCountsAndAReimportStartsEmpty() = runBlocking {
        // Finding 7.
        storedWithWorkouts()
        weeks.insertManualSession(run("r2", "2027-02-09"), emptyList(), emptyList())
        store.linkQuota("r2", KIND_ENDURANCE, store.pinQuota(planId, "easy-run", d("2027-02-09"), CountedBy.ASSIGNED)!!)
        store.deletePlan(planId)
        assertTrue(stored().isEmpty())
        assertTrue(links().filter { it.targetType == LINK_QUOTA }.all { it.revokedUtcMs != null })
        importPlan()
        val after = data()
        for ((kind, id) in listOf(KIND_ENDURANCE to "r1", KIND_STRENGTH to "w1", KIND_ENDURANCE to "r2")) {
            assertNull(after.quotaCount(kind, id), "$id counted for the deleted plan and counts for nothing now")
        }
        assertTrue(after.quotas.balance(planId, after.weekOf(planId, d("2027-02-09")), emptySet()).all { it.counted.isEmpty() })
        assertTrue(after.quotas.balance(planId, week, emptySet()).isEmpty(), "the week before the import asks for nothing")
    }

    @Test
    fun exportAndBackupStoreTheWeeksThatEndedFirst() = runBlocking {
        // Findings 15 and 16: export and the backup's snapshot both store ended weeks first.
        importPlan()
        clock = ms("2027-02-08T00:30:00Z")
        assertTrue(stored().isEmpty())
        assertNotNull(store.export(planId))
        // The plan exists from 27 January: the week of 25 to 31 January is stored too.
        assertEquals(listOf("2027-01-25", "2027-02-01"), stored().map { it.start }.sorted())
        clock = ms("2027-02-15T00:30:00Z")
        closePlanWeeksForBackup(store)
        assertEquals(listOf("2027-01-25", "2027-02-01", "2027-02-08"), stored().map { it.start }.sorted())
    }

    @Test
    fun aStoredWeekThatCannotBeReadIsKeptAndNeverWrittenOver() = runBlocking {
        // Finding 9: a malformed row is never dropped on load, so no later close collides with it.
        importPlan()
        db.planDao().upsertWeeks(listOf(PlanWeekEntity(planId, "2027-02-01", "2027-02-07", "{not json", 1)))
        weeks.insertManualSession(run("r1", "2027-02-02"), emptyList(), emptyList())
        clock = ms("2027-02-20T12:00:00Z")
        store.closeWeeks()
        val rows = db.planDao().weeks()
        assertEquals("{not json", rows.single { it.startDate == "2027-02-01" }.content)
        assertEquals(listOf("2027-02-01", "2027-02-08"), rows.map { it.startDate })
        assertEquals(listOf("2027-02-01"), data().unreadableWeeks.map { it.substringAfter('/') })
    }

    @Test
    fun onlyAFinishedWorkoutCompletesADatedSession() = runBlocking {
        // Finding 11: a recording started from the dated session is not done before it is finished.
        importPlan()
        clock = ms("2027-02-03T17:10:00Z")
        val target = store.pin(planId, "run-1")!!
        db.sessionDao().insertSessionWithLink(run("live", "2027-02-03", finished = false), store.linkRow("live", KIND_ENDURANCE, target))
        fun status() = data().tracker.weeklyBalance(planId, d("2027-02-03")).entries.single().status
        assertEquals(BalanceStatus.OPEN, status())
        weeks.finishSession("live", ms("2027-02-03T17:30:00Z"))
        assertEquals(BalanceStatus.COMPLETED, status())
    }

    @Test
    fun aFinishedRecordingDatedInAStoredWeekUpdatesIt() = runBlocking {
        // A recording started on Sunday evening and finished after midnight, when its week was already stored.
        importPlan()
        clock = ms("2027-02-07T22:30:00Z")
        db.sessionDao().insertSession(run("late", "2027-02-07", finished = false, hour = 22))
        clock = ms("2027-02-07T23:10:00Z")
        store.closeWeeks()
        assertEquals(emptyList(), counted())
        weeks.finishSession("late", clock)
        assertEquals(listOf("late" to "easy-run"), counted())
    }

    @Test
    fun aNewQuotaPreparedBeforeAnotherChangeGetsAFreshKey() = runBlocking {
        // Finding 12, through the store: the key is checked when the edit is committed.
        importPlan()
        val stale = data().plan(planId)!!.head.state
        val prepared = PlanEdits.putQuota(stale, Quota("bike", "Bike", QuotaKind.ENDURANCE, 1, sport = "bike"))
        assertTrue(store.edit(planId, PlanEdits.putQuota(stale, Quota("bike", "Bike", QuotaKind.ENDURANCE, 2))) is ApplyResult.Applied)
        assertTrue(store.edit(planId, (PlanEdits.removeQuota(data().plan(planId)!!.head.state, "bike") as EditResult.Ok).operations) is ApplyResult.Applied)
        val (result, renamed) = store.editWithKeys(planId, prepared)
        assertTrue(result is ApplyResult.Applied)
        assertEquals(mapOf("bike" to "bike-2"), renamed)
        val after = data()
        assertFalse(after.plan(planId)!!.quotas.any { it.key == "bike" })
        assertTrue(after.repository.internalId(planId, EntityId(EntityKind.QUOTA, "bike")) != after.repository.internalId(planId, EntityId(EntityKind.QUOTA, "bike-2")))
    }
}

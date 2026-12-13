package malteish.athlete.plan

import androidx.room3.Room
import androidx.room3.useWriterConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import java.io.File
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
import malteish.athlete.backup.DatabaseDump
import malteish.athlete.data.AppDatabase
import malteish.athlete.data.LINK_QUOTA
import malteish.athlete.data.LinkedStart
import malteish.athlete.data.PlanLinkEntity
import malteish.athlete.data.PlanWeekEntity
import malteish.athlete.data.SessionEntity
import malteish.athlete.data.StrengthRows
import malteish.athlete.data.StrengthTemplateEntity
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
    private val store = PlanStore(db.planDao(), db.strengthDao(), days, db, weeks).also {
        it.now = { clock }
        weeks.now = { clock }
    }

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
        // The dated session of the stored week is completed in the record (D3), and opened again by detaching.
        assertEquals(ActivityRef(KIND_ENDURANCE, "r3"), storedWeek().sessions.single { it.key == "run-1" }.done)
        fun status() = data().tracker.weeklyBalance(planId, week, emptySet(), data().quotas).entries.single().status
        assertEquals(BalanceStatus.COMPLETED, status())
        store.unlink(KIND_ENDURANCE, "r3")
        assertEquals(BalanceStatus.OPEN, status())
        // Its pause state comes from the record's paused days, set by the marker action.
        days.setDay(d("2027-02-03"), PauseKind.SICK, null)
        assertEquals(BalanceStatus.PAUSED, status())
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
    fun deletingAPlanDeletesItsWeeksAndLinksAndItsWorkoutsAreFreeAgain() = runBlocking {
        // D4: stored weeks, quota links and dated-session links of the plan are deleted, not revoked.
        storedWithWorkouts()
        weeks.insertManualSession(run("r2", "2027-02-09"), emptyList(), emptyList())
        store.linkQuota("r2", KIND_ENDURANCE, store.pinQuota(planId, "easy-run", d("2027-02-09"), CountedBy.ASSIGNED)!!)
        weeks.insertManualSession(run("r3", "2027-02-10"), emptyList(), emptyList())
        store.link("r3", KIND_ENDURANCE, store.pin(planId, "run-1")!!)
        store.deletePlan(planId)
        assertTrue(stored().isEmpty())
        assertTrue(links().none { it.planId == planId }, "no link to the deleted plan is left, in force or taken back")
        importPlan()
        val after = data()
        // The week of 1 to 7 February ended before the plan was imported again: it asks for nothing.
        assertNull(after.quotaCount(KIND_ENDURANCE, "r1"))
        assertNull(after.quotaCount(KIND_STRENGTH, "w1"))
        // r2 and r3 are free again and count automatically, like any workout never linked.
        assertEquals(QuotaCountOf(planId, "easy-run", after.plan(planId)!!.quotas.first { it.key == "easy-run" }, CountedBy.AUTOMATIC), after.quotaCount(KIND_ENDURANCE, "r2"))
        assertEquals("easy-run", after.quotaCount(KIND_ENDURANCE, "r3")?.quotaKey)
        assertNull(after.link(KIND_ENDURANCE, "r3"), "the old completion of run-1 is gone; run-1 is open in the new plan")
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

    // ------------------------------------------------------------------ review 4: one installation per variant

    /** A separate installation with its own database and clock, for comparing two orders of events. */
    private class Install(var clock: Long) {
        val db = Room.inMemoryDatabaseBuilder<AppDatabase>().setDriver(BundledSQLiteDriver()).setQueryCoroutineContext(Dispatchers.IO).build()
        val weeks = StoredWeekUpdater(db).also { it.now = { clock } }
        val days = DayRepository(db.dayDao(), weeks)
        val store = PlanStore(db.planDao(), db.strengthDao(), days, db, weeks).also { it.now = { clock } }

        fun import(text: String) = runBlocking {
            val preview = (store.preview(text) as? PreviewResult.Ready)?.preview ?: fail("not importable")
            assertTrue(store.apply(preview, emptyMap()) is ApplyResult.Applied)
        }

        fun data(): PlanData = runBlocking { store.data.first() }
        fun rows() = runBlocking { db.planDao().weeks() }

        /** Every stored week as plan, start and the workouts it counts or completed sessions with. */
        fun counts(): List<Triple<String, String, List<String>>> = rows().map { r ->
            val w = closedWeekFromJson(r.content)
            Triple(w.planId, w.start, w.counts.map { it.id } + w.sessions.mapNotNull { it.done?.id })
        }

        fun run(id: String, date: String, hour: Int = 17) = SessionEntity(
            id, "RUNNING", false, "FINISHED", Instant.parse("${date}T%02d:00:00Z".format(hour)).toEpochMilli(),
            Instant.parse("${date}T%02d:30:00Z".format(hour)).toEpochMilli(), "Europe/Berlin", date, 0, null, null, null, manual = true,
        )

        fun addRun(id: String, date: String, hour: Int = 17) = runBlocking { weeks.insertManualSession(run(id, date, hour), emptyList(), emptyList()) }
    }

    private fun runPlan(id: String, zone: String, validFrom: String? = null, weeks: String = "[]") = """
        {"schemaVersion":1,"mode":"snapshot","planId":"$id","baseRevision":null,"plan":{"name":"$id","timeZone":"$zone","weeks":$weeks,
         "quotas":[{"key":"run","title":"Run","kind":"endurance","timesPerWeek":1,"sport":"run"${validFrom?.let { ",\"validFrom\":\"$it\"" } ?: ""}}]}}
    """.trimIndent()

    @Test
    fun aRunFittingTwoPlansWaitsForTheUserWheneverTheAppIsOpenedAndANoteChangesNothing() = runBlocking {
        // Scenario 1 (D1): plans a (New York) and z (Berlin) with the same run quota, a run on Sunday 7 February.
        fun install(): Install = Install(ms("2027-01-27T12:00:00Z")).also {
            it.import(runPlan("a", "America/New_York"))
            it.import(runPlan("z", "Europe/Berlin"))
            it.clock = ms("2027-02-07T10:00:00Z")
            it.addRun("sun", "2027-02-07", hour = 9)
        }
        val early = install()
        early.clock = ms("2027-02-07T23:15:00Z")
        early.store.closeWeeks()
        assertEquals(listOf("z"), early.counts().filter { it.second == "2027-02-01" }.map { it.first }, "only Berlin's week has ended")
        early.clock = ms("2027-02-08T12:00:00Z")
        early.store.closeWeeks()
        val late = install()
        late.clock = ms("2027-02-08T12:00:00Z")
        late.store.closeWeeks()
        for ((label, i) in listOf("23:15 first" to early, "Monday noon only" to late)) {
            val pd = i.data()
            assertNull(pd.quotaCount(KIND_ENDURANCE, "sun"), label)
            assertEquals(listOf("a" to "run", "z" to "run"), pd.undecided(KIND_ENDURANCE, "sun").map { it.first.planId to it.second.quota.key }, label)
            assertEquals(setOf("a", "z"), pd.assignable(d("2027-02-07"), emptySet()).map { it.first.planId }.toSet(), label)
        }
        assertEquals(early.counts(), late.counts())
        // Saving a note on Tuesday (of a stored week and of the running week) changes no stored week, byte for byte.
        val before = early.rows()
        early.days.setDay(d("2027-02-02"), null, "felt tired")
        early.days.setDay(d("2027-02-09"), null, "felt fine")
        early.days.setDay(d("2027-02-04"), PauseKind.SICK, null)
        val paused = early.rows()
        early.days.setDay(d("2027-02-04"), PauseKind.SICK, "still sick")
        assertEquals(before.filter { it.startDate != "2027-02-01" }, paused.filter { it.startDate != "2027-02-01" }, "a marker changes only its own week")
        assertEquals(paused, early.rows(), "a note on a day that stays paused changes nothing")
        early.db.close()
        late.db.close()
    }

    @Test
    fun deletingARunBeforeOrAfterItsWeekWasStoredGivesTheSameWeeks() = runBlocking {
        // Scenario 2 (D1, D2): plan A in Monday weeks, plan B with a plan week from Wednesday 3 February and its run quota
        // valid from that day. Monday's run fits A only; Wednesday's fits A and B.
        fun install(): Install = Install(ms("2027-01-27T12:00:00Z")).also {
            it.import(runPlan("plan-a", "Europe/Berlin"))
            it.import(runPlan("plan-b", "Europe/Berlin", validFrom = "2027-02-03", weeks = """[{"key":"w1","startDate":"2027-02-03","type":"load"}]"""))
            it.clock = ms("2027-02-05T12:00:00Z")
            it.addRun("mon", "2027-02-01")
            it.addRun("wed", "2027-02-03")
            assertEquals("plan-a", it.data().quotaCount(KIND_ENDURANCE, "mon")?.planId)
            assertNull(it.data().quotaCount(KIND_ENDURANCE, "wed"))
        }
        val before = install()
        before.weeks.deleteSession("mon")
        before.clock = ms("2027-02-11T12:00:00Z")
        before.store.closeWeeks()
        val after = install()
        after.clock = ms("2027-02-08T12:00:00Z")
        after.store.closeWeeks()
        assertEquals(listOf("mon"), after.counts().single { it.first == "plan-a" && it.second == "2027-02-01" }.third)
        after.weeks.deleteSession("mon")
        after.clock = ms("2027-02-11T12:00:00Z")
        after.store.closeWeeks()
        assertEquals(before.counts(), after.counts())
        for (i in listOf(before, after)) {
            assertTrue(i.counts().all { it.third.isEmpty() })
            assertNull(i.data().quotaCount(KIND_ENDURANCE, "wed"))
            assertEquals(listOf("plan-a", "plan-b"), i.data().undecided(KIND_ENDURANCE, "wed").map { it.first.planId })
        }
        before.db.close()
        after.db.close()
    }

    @Test
    fun aDatedSessionAddedLaterForADayOfAStoredWeekLeavesItsTotals() = runBlocking {
        // Scenario 3 (D3): stored week 1 to 7 February; on 10 February a session is added for 3 February.
        storedWithWorkouts()
        val shown = data().let { it.tracker.weeklyBalance(planId, week, emptySet(), it.quotas) }
        val json = storedJson()
        clock = ms("2027-02-10T12:00:00Z")
        val head = data().plan(planId)!!.head.state
        val added = Session("extra", "Extra run", SessionKind.ENDURANCE, sport = "run", localDate = "2027-02-03")
        assertTrue(store.edit(planId, (PlanEdits.addSession(head, added) as EditResult.Ok).operations) is ApplyResult.Applied)
        assertEquals(json, storedJson())
        val now = data().let { it.tracker.weeklyBalance(planId, week, emptySet(), it.quotas) }
        assertEquals(shown, now)
        assertEquals(listOf("run-1"), now.entries.map { it.sessionKey }, "the new session stays a plan item outside the stored totals")
        assertTrue(data().plan(planId)!!.sessions.any { it.key == "extra" })
    }

    @Test
    fun deletingAndImportingAPlanAgainGivesTheSameWhetherOrNotAnEditPinnedACountFirst() = runBlocking {
        // Scenario 4 (D4), with and without plan B, which has a run quota too.
        val planB = runPlan("other", "Europe/Berlin")
        fun outcome(edit: Boolean, withB: Boolean): Pair<QuotaCountOf?, List<String>> {
            val i = Install(ms("2027-01-27T12:00:00Z"))
            i.import(plan)
            if (withB) i.import(planB)
            i.clock = ms("2027-02-03T12:00:00Z")
            i.addRun("r1", "2027-02-02")
            if (edit) assertTrue(runBlocking { i.store.edit(planId, PlanEdits.setPlanField("notes", kotlinx.serialization.json.JsonPrimitive("unrelated"))) } is ApplyResult.Applied)
            runBlocking { i.store.deletePlan(planId) }
            i.import(plan)
            val d = i.data()
            val result = d.quotaCount(KIND_ENDURANCE, "r1") to runBlocking { i.db.planDao().links() }.filter { it.activityId == "r1" && it.revokedUtcMs == null }.map { it.planId }
            i.db.close()
            return result
        }
        for (withB in listOf(false, true)) {
            val plain = outcome(edit = false, withB = withB)
            assertEquals(plain, outcome(edit = true, withB = withB), "withB=$withB")
            assertEquals(if (withB) "other" else planId, plain.first?.planId, "withB=$withB")
        }
    }

    @Test
    fun aTemplateRenamedAfterTheWeekEndedKeepsItsOldNameInThatWeek() = runBlocking {
        // Scenario 5 (D5): the week of 1 to 7 February is not stored yet when the template is renamed on Tuesday.
        db.strengthDao().saveTemplate(StrengthTemplateEntity("upper", "Upper A", null, clock), emptyList())
        importPlan(
            """
            {"schemaVersion":1,"mode":"snapshot","planId":"weekly","baseRevision":null,"plan":{"name":"Weekly","timeZone":"Europe/Berlin",
             "quotas":[{"key":"upper","title":"Upper","kind":"strength","timesPerWeek":1,"strengthTemplateId":"upper"}]}}
            """.trimIndent(),
        )
        clock = ms("2027-02-09T09:00:00Z")
        assertTrue(stored().none { it.start == "2027-02-01" })
        // The same path StrengthRepository.saveTemplate takes. (The row is written fresh here: @Upsert's update path reads
        // SQLite's error message, which the bundled test driver words differently.)
        store.afterClosingWeeks {
            db.strengthDao().deleteTemplate("upper")
            db.strengthDao().saveTemplate(StrengthTemplateEntity("upper", "Renamed", null, 1), emptyList())
        }
        assertEquals("Upper A", storedWeek().quotas.single().templateName)
        val pd = data()
        assertEquals("Upper A", pd.tracker.weeklyBalance(planId, week, emptySet(), pd.quotas).quotas.single().templateName)
        assertEquals("Renamed", pd.tracker.weeklyBalance(planId, d("2027-02-09"), emptySet()).quotas.single().templateName)
    }

    @Test
    fun anActionOnAWorkoutDeletedMeanwhileDoesNothing() = runBlocking {
        // Finding 6: a dialog opened before the workout was deleted.
        storedWithWorkouts()
        val target = store.pinQuota(planId, "strength", d("2027-02-02"), CountedBy.ASSIGNED)!!
        val session = store.pin(planId, "run-1")!!
        weeks.deleteSession("r1")
        val json = storedJson()
        val linkRows = links()
        assertFalse(store.linkQuota("r1", KIND_ENDURANCE, target))
        assertEquals(LinkResult.WORKOUT_GONE, store.link("r1", KIND_ENDURANCE, session))
        assertFalse(store.unlink(KIND_ENDURANCE, "r1"))
        assertFalse(store.detachAutomatic("r1", KIND_ENDURANCE, d("2027-02-02")))
        assertEquals(linkRows, links(), "no orphan link is written")
        assertEquals(json, storedJson())
    }

    @Test
    fun deletingAWorkoutMovesNoOtherCount() = runBlocking {
        // D2 through the store: Run (specific, 1) and Any endurance (generic, 1); Monday's run goes to Run, Tuesday's to Any.
        importPlan(
            """
            {"schemaVersion":1,"mode":"snapshot","planId":"weekly","baseRevision":null,"plan":{"name":"Weekly","timeZone":"Europe/Berlin",
             "quotas":[{"key":"run","title":"Run","kind":"endurance","timesPerWeek":1,"sport":"run"},
                       {"key":"any","title":"Any","kind":"endurance","timesPerWeek":1}]}}
            """.trimIndent(),
        )
        clock = ms("2027-02-05T12:00:00Z")
        weeks.insertManualSession(run("r1", "2027-02-01"), emptyList(), emptyList())
        weeks.insertManualSession(run("r2", "2027-02-02"), emptyList(), emptyList())
        clock = ms("2027-02-09T12:00:00Z")
        store.closeWeeks()
        assertEquals(listOf("r1" to "run", "r2" to "any"), counted())
        weeks.deleteSession("r1")
        assertEquals(listOf("r2" to "any"), counted(), "r2 stays where it was; nothing reshuffles")
        val json = storedJson()
        days.setDay(d("2027-02-03"), null, "a note only")
        assertEquals(json, storedJson())
    }

    // ------------------------------------------------------------------ a dated session is held by one workout

    /** The weekly plan with a dated strength session on Thursday 4 February besides the dated run. */
    private val datedPlan = plan.replace(
        """"localDate":"2027-02-03"}]""",
        """"localDate":"2027-02-03"},{"key":"lift-1","title":"Lift","kind":"strength","localDate":"2027-02-04"}]""",
    )

    private fun activeLift(id: String, date: String) =
        StrengthWorkoutEntity(id, "active", ms("${date}T07:00:00Z"), null, "Europe/Berlin", date, null, null, null, false)

    /** Links in force (not revoked) of one workout. */
    private fun inForce(id: String) = links().filter { it.activityId == id && it.revokedUtcMs == null }

    /** The backup's check (BackupManager.writeBackup) on a snapshot of the database as it is now. */
    private fun backupProblem(): String? = runBlocking {
        val file = File.createTempFile("plan-store", ".db").also { it.delete() }
        try {
            db.useWriterConnection { c -> c.usePrepared("VACUUM INTO ?") { st -> st.bindText(1, file.path); st.step() } }
            BundledSQLiteDriver().open(file.path).use { DatabaseDump.restoreProblem(it, emptySet()) }
        } finally {
            file.delete()
        }
    }

    @Test
    fun twoAssignmentsPreparedWhileTheSessionWasFreeOnlyTheFirstWins() = runBlocking {
        importPlan()
        clock = ms("2027-02-03T19:00:00Z")
        weeks.insertManualSession(run("r1", "2027-02-03"), emptyList(), emptyList())
        weeks.insertManualSession(run("r2", "2027-02-03", hour = 18), emptyList(), emptyList())
        store.linkQuota("r2", KIND_ENDURANCE, store.pinQuota(planId, "easy-run", d("2027-02-03"), CountedBy.ASSIGNED)!!)
        val before = inForce("r2")
        // Both dialogs pinned the session while it was free.
        val first = store.pin(planId, "run-1")!!
        val second = store.pin(planId, "run-1")!!
        assertEquals(LinkResult.LINKED, store.link("r1", KIND_ENDURANCE, first))
        assertEquals(LinkResult.SESSION_TAKEN, store.link("r2", KIND_ENDURANCE, second))
        assertEquals(before, inForce("r2"), "the losing workout keeps its previous link")
        assertEquals(ActivityRef(KIND_ENDURANCE, "r1"), data().activityFor(planId, data().internalId(planId, "run-1")!!))
        // The holder itself may be linked again (same session or another): it is not held against itself.
        assertEquals(LinkResult.LINKED, store.link("r1", KIND_ENDURANCE, store.pin(planId, "run-1")!!))
        assertEquals(1, inForce("r1").size)
        assertNull(backupProblem())
    }

    @Test
    fun startingARecordingFromAHeldSessionWritesNothing() = runBlocking {
        importPlan(datedPlan)
        clock = ms("2027-02-03T19:00:00Z")
        val target = store.pin(planId, "run-1")!!
        // Start first, still running: an assignment of another workout is refused.
        assertTrue(db.sessionDao().insertSessionWithLink(run("live", "2027-02-03", finished = false), store.linkRow("live", KIND_ENDURANCE, target)))
        weeks.insertManualSession(run("r1", "2027-02-03", hour = 12), emptyList(), emptyList())
        assertEquals(LinkResult.SESSION_TAKEN, store.link("r1", KIND_ENDURANCE, store.pin(planId, "run-1")!!))
        assertTrue(inForce("r1").isEmpty())
        // Assignment first: a start prepared while the session was free writes neither the recording nor its link.
        weeks.deleteSession("live")
        val prepared = store.pin(planId, "run-1")!!
        assertEquals(LinkResult.LINKED, store.link("r1", KIND_ENDURANCE, store.pin(planId, "run-1")!!))
        assertFalse(db.sessionDao().insertSessionWithLink(run("late", "2027-02-03", finished = false), store.linkRow("late", KIND_ENDURANCE, prepared)))
        assertNull(db.sessionDao().session("late"))
        assertTrue(links().none { it.activityId == "late" })
    }

    @Test
    fun startingAStrengthWorkoutFromAHeldSessionWritesNothing() = runBlocking {
        importPlan(datedPlan)
        clock = ms("2027-02-04T07:00:00Z")
        val target = store.pin(planId, "lift-1")!!
        // Start first: the running workout holds the session; a finished one assigned afterwards is refused.
        val started = db.strengthDao().startLinkedWorkout(StrengthRows(workouts = listOf(activeLift("s1", "2027-02-04"))), store.linkRow("s1", KIND_STRENGTH, target))
        assertEquals(LinkedStart.Started("s1"), started)
        weeks.insertManualWorkout(lift("w1", "2027-02-04"))
        assertEquals(LinkResult.SESSION_TAKEN, store.link("w1", KIND_STRENGTH, store.pin(planId, "lift-1")!!))
        assertTrue(inForce("w1").isEmpty())
        // Assignment first: a start prepared while the session was free starts nothing.
        weeks.deleteWorkout("s1")
        val prepared = store.pin(planId, "lift-1")!!
        assertEquals(LinkResult.LINKED, store.link("w1", KIND_STRENGTH, store.pin(planId, "lift-1")!!))
        val refused = db.strengthDao().startLinkedWorkout(StrengthRows(workouts = listOf(activeLift("s2", "2027-02-04"))), store.linkRow("s2", KIND_STRENGTH, prepared))
        assertEquals(LinkedStart.SessionTaken, refused)
        assertNull(db.strengthDao().activeWorkout())
        assertTrue(links().none { it.activityId == "s2" })
        assertNull(backupProblem())
    }

    @Test
    fun aQuotaStillTakesSeveralWorkouts() = runBlocking {
        importPlan()
        clock = ms("2027-02-03T19:00:00Z")
        val quota = store.pinQuota(planId, "easy-run", d("2027-02-03"), CountedBy.STARTED)!!
        assertTrue(db.sessionDao().insertSessionWithLink(run("q1", "2027-02-03", hour = 7), store.quotaLinkRow("q1", KIND_ENDURANCE, quota)))
        assertTrue(db.sessionDao().insertSessionWithLink(run("q2", "2027-02-03", hour = 9), store.quotaLinkRow("q2", KIND_ENDURANCE, quota)))
        weeks.insertManualSession(run("q3", "2027-02-03", hour = 11), emptyList(), emptyList())
        assertTrue(store.linkQuota("q3", KIND_ENDURANCE, store.pinQuota(planId, "easy-run", d("2027-02-03"), CountedBy.ASSIGNED)!!))
        val strengthQuota = store.pinQuota(planId, "strength", d("2027-02-03"), CountedBy.STARTED)!!
        assertEquals(LinkedStart.Started("s1"), db.strengthDao().startLinkedWorkout(StrengthRows(workouts = listOf(activeLift("s1", "2027-02-03"))), store.quotaLinkRow("s1", KIND_STRENGTH, strengthQuota)))
        weeks.finishWorkout("s1", ms("2027-02-03T08:00:00Z"))
        assertEquals(LinkedStart.Started("s2"), db.strengthDao().startLinkedWorkout(StrengthRows(workouts = listOf(activeLift("s2", "2027-02-03"))), store.quotaLinkRow("s2", KIND_STRENGTH, strengthQuota)))
        val pd = data()
        assertEquals(listOf("q1", "q2", "q3"), listOf("q1", "q2", "q3").filter { pd.quotaLink(KIND_ENDURANCE, it)?.target?.quotaKey == "easy-run" })
        assertEquals(listOf("s1", "s2"), listOf("s1", "s2").filter { pd.quotaLink(KIND_STRENGTH, it)?.target?.quotaKey == "strength" })
    }

    /** Two links in force to one dated session, as a database upgraded from version 11 may hold. */
    private fun legacyLinks(vararg ids: String) = runBlocking {
        val target = store.pin(planId, "run-1")!!
        ids.forEachIndexed { i, id ->
            db.planDao().insertLink(PlanLinkEntity("legacy-$i", id, KIND_ENDURANCE, planId, target.sessionKey, target.sessionInternalId, target.toJson(), clock + i, null))
        }
    }

    @Test
    fun twoLegacyLinksToOneSessionSurviveClosingUnlinkAndReassign() = runBlocking {
        importPlan()
        clock = ms("2027-02-03T19:00:00Z")
        weeks.insertManualSession(run("r1", "2027-02-03", hour = 7), emptyList(), emptyList())
        weeks.insertManualSession(run("r2", "2027-02-03", hour = 9), emptyList(), emptyList())
        legacyLinks("r1", "r2")
        clock = ms("2027-02-09T12:00:00Z")
        store.closeWeeks()
        fun holders() = storedWeek().sessions.filter { it.key == "run-1" }.map { it.done?.id }
        assertEquals(listOf("r1", "r2"), holders().sortedBy { it })
        assertNull(backupProblem())
        // Unlink one: only its own row opens; the other keeps its claim.
        assertTrue(store.unlink(KIND_ENDURANCE, "r1"))
        assertEquals(listOf(null, "r2"), holders().sortedBy { it ?: "" })
        assertNull(backupProblem())
        // Reassigning it while the other holds the session is refused; nothing moves.
        val json = storedJson()
        assertEquals(LinkResult.SESSION_TAKEN, store.link("r1", KIND_ENDURANCE, store.pin(planId, "run-1")!!))
        assertEquals(json, storedJson())
        // Once the other is detached too, it can be assigned again and takes one row only.
        assertTrue(store.unlink(KIND_ENDURANCE, "r2"))
        assertEquals(LinkResult.LINKED, store.link("r1", KIND_ENDURANCE, store.pin(planId, "run-1")!!))
        assertEquals(listOf("r1"), holders().filterNotNull())
        assertNull(backupProblem())
    }

    @Test
    fun aLegacySecondLinkFinishedLaterDoesNotTakeTheStoredRow() = runBlocking {
        // Before the fix, settling the late workout marked every stored row of the session: the first workout lost its
        // claim, and the backup check refused the week.
        importPlan()
        clock = ms("2027-02-03T19:00:00Z")
        weeks.insertManualSession(run("r1", "2027-02-03", hour = 7), emptyList(), emptyList())
        db.sessionDao().insertSession(run("live", "2027-02-03", finished = false, hour = 18))
        legacyLinks("r1", "live")
        clock = ms("2027-02-09T12:00:00Z")
        store.closeWeeks()
        assertEquals(listOf("r1"), storedWeek().sessions.filter { it.key == "run-1" }.map { it.done?.id })
        weeks.finishSession("live", clock)
        assertEquals(listOf("r1"), storedWeek().sessions.filter { it.key == "run-1" }.map { it.done?.id })
        assertNull(backupProblem())
    }

    // ------------------------------------------------------------------ an unfinished linked workout is not done

    @Test
    fun aSessionHeldByAnUnfinishedWorkoutIsRunningAndNotFree() = runBlocking {
        importPlan(datedPlan)
        clock = ms("2027-02-03T17:10:00Z")
        assertEquals(SessionStatus.OPEN, data().sessionStatus(planId, "run-1"))
        assertEquals(SessionStatus.OPEN, data().sessionStatus(planId, "lift-1"))
        // A recording started from the dated run.
        db.sessionDao().insertSessionWithLink(run("live", "2027-02-03", finished = false), store.linkRow("live", KIND_ENDURANCE, store.pin(planId, "run-1")!!))
        // A strength workout started from the dated lift.
        db.strengthDao().startLinkedWorkout(StrengthRows(workouts = listOf(activeLift("s1", "2027-02-04"))), store.linkRow("s1", KIND_STRENGTH, store.pin(planId, "lift-1")!!))
        var pd = data()
        assertEquals(SessionStatus.RUNNING, pd.sessionStatus(planId, "run-1"))
        assertEquals(SessionStatus.RUNNING, pd.sessionStatus(planId, "lift-1"))
        assertFalse(pd.isFinished(ActivityRef(KIND_ENDURANCE, "live")))
        // Held, so not offered as free (the assignment picker's rule).
        assertTrue(pd.sessionStatus(planId, "run-1") != SessionStatus.OPEN)
        weeks.finishSession("live", ms("2027-02-03T17:30:00Z"))
        weeks.finishWorkout("s1", ms("2027-02-04T08:00:00Z"))
        pd = data()
        assertEquals(SessionStatus.DONE, pd.sessionStatus(planId, "run-1"))
        assertEquals(SessionStatus.DONE, pd.sessionStatus(planId, "lift-1"))
        assertTrue(pd.isFinished(ActivityRef(KIND_STRENGTH, "s1")))
    }
}

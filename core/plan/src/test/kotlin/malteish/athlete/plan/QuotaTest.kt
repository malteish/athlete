package malteish.athlete.plan

import java.time.Instant
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

/** Weekly quotas (Quotas.kt): exchange, validation, local edits, merge, counting, weeks and history. */
class QuotaTest {
    private val planId = "weekly-a"
    private val fixture = resource("weekly-a.snapshot.json")
    private val week = LocalDate.parse("2027-02-01")

    private fun d(text: String) = LocalDate.parse(text)
    private fun ms(text: String) = Instant.parse(text).toEpochMilli()

    /** An installation with a clock the test sets and a list of workouts. */
    private class App(var now: Long, val catalog: Catalog = Installation().catalog) {
        val repository = InMemoryPlanRepository()
        val activities = mutableListOf<PlanActivity>()
        val exchange = PlanExchange(repository, { catalog }, clock = { now })
        val tracker = PlanTracker(repository, { catalog }, clock = { now }, activities = { activities })

        fun import(text: String): Revision = when (val p = exchange.preview(text)) {
            is PreviewResult.Rejected -> fail("rejected: ${exchange.errorReport(p.errors)}")
            is PreviewResult.Ready -> when (val r = exchange.apply(p.preview)) {
                is ApplyResult.Applied -> r.revision
                else -> fail("not applied: $r")
            }
        }

        fun edit(planId: String, operations: EditOperations): Revision = when (val r = exchange.editLocally(planId, operations.toString())) {
            is ApplyResult.Applied -> r.revision
            is ApplyResult.Invalid -> fail(exchange.errorReport(r.errors))
            else -> fail("not applied: $r")
        }

        fun errors(text: String): List<PlanError> = when (val p = exchange.preview(text)) {
            is PreviewResult.Rejected -> p.errors
            is PreviewResult.Ready -> fail("expected errors")
        }

        fun quota(planId: String, key: String): Quota = repository.head(planId)!!.state.toQuota(EntityId(EntityKind.QUOTA, key))

        /** Links [activityId] to a quota as starting from it or assigning it would. */
        fun link(planId: String, key: String, activityId: String, date: LocalDate, by: CountedBy) {
            val target = tracker.pinQuota(planId, key, date, by) ?: fail("no quota $key")
            repository.linkQuota(QuotaLink(activityId, target, now))
        }

        fun balance(planId: String, weekStart: LocalDate, paused: Set<String> = emptySet()) = tracker.weeklyBalance(planId, weekStart, paused)
    }

    private fun strength(id: String, date: String, template: String? = "upper-a", everLinked: Boolean = false) =
        PlanActivity(id, ACTIVITY_STRENGTH, d(date), templateId = template, startUtcMs = ms("${date}T07:00:00Z") + id.hashCode() % 1000, everLinked = everLinked)

    private fun run(id: String, date: String, sport: String = "run", everLinked: Boolean = false) =
        PlanActivity(id, ACTIVITY_ENDURANCE, d(date), sport = sport, startUtcMs = ms("${date}T17:00:00Z"), everLinked = everLinked)

    /** Plan imported in the week before [week]. */
    private fun app(): App = App(ms("2027-01-27T12:00:00Z")).also { it.import(fixture) }

    private fun QuotaBalance.by(): List<Pair<String, CountedBy>> = counted.map { it.activityId to it.countedBy }

    // ------------------------------------------------------------------ exchange and validation

    @Test
    fun `a plan of quotas only is imported, exported and imported again unchanged`() {
        val app = app()
        val plan = app.repository.head(planId)!!.state.toPlan()
        assertEquals(listOf("strength-a", "easy-run", "functional"), plan.quotas.map { it.key })
        assertTrue(plan.phases.isEmpty() && plan.weeks.isEmpty() && plan.sessions.isEmpty())
        assertEquals(Quota("easy-run", "Easy run", QuotaKind.ENDURANCE, 2, sport = "run"), plan.quotas[1])

        val exported = app.exchange.export(planId)!!
        val root = json(exported).jsonObject
        assertEquals(3, root.getValue("plan").jsonObject.getValue("quotas").jsonArray.size)
        val templates = root.getValue("catalog").jsonObject.getValue("strengthTemplates").jsonArray
        assertEquals(listOf("upper-a", "lower-a"), templates.map { it.jsonObject.getValue("id").jsonPrimitive.content })

        val other = App(app.now)
        other.import(exported)
        assertEquals(app.repository.head(planId)!!.state, other.repository.head(planId)!!.state)
        assertEquals(canonical(json(exported)), canonical(json(other.exchange.export(planId)!!)))
    }

    @Test
    fun `documents without quotas stay valid and leave the list out`() {
        val app = Installation()
        app.importFixture()
        val plan = json(app.exchange.export(PLAN_ID)!!).jsonObject.getValue("plan").jsonObject
        // Left out, so that older app versions can still import the export.
        assertFalse("quotas" in plan)
        assertTrue(app.head.state.toPlan().quotas.isEmpty())
    }

    @Test
    fun `an unknown template is an error that lists the valid template ids`() {
        val app = App(0)
        val error = assertSingleError(
            app.errors(edited(fixture, "/plan/quotas/0/strengthTemplateId" to text("upper-x"))),
            ErrorCode.UNKNOWN_REFERENCE, "/plan/quotas/0/strengthTemplateId",
        )
        assertEquals(listOf("upper-a", "lower-a"), error.allowed)
        assertTrue("strengthTemplates" in error.message)
    }

    @Test
    fun `quota fields are checked with helpful errors`() {
        val app = App(0)
        assertSingleError(app.errors(edited(fixture, "/plan/quotas/1/strengthTemplateId" to text("upper-a"))), ErrorCode.INVALID_COMBINATION, "/plan/quotas/1/strengthTemplateId")
        assertSingleError(app.errors(edited(fixture, "/plan/quotas/0/sport" to text("run"))), ErrorCode.INVALID_COMBINATION, "/plan/quotas/0/sport")
        assertSingleError(app.errors(edited(fixture, "/plan/quotas/2/validUntil" to text("2027-01-31"))), ErrorCode.IMPOSSIBLE_WINDOW, "/plan/quotas/2/validUntil")
        assertSingleError(app.errors(edited(fixture, "/plan/quotas/0/timesPerWeek" to number(0))), ErrorCode.INVALID_VALUE, "/plan/quotas/0/timesPerWeek")
        assertSingleError(app.errors(edited(fixture, "/plan/quotas/0/timesPerWeek" to null)), ErrorCode.MISSING_FIELD, "/plan/quotas/0")
        assertSingleError(app.errors(edited(fixture, "/plan/quotas/0/kind" to text("swim"))), ErrorCode.INVALID_VALUE, "/plan/quotas/0/kind")
        assertSingleError(app.errors(edited(fixture, "/plan/quotas/2/key" to text("strength-a"))), ErrorCode.DUPLICATE_ID, "/plan/quotas/2/key")
    }

    @Test
    fun `a patch adds, changes and removes quotas by key`() {
        val app = app()
        val base = app.repository.head(planId)!!
        val patch = """{"schemaVersion":1,"mode":"patch","planId":"$planId","baseRevision":"${base.id}","operations":[
            {"op":"add","entity":"quota","value":{"key":"strength-b","title":"Strength B","kind":"strength","timesPerWeek":1,"strengthTemplateId":"lower-a"}},
            {"op":"set","entity":"quota","id":"easy-run","field":"timesPerWeek","value":3},
            {"op":"remove","entity":"quota","id":"functional"}]}"""
        app.import(patch)
        val quotas = app.repository.head(planId)!!.state.toPlan().quotas
        assertEquals(listOf("strength-a" to 2, "easy-run" to 3, "strength-b" to 1), quotas.map { it.key to it.timesPerWeek })
    }

    // ------------------------------------------------------------------ local edits, copy, undo, merge

    @Test
    fun `quotas are added, edited, copied, removed and undone as revisions`() {
        val app = App(ms("2027-01-27T12:00:00Z"))
        assertTrue(app.exchange.create(planId, "Weekly", "Europe/Berlin") is ApplyResult.Applied)
        var state = app.repository.head(planId)!!.state
        app.edit(planId, PlanEdits.putQuota(state, Quota("kraft-a", "Kraft A", QuotaKind.STRENGTH, 2, strengthTemplateId = "upper-a")))
        state = app.repository.head(planId)!!.state
        app.edit(planId, PlanEdits.putQuota(state, Quota("lauf", "Lauf", QuotaKind.ENDURANCE, 2, sport = "run")))
        state = app.repository.head(planId)!!.state
        app.edit(planId, PlanEdits.putQuota(state, app.quota(planId, "kraft-a").copy(timesPerWeek = 3)))
        state = app.repository.head(planId)!!.state
        // An edited quota keeps its place.
        assertEquals(listOf("kraft-a" to 3, "lauf" to 2), state.quotas().map { it.key to it.timesPerWeek })

        app.edit(planId, (PlanEdits.copyQuota(state, "kraft-a", "Kraft B") as EditResult.Ok).operations)
        state = app.repository.head(planId)!!.state
        assertEquals(listOf("kraft-a", "lauf", "kraft-b"), state.quotas().map { it.key })
        assertEquals("upper-a", app.quota(planId, "kraft-b").strengthTemplateId)

        app.edit(planId, (PlanEdits.removeQuota(state, "lauf") as EditResult.Ok).operations)
        assertEquals(listOf("kraft-a", "kraft-b"), app.repository.head(planId)!!.state.quotas().map { it.key })
        assertEquals(6, app.repository.revisions(planId).size, "every edit is one revision in the change log")

        assertTrue(app.exchange.revertHead(planId) is ApplyResult.Applied)
        assertEquals(listOf("kraft-a", "lauf", "kraft-b"), app.repository.head(planId)!!.state.quotas().map { it.key })
        assertTrue(PlanEdits.removeQuota(state, "nope") is EditResult.Refused)
    }

    @Test
    fun `a quota changed locally and in the incoming document is merged field by field`() {
        val app = app()
        val base = app.repository.head(planId)!!
        app.edit(planId, PlanEdits.putQuota(base.state, app.quota(planId, "strength-a").copy(timesPerWeek = 3, title = "Strength A (gym)")))
        val incoming = edited(
            fixture, "/baseRevision" to text(base.id),
            "/plan/quotas/0/timesPerWeek" to number(4),
            "/plan/quotas/1/notes" to text("Easy pace."),
        )
        val preview = (app.exchange.preview(incoming) as PreviewResult.Ready).preview
        assertEquals(ChangeClass.CONFLICT, preview.change("quota/strength-a#timesPerWeek").cls)
        assertEquals(ChangeClass.PROPOSED, preview.change("quota/easy-run#notes").cls)
        assertEquals(listOf("quota/strength-a#title"), preview.keptLocal.map { it.id })

        val result = app.exchange.apply(preview, mapOf("quota/strength-a#timesPerWeek" to Choice.INCOMING))
        assertTrue(result is ApplyResult.Applied, result.toString())
        assertEquals(Quota("strength-a", "Strength A (gym)", QuotaKind.STRENGTH, 4, "upper-a", notes = app.quota(planId, "strength-a").notes), app.quota(planId, "strength-a"))
        assertEquals("Easy pace.", app.quota(planId, "easy-run").notes)
    }

    @Test
    fun `a deleted template leaves the plan valid and editable, but is reported on import`() {
        val app = app()
        val without = App(app.now, app.catalog.copy(strengthTemplates = app.catalog.strengthTemplates.filter { it.id != "upper-a" }))
        // Same plan in an installation whose template was deleted.
        app.repository.revisions(planId).forEach { r ->
            without.repository.commit(r, without.repository.head(planId)?.id, r.state.entities.keys.associateWith { k -> app.repository.internalId(planId, k)!! })
        }
        val renamed = without.edit(planId, EditOperations(listOf(PlanEdits.set(EntityKind.QUOTA, "strength-a", "title", text("Strength A, new")))))
        assertEquals("upper-a", renamed.state.toQuota(EntityId(EntityKind.QUOTA, "strength-a")).strengthTemplateId)
        assertNull(without.tracker.pinQuota(planId, "strength-a", week, CountedBy.STARTED)!!.templateName)

        // Re-importing the export names the missing template and lists the ones that exist.
        val error = without.errors(without.exchange.export(planId)!!).single()
        assertEquals(ErrorCode.UNKNOWN_REFERENCE to "/plan/quotas/0/strengthTemplateId", error.code to error.path)
        assertEquals(listOf("lower-a"), error.allowed)
    }

    // ------------------------------------------------------------------ counting

    @Test
    fun `workouts count when started, assigned or clearly matching, and more is shown as more`() {
        val app = app()
        app.now = ms("2027-02-05T12:00:00Z")
        app.activities += listOf(
            strength("s1", "2027-02-01"),
            strength("s2", "2027-02-02", template = null),
            strength("s3", "2027-02-04"),
            strength("s4", "2027-02-05", template = "lower-a"),
            run("r1", "2027-02-02"),
            run("r2", "2027-02-03", sport = "bike"),
            run("r3", "2027-02-04", everLinked = true),
            run("o1", "2027-02-03", sport = "other"),
        )
        app.link(planId, "strength-a", "s2", d("2027-02-02"), CountedBy.STARTED)
        app.link(planId, "functional", "o1", d("2027-02-03"), CountedBy.ASSIGNED)

        val b = app.balance(planId, week)
        val byKey = b.quotas.associateBy { it.quotaKey }
        assertEquals(listOf("s1" to CountedBy.AUTOMATIC, "s2" to CountedBy.STARTED, "s3" to CountedBy.AUTOMATIC), byKey.getValue("strength-a").by())
        assertEquals(3, byKey.getValue("strength-a").count)
        assertEquals(2, byKey.getValue("strength-a").done, "over-fulfilment is not added to the total")
        // A bike ride does not match a run quota; a workout whose link was revoked never counts automatically.
        assertEquals(listOf("r1" to CountedBy.AUTOMATIC), byKey.getValue("easy-run").by())
        assertEquals(listOf("o1" to CountedBy.ASSIGNED), byKey.getValue("functional").by())
        assertEquals(2 + 1 + 1, b.completed)
        assertEquals(6, b.planned)
        assertEquals("4 of 6 planned sessions", b.summary)
        assertEquals(planId to "strength-a", app.tracker.quotaCounter.automaticFor("s1")!!.let { it.first to it.second.key })
        assertNull(app.tracker.quotaCounter.automaticFor("s2"), "s2 was started from the quota, not matched")
    }

    @Test
    fun `assigning moves an automatic count and detaching stops it`() {
        val app = app()
        app.now = ms("2027-02-05T12:00:00Z")
        app.activities += strength("s1", "2027-02-01")
        assertEquals(1, app.balance(planId, week).quotas.first { it.quotaKey == "strength-a" }.count)

        app.link(planId, "functional", "s1", d("2027-02-01"), CountedBy.ASSIGNED)
        val moved = app.balance(planId, week).quotas.associate { it.quotaKey to it.by() }
        assertEquals(emptyList(), moved.getValue("strength-a"), "a workout counts once")
        assertEquals(listOf("s1" to CountedBy.ASSIGNED), moved.getValue("functional"))

        // Detached: the app revokes the link; the workout keeps a revoked row and is not counted again.
        app.repository.unlinkQuota("s1")
        app.activities[0] = app.activities[0].copy(everLinked = true)
        assertTrue(app.balance(planId, week).quotas.all { it.counted.isEmpty() })
        assertNull(app.tracker.quotaCounter.automaticFor("s1"))
    }

    @Test
    fun `an automatic match goes to one quota only, preferring one that is not full`() {
        val app = App(ms("2027-01-27T12:00:00Z"))
        app.exchange.create(planId, "Two run quotas", "Europe/Berlin")
        var state = app.repository.head(planId)!!.state
        app.edit(planId, PlanEdits.putQuota(state, Quota("run-a", "Run A", QuotaKind.ENDURANCE, 1, sport = "run")))
        state = app.repository.head(planId)!!.state
        app.edit(planId, PlanEdits.putQuota(state, Quota("run-b", "Run B", QuotaKind.ENDURANCE, 1, sport = "run")))
        app.now = ms("2027-02-06T12:00:00Z")
        app.activities += listOf(run("r1", "2027-02-01"), run("r2", "2027-02-02"), run("r3", "2027-02-03"))

        val counts = app.balance(planId, week).quotas.associate { it.quotaKey to it.counted.map { c -> c.activityId } }
        assertEquals(mapOf("run-a" to listOf("r1", "r3"), "run-b" to listOf("r2")), counts)
        assertEquals(3, counts.values.sumOf { it.size }, "each workout counts once")
    }

    @Test
    fun `a dated session link and a quota link never both count`() {
        val app = app()
        app.now = ms("2027-02-05T12:00:00Z")
        // The app sets everLinked for a workout linked to a dated session; such a workout is not counted for a quota.
        app.activities += strength("s1", "2027-02-01", everLinked = true)
        assertTrue(app.balance(planId, week).quotas.all { it.counted.isEmpty() })
    }

    // ------------------------------------------------------------------ weeks, time zone, history, pauses

    @Test
    fun `a workout counts in the week of its local date`() {
        val app = app()
        app.now = ms("2027-02-10T12:00:00Z")
        app.activities += listOf(run("sun", "2027-02-07"), run("mon", "2027-02-08"))
        assertEquals(listOf("sun"), app.balance(planId, week).quotas.first { it.quotaKey == "easy-run" }.counted.map { it.activityId })
        assertEquals(listOf("mon"), app.balance(planId, week.plusDays(7)).quotas.first { it.quotaKey == "easy-run" }.counted.map { it.activityId })
    }

    @Test
    fun `plan weeks decide where a week starts`() {
        val plan = Plan("p", "Europe/Berlin", weeks = listOf(Week("w1", "2027-02-03", WeekType.LOAD)))
        assertEquals(d("2027-02-03"), plan.weekStartOf(d("2027-02-09")))
        assertEquals(d("2027-02-08"), plan.weekStartOf(d("2027-02-10")), "outside plan weeks: Monday")
        assertEquals(d("2027-02-01"), plan.weekStartOf(d("2027-02-02")))
    }

    @Test
    fun `a change after a week ended does not rewrite it, judged in the plan's time zone`() {
        for ((zone, keepsOld) in listOf("Pacific/Auckland" to true, "Europe/Berlin" to false)) {
            val app = App(ms("2027-01-27T12:00:00Z"))
            app.import(edited(fixture, "/plan/timeZone" to text(zone)))
            // Sunday 2027-02-07 13:00 UTC: already Monday in Auckland, still Sunday in Berlin.
            app.now = ms("2027-02-07T13:00:00Z")
            app.edit(planId, PlanEdits.putQuota(app.repository.head(planId)!!.state, app.quota(planId, "easy-run").copy(timesPerWeek = 3)))
            app.now = ms("2027-03-01T12:00:00Z")
            val times = app.balance(planId, week).quotas.first { it.quotaKey == "easy-run" }.times
            assertEquals(if (keepsOld) 2 else 3, times, zone)
            assertEquals(3, app.balance(planId, d("2027-02-08")).quotas.first { it.quotaKey == "easy-run" }.times, zone)
        }
    }

    @Test
    fun `history stays as it was after a quota changes or goes`() {
        val app = app()
        app.now = ms("2027-02-17T12:00:00Z")
        app.activities += run("r1", "2027-02-02")
        app.link(planId, "strength-a", "s1", d("2027-02-02"), CountedBy.STARTED)
        app.activities += strength("s1", "2027-02-02", everLinked = true)
        var state = app.repository.head(planId)!!.state
        app.edit(planId, PlanEdits.putQuota(state, app.quota(planId, "strength-a").copy(timesPerWeek = 3, title = "Strength A+")))
        state = app.repository.head(planId)!!.state
        app.edit(planId, (PlanEdits.removeQuota(state, "easy-run") as EditResult.Ok).operations)

        val past = app.balance(planId, week).quotas.associateBy { it.quotaKey }
        assertEquals(2, past.getValue("strength-a").times)
        assertEquals("Strength A", past.getValue("strength-a").quota.title)
        assertEquals("Strength A+", past.getValue("strength-a").current!!.title)
        assertEquals(listOf("r1"), past.getValue("easy-run").counted.map { it.activityId }, "removed today, still counted then")
        assertNull(past.getValue("easy-run").current)

        val now = app.balance(planId, d("2027-02-15")).quotas.associateBy { it.quotaKey }
        assertEquals(3, now.getValue("strength-a").times)
        assertTrue("easy-run" !in now)
    }

    @Test
    fun `weeks before the plan existed only have quotas with an explicit start`() {
        val app = App(ms("2027-02-20T12:00:00Z"))
        app.import(edited(fixture, "/plan/quotas/2/validFrom" to text("2027-01-04")))
        assertEquals(listOf("functional"), app.balance(planId, d("2027-01-11")).quotas.map { it.quotaKey })
        assertEquals(listOf("strength-a", "easy-run", "functional"), app.balance(planId, d("2027-02-15")).quotas.map { it.quotaKey })
        assertTrue(app.balance(planId, d("2027-04-26")).quotas.none { it.quotaKey == "functional" }, "validUntil ends it")
    }

    @Test
    fun `a quota is paused only when every day it applies is paused`() {
        val app = app()
        app.now = ms("2027-02-20T12:00:00Z")
        app.activities += run("r1", "2027-02-01")
        val whole = (0L..6L).map { week.plusDays(it).toString() }.toSet()
        val b = app.balance(planId, week, whole)
        val run = b.quotas.first { it.quotaKey == "easy-run" }
        assertTrue(run.paused)
        assertEquals(1 to 1, run.done to run.open)
        assertEquals(1, b.completed)
        assertEquals(1, b.planned)
        assertEquals(5, b.paused)

        val partly = app.balance(planId, week, whole - week.toString())
        assertTrue(partly.quotas.none { it.paused })
        assertEquals(6, partly.planned)
    }

    // ------------------------------------------------------------------ pinned targets and evaluation export

    @Test
    fun `the pinned quota is stored as text and read back`() {
        val app = app()
        val target = app.tracker.pinQuota(planId, "strength-a", week, CountedBy.STARTED)!!
        assertEquals("Upper body A", target.templateName)
        assertEquals(target, quotaTargetFromJson(target.toJson()))
        assertNull(app.tracker.pinQuota(planId, "nope", week, CountedBy.STARTED))
    }

    @Test
    fun `the evaluation export lists quotas of a week and what counted for each`() {
        val app = app()
        app.now = ms("2027-02-10T12:00:00Z")
        app.activities += run("r1", "2027-02-02")
        val b = app.balance(planId, week)
        val doc = Json.parseToJsonElement(
            Evaluation.write(
                EvaluationOptions(week, week.plusDays(6)),
                listOf(EvalActivity("r1", "endurance", d("2027-02-02"), "Europe/Berlin", 0, quota = EvalQuotaCount(planId, "easy-run", "Easy run", CountedBy.AUTOMATIC))),
                listOf(EvalWeek(planId, week, b.completed, b.planned, emptyList(), quotas = b.quotas)), emptyList(), 0,
            ),
        ).jsonObject
        val quotas = doc.getValue("planWeeks").jsonArray.single().jsonObject.getValue("quotas").jsonArray.map { it as JsonObject }
        val run = quotas.first { it.getValue("quotaKey").jsonPrimitive.content == "easy-run" }
        assertEquals("2", run.getValue("timesPerWeek").jsonPrimitive.content)
        assertEquals("1", run.getValue("counted").jsonPrimitive.content)
        assertEquals("automatic", run.getValue("activities").jsonArray.single().jsonObject.getValue("countedBy").jsonPrimitive.content)
        val activity = doc.getValue("activities").jsonArray.single().jsonObject
        assertEquals("easy-run", activity.getValue("quota").jsonObject.getValue("quotaKey").jsonPrimitive.content)
    }
}

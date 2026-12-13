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

/** The fixture catalog with the two strength templates the quota fixture names. */
private val CATALOG: Catalog = Installation().catalog.copy(
    strengthTemplates = listOf(CatalogTemplate("upper-a", "Upper body A"), CatalogTemplate("lower-a", "Lower body A")),
)

/** Weekly quotas (Quotas.kt, Weeks.kt): exchange, validation, local edits, merge, counting, weeks and history. */
class QuotaTest {
    private val planId = "weekly-a"
    private val fixture = resource("weekly-a.snapshot.json")
    private val week = LocalDate.parse("2027-02-01")

    private fun d(text: String) = LocalDate.parse(text)
    private fun ms(text: String) = Instant.parse(text).toEpochMilli()

    /**
     * An installation with a clock the test sets and a list of workouts. Plan changes go through [change], which does
     * what the app's PlanStore does around every plan transaction (Quotas.kt): store the weeks that have ended first,
     * then keep every automatic count the change would take away.
     */
    private class App(var now: Long, val catalog: Catalog = CATALOG) {
        val repository = InMemoryPlanRepository()
        val activities = mutableListOf<PlanActivity>()
        val exchange = PlanExchange(repository, { catalog }, clock = { now })
        val tracker = PlanTracker(repository, { catalog }, clock = { now }, activities = { activities })

        fun book(): QuotaBook = tracker.quotas()

        /** The first evaluation after a week ended: what the app does when the plan data is shown. */
        fun evaluate() = repository.record(book().pendingFacts())

        fun <T> change(block: () -> T): T {
            evaluate()
            val before = book()
            val result = block()
            repository.record(QuotaFacts(emptyList(), before.keptCounts(book())))
            return result
        }

        fun import(text: String): Revision = change {
            when (val p = exchange.preview(text)) {
                is PreviewResult.Rejected -> fail("rejected: ${exchange.errorReport(p.errors)}")
                is PreviewResult.Ready -> when (val r = exchange.apply(p.preview)) {
                    is ApplyResult.Applied -> r.revision
                    else -> fail("not applied: $r")
                }
            }
        }

        fun edit(planId: String, operations: EditOperations): Revision = change {
            when (val r = exchange.editLocally(planId, operations.toString())) {
                is ApplyResult.Applied -> r.revision
                is ApplyResult.Invalid -> fail(exchange.errorReport(r.errors))
                else -> fail("not applied: $r")
            }
        }

        fun edit(planId: String, result: EditResult): Revision = edit(planId, (result as EditResult.Ok).operations)

        fun state(planId: String): PlanState = repository.head(planId)!!.state

        fun errors(text: String): List<PlanError> = when (val p = exchange.preview(text)) {
            is PreviewResult.Rejected -> p.errors
            is PreviewResult.Ready -> fail("expected errors")
        }

        fun quota(planId: String, key: String): Quota = state(planId).toQuota(EntityId(EntityKind.QUOTA, key))

        /** Links a workout to a quota as starting from it or assigning it would. */
        fun link(planId: String, key: String, activity: PlanActivity, by: CountedBy) {
            val target = tracker.pinQuota(planId, key, activity.localDate, by) ?: fail("no quota $key on ${activity.localDate}")
            repository.linkQuota(QuotaLink(activity.ref, target, now))
        }

        fun balance(planId: String, date: LocalDate, paused: Set<String> = emptySet()) = tracker.weeklyBalance(planId, date, paused)

        fun quotaRow(planId: String, date: LocalDate, key: String): QuotaBalance = balance(planId, date).quotas.first { it.quotaKey == key }
    }

    private fun strength(id: String, date: String, template: String? = "upper-a", finished: Boolean = true) =
        PlanActivity(ActivityRef(ACTIVITY_STRENGTH, id), d(date), templateId = template, startUtcMs = ms("${date}T07:00:00Z") + id.hashCode() % 1000, finished = finished)

    private fun run(id: String, date: String, sport: String = "run", finished: Boolean = true) =
        PlanActivity(ActivityRef(ACTIVITY_ENDURANCE, id), d(date), sport = sport, startUtcMs = ms("${date}T17:00:00Z"), finished = finished)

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
        // Decision F: at least once, at most 99 times (a sanity bound, not a training rule).
        assertSingleError(app.errors(edited(fixture, "/plan/quotas/0/timesPerWeek" to number(100))), ErrorCode.INVALID_VALUE, "/plan/quotas/0/timesPerWeek")
        app.import(edited(fixture, "/plan/quotas/0/timesPerWeek" to number(99)))
        assertEquals(99, app.quota(planId, "strength-a").timesPerWeek)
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
        assertTrue(app.change { app.exchange.create(planId, "Weekly", "Europe/Berlin") } is ApplyResult.Applied)
        var state = app.repository.head(planId)!!.state
        app.edit(planId, PlanEdits.putQuota(state, Quota("kraft-a", "Kraft A", QuotaKind.STRENGTH, 2, strengthTemplateId = "upper-a")))
        state = app.repository.head(planId)!!.state
        app.edit(planId, PlanEdits.putQuota(state, Quota("lauf", "Lauf", QuotaKind.ENDURANCE, 2, sport = "run")))
        state = app.repository.head(planId)!!.state
        app.edit(planId, PlanEdits.putQuota(state, app.quota(planId, "kraft-a").copy(timesPerWeek = 3)))
        state = app.repository.head(planId)!!.state
        // An edited quota keeps its place.
        assertEquals(listOf("kraft-a" to 3, "lauf" to 2), state.quotas().map { it.key to it.timesPerWeek })

        app.edit(planId, PlanEdits.copyQuota(state, "kraft-a", "Kraft B"))
        state = app.repository.head(planId)!!.state
        assertEquals(listOf("kraft-a", "lauf", "kraft-b"), state.quotas().map { it.key })
        assertEquals("upper-a", app.quota(planId, "kraft-b").strengthTemplateId)

        app.edit(planId, PlanEdits.removeQuota(state, "lauf"))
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
        val s2 = strength("s2", "2027-02-02", template = null)
        val r3 = run("r3", "2027-02-04")
        val o1 = run("o1", "2027-02-03", sport = "other")
        app.activities += listOf(
            strength("s1", "2027-02-01"), s2, strength("s3", "2027-02-04"), strength("s4", "2027-02-05", template = "lower-a"),
            run("r1", "2027-02-02"), run("r2", "2027-02-03", sport = "bike"), r3, o1,
        )
        app.link(planId, "strength-a", s2, CountedBy.STARTED)
        app.link(planId, "functional", o1, CountedBy.ASSIGNED)
        // r3 was assigned and then detached: it keeps a revoked link row and never counts automatically.
        app.link(planId, "easy-run", r3, CountedBy.ASSIGNED)
        app.repository.unlink(r3.ref)

        val b = app.balance(planId, week)
        val byKey = b.quotas.associateBy { it.quotaKey }
        assertEquals(listOf("s1" to CountedBy.AUTOMATIC, "s2" to CountedBy.STARTED, "s3" to CountedBy.AUTOMATIC), byKey.getValue("strength-a").by())
        assertEquals(3, byKey.getValue("strength-a").count)
        assertEquals(2, byKey.getValue("strength-a").done, "over-fulfilment is not added to the total")
        // A bike ride does not match a run quota; a strength workout of another template does not match template A.
        assertEquals(listOf("r1" to CountedBy.AUTOMATIC), byKey.getValue("easy-run").by())
        assertEquals(listOf("o1" to CountedBy.ASSIGNED), byKey.getValue("functional").by())
        assertEquals(2 + 1 + 1, b.completed)
        assertEquals(6, b.planned)
        assertEquals("4 of 6 planned sessions", b.summary)
        val book = app.book()
        assertEquals(planId to "strength-a", book.countOf(ActivityRef(ACTIVITY_STRENGTH, "s1"))!!.let { it.planId to it.quotaKey })
        assertEquals(CountedBy.STARTED, book.countOf(s2.ref)!!.countedBy)
        assertNull(book.countOf(r3.ref))
    }

    @Test
    fun `assigning moves an automatic count and detaching stops it`() {
        val app = app()
        app.now = ms("2027-02-05T12:00:00Z")
        val s1 = strength("s1", "2027-02-01")
        app.activities += s1
        assertEquals(1, app.quotaRow(planId, week, "strength-a").count)

        app.link(planId, "functional", s1, CountedBy.ASSIGNED)
        val moved = app.balance(planId, week).quotas.associate { it.quotaKey to it.by() }
        assertEquals(emptyList(), moved.getValue("strength-a"), "a workout counts once")
        assertEquals(listOf("s1" to CountedBy.ASSIGNED), moved.getValue("functional"))

        app.repository.unlink(s1.ref)
        assertTrue(app.balance(planId, week).quotas.all { it.counted.isEmpty() })
        assertNull(app.book().countOf(s1.ref))
    }

    @Test
    fun `an automatic match goes to one quota only, preferring one that is not full`() {
        val app = App(ms("2027-01-27T12:00:00Z"))
        app.change { app.exchange.create(planId, "Two run quotas", "Europe/Berlin") }
        app.edit(planId, PlanEdits.putQuota(app.state(planId), Quota("run-a", "Run A", QuotaKind.ENDURANCE, 1, sport = "run")))
        app.edit(planId, PlanEdits.putQuota(app.state(planId), Quota("run-b", "Run B", QuotaKind.ENDURANCE, 1, sport = "run")))
        app.now = ms("2027-02-06T12:00:00Z")
        app.activities += listOf(run("r1", "2027-02-01"), run("r2", "2027-02-02"), run("r3", "2027-02-03"))

        val counts = app.balance(planId, week).quotas.associate { it.quotaKey to it.counted.map { c -> c.activityId } }
        assertEquals(mapOf("run-a" to listOf("r1", "r3"), "run-b" to listOf("r2")), counts)
    }

    @Test
    fun `a workout linked to a dated session never counts for a quota`() {
        val app = app()
        app.import(resource(SNAPSHOT))
        app.now = ms("2027-02-05T12:00:00Z")
        val s1 = strength("s1", "2027-02-01")
        app.activities += s1
        assertEquals(1, app.quotaRow(planId, week, "strength-a").count)
        // Through a real link, as the app writes it when the workout is assigned to a planned session.
        app.repository.linkSession(s1.ref, app.tracker.pin(PLAN_ID, "strength-a1")!!, app.now)
        assertEquals(0, app.quotaRow(planId, week, "strength-a").count)
        assertNull(app.book().countOf(s1.ref))
        // And it stays out after the session link is taken back: it was linked once.
        app.repository.unlink(s1.ref)
        assertEquals(0, app.quotaRow(planId, week, "strength-a").count)
    }

    @Test
    fun `generic quotas take any workout of their kind, specific ones go first, other is never automatic`() {
        val app = App(ms("2027-01-27T12:00:00Z"))
        app.change { app.exchange.create(planId, "Generic", "Europe/Berlin") }
        // Generic quotas first in the plan, so only the rule (not the position) can make the specific ones win.
        app.edit(planId, PlanEdits.putQuota(app.state(planId), Quota("any-strength", "Any strength", QuotaKind.STRENGTH, 1)))
        app.edit(planId, PlanEdits.putQuota(app.state(planId), Quota("any-endurance", "Any endurance", QuotaKind.ENDURANCE, 1)))
        app.edit(planId, PlanEdits.putQuota(app.state(planId), Quota("upper", "Upper", QuotaKind.STRENGTH, 1, strengthTemplateId = "upper-a")))
        app.edit(planId, PlanEdits.putQuota(app.state(planId), Quota("run", "Run", QuotaKind.ENDURANCE, 1, sport = "run")))
        app.edit(planId, PlanEdits.putQuota(app.state(planId), Quota("functional", "Functional", QuotaKind.OTHER, 1)))
        app.now = ms("2027-02-06T12:00:00Z")
        app.activities += listOf(
            strength("u1", "2027-02-01"), strength("u2", "2027-02-02"), strength("n1", "2027-02-03", template = null),
            run("r1", "2027-02-01"), run("b1", "2027-02-02", sport = "bike"), run("x1", "2027-02-03", sport = "other"),
        )
        val counts = app.balance(planId, week).quotas.associate { it.quotaKey to it.counted.map { c -> c.activityId } }
        assertEquals(listOf("u1"), counts["upper"], "the specific quota takes the first matching workout")
        assertEquals(listOf("u2", "n1"), counts["any-strength"], "a full specific quota leaves the next one to the generic quota")
        assertEquals(listOf("r1"), counts["run"])
        assertEquals(listOf("b1", "x1"), counts["any-endurance"])
        assertEquals(emptyList(), counts["functional"], "kind other is never matched automatically")
    }

    @Test
    fun `only finished workouts count, a running one is shown as in progress`() {
        val app = app()
        app.now = ms("2027-02-03T18:00:00Z")
        val running = run("r1", "2027-02-03", finished = false)
        val loose = strength("s1", "2027-02-03", finished = false)
        app.activities += listOf(running, loose)
        app.link(planId, "easy-run", running, CountedBy.STARTED)
        val row = app.quotaRow(planId, week, "easy-run")
        assertEquals(0, row.count)
        assertEquals(listOf(running.ref), row.inProgress)
        assertEquals(0, app.quotaRow(planId, week, "strength-a").count, "an unfinished workout is not matched automatically")

        app.activities.replaceAll { it.copy(finished = true) }
        assertEquals(listOf("r1" to CountedBy.STARTED), app.quotaRow(planId, week, "easy-run").by())
        assertEquals(1, app.quotaRow(planId, week, "strength-a").count)
    }

    @Test
    fun `links are told apart by kind and ID, and deleting a workout removes its links`() {
        val app = app()
        app.now = ms("2027-02-05T12:00:00Z")
        val s = strength("x", "2027-02-02")
        val r = run("x", "2027-02-02")
        app.activities += listOf(s, r)
        app.link(planId, "functional", s, CountedBy.ASSIGNED)
        // The run with the same ID is a different workout: it still counts automatically.
        assertEquals(listOf("x" to CountedBy.AUTOMATIC), app.quotaRow(planId, week, "easy-run").by())
        assertEquals(listOf(s.ref), app.quotaRow(planId, week, "functional").counted.map { it.activity })

        // Deleted with its links, then a strength workout with the same ID comes back (e.g. by an import): it is a
        // new workout and counts automatically, not through the old link.
        app.activities.remove(s)
        app.repository.deleteActivity(s.ref)
        app.activities += s
        assertEquals(emptyList(), app.quotaRow(planId, week, "functional").counted)
        assertEquals(listOf("x" to CountedBy.AUTOMATIC), app.quotaRow(planId, week, "strength-a").by())
    }

    // ------------------------------------------------------------------ weeks (decision A, finding 1)

    @Test
    fun `every day belongs to exactly one week, plan weeks win and Monday weeks fill the gaps`() {
        val plan = Plan("p", "Europe/Berlin", weeks = listOf(Week("w1", "2027-02-03", WeekType.LOAD)))
        assertEquals(PlanWeek(d("2027-02-03"), d("2027-02-09")), plan.weekOf(d("2027-02-08")))
        assertEquals(PlanWeek(d("2027-02-03"), d("2027-02-09")), plan.weekOf(d("2027-02-09")))
        assertEquals(PlanWeek(d("2027-02-10"), d("2027-02-14")), plan.weekOf(d("2027-02-10")), "the Monday week after the plan week starts where it ends")
        assertEquals(PlanWeek(d("2027-02-01"), d("2027-02-02")), plan.weekOf(d("2027-02-01")), "and ends where the plan week starts")
        val weeks = PlanWeeks.between(plan.weeks, emptyList(), d("2027-01-25"), d("2027-02-21"))
        assertEquals(listOf("2027-01-25", "2027-02-01", "2027-02-03", "2027-02-10", "2027-02-15"), weeks.map { it.start.toString() })
        // A partition: consecutive, no gaps, no overlaps, at most seven days.
        weeks.zipWithNext().forEach { (a, b) -> assertEquals(a.end.plusDays(1), b.start) }
        assertTrue(weeks.all { it.days.size in 1..7 })

        // Overlapping plan weeks: the later start wins.
        val overlap = Plan("p", "UTC", weeks = listOf(Week("a", "2027-02-01", WeekType.LOAD), Week("b", "2027-02-04", WeekType.LOAD)))
        assertEquals(PlanWeek(d("2027-02-01"), d("2027-02-03")), overlap.weekOf(d("2027-02-02")))
        assertEquals(PlanWeek(d("2027-02-04"), d("2027-02-10")), overlap.weekOf(d("2027-02-08")))
    }

    @Test
    fun `a workout on a shared boundary is counted in one week only, the same in every view`() {
        // Finding 1: plan week starting Wednesday 3 February; Sunday and Monday runs.
        val app = App(ms("2027-01-27T12:00:00Z"))
        app.import(edited(fixture, "/plan/weeks" to json("""[{"key":"w1","startDate":"2027-02-03","type":"load"}]""")))
        app.now = ms("2027-02-09T12:00:00Z")
        app.activities += listOf(run("sun", "2027-02-07"), run("mon", "2027-02-08"))

        // Plan week view and Today (week of a day).
        val planWeek = app.quotaRow(planId, d("2027-02-08"), "easy-run")
        assertEquals(listOf("sun", "mon"), planWeek.counted.map { it.activityId })
        assertEquals("2 of 2", "${planWeek.count} of ${planWeek.times}")
        // Next week in the plan week view: starts the day after, and does not show Monday again.
        val next = app.tracker.weekOf(planId, d("2027-02-10"))
        assertEquals(PlanWeek(d("2027-02-10"), d("2027-02-14")), next)
        assertEquals(0, app.tracker.weeklyBalance(planId, next).quotas.first { it.quotaKey == "easy-run" }.count)
        // Soll-Ist and the evaluation export: the weeks of a range, each workout once.
        val weeks = app.book().weeksBetween(planId, d("2027-02-01"), d("2027-02-14"))
        val counted = weeks.flatMap { w -> app.tracker.weeklyBalance(planId, w).quotas.flatMap { q -> q.counted.map { it.activityId } } }
        assertEquals(listOf("sun", "mon"), counted)
        assertEquals(PlanWeek(d("2027-02-03"), d("2027-02-09")), weeks.single { d("2027-02-08") in it })
        // Assigning: the picker shows the quota with the progress of the same week.
        assertTrue(app.book().assignable(d("2027-02-08")).any { (set, q) -> set.week == planWeek.let { app.tracker.weekOf(planId, d("2027-02-08")) } && q.quota.key == "easy-run" })
    }

    // ------------------------------------------------------------------ finished weeks are facts (decision B)

    @Test
    fun `a week ended in the plan's time zone keeps its quotas after a later time zone change`() {
        // Finding 2: Berlin plan asks for two runs through Sunday 7 February.
        val app = app()
        app.activities += run("r1", "2027-02-02")
        // 00:30 UTC Monday: the Berlin week is over (it ended at 23:00 UTC); three from now on.
        app.now = ms("2027-02-08T00:30:00Z")
        app.edit(planId, PlanEdits.putQuota(app.state(planId), app.quota(planId, "easy-run").copy(timesPerWeek = 3)))
        assertEquals(2, app.quotaRow(planId, week, "easy-run").times)
        // Only the plan's zone changes later; New York's week would have ended only at 05:00 UTC.
        app.now = ms("2027-02-10T12:00:00Z")
        app.edit(planId, PlanEdits.setPlanField("timeZone", text("America/New_York")))
        val row = app.quotaRow(planId, week, "easy-run")
        assertEquals(2, row.times)
        assertEquals(listOf("r1"), row.counted.map { it.activityId })
        assertEquals(3, app.quotaRow(planId, d("2027-02-08"), "easy-run").times)
    }

    @Test
    fun `a change after a week ended does not rewrite it, judged in the plan's time zone`() {
        for ((zone, keepsOld) in listOf("Pacific/Auckland" to true, "Europe/Berlin" to false)) {
            val app = App(ms("2027-01-27T12:00:00Z"))
            app.import(edited(fixture, "/plan/timeZone" to text(zone)))
            // Sunday 2027-02-07 13:00 UTC: already Monday in Auckland, still Sunday in Berlin.
            app.now = ms("2027-02-07T13:00:00Z")
            app.edit(planId, PlanEdits.putQuota(app.state(planId), app.quota(planId, "easy-run").copy(timesPerWeek = 3)))
            app.now = ms("2027-03-01T12:00:00Z")
            assertEquals(if (keepsOld) 2 else 3, app.quotaRow(planId, week, "easy-run").times, zone)
            assertEquals(3, app.quotaRow(planId, d("2027-02-08"), "easy-run").times, zone)
        }
    }

    @Test
    fun `an ended week shows the same before and after it is stored`() {
        val app = app()
        app.activities += listOf(run("r1", "2027-02-02"), strength("s1", "2027-02-03"))
        app.now = ms("2027-02-09T12:00:00Z")
        val before = app.balance(planId, week)
        assertTrue(app.repository.closedWeeks(planId).isEmpty())
        app.evaluate()
        assertTrue(app.repository.closedWeeks(planId).any { it.week == PlanWeek(week, week.plusDays(6)) })
        assertEquals(before, app.balance(planId, week))
        // The automatic counts of the stored week are stored links now.
        assertEquals(setOf("r1", "s1"), app.repository.quotaLinks(planId).map { it.activity.id }.toSet())
        assertEquals(QuotaFacts(emptyList(), emptyList()), app.book().pendingFacts(), "storing is done once")
    }

    @Test
    fun `nothing but the user's own action changes a finished week`() {
        val app = app()
        app.activities += listOf(run("r1", "2027-02-02"), strength("s1", "2027-02-03"))
        app.now = ms("2027-02-17T12:00:00Z")
        val before = app.balance(planId, week)
        // Plan edits, removal, re-creation with the same title, undo, another plan and a time zone change.
        app.edit(planId, PlanEdits.putQuota(app.state(planId), app.quota(planId, "strength-a").copy(timesPerWeek = 3, title = "Strength A+")))
        app.edit(planId, PlanEdits.removeQuota(app.state(planId), "easy-run"))
        app.edit(planId, PlanEdits.putQuota(app.state(planId), Quota(PlanEdits.newQuotaKey(app.state(planId), "Easy run", app.repository.quotaKeys(planId)), "Easy run", QuotaKind.ENDURANCE, 5)))
        assertTrue(app.change { app.exchange.revertHead(planId) } is ApplyResult.Applied)
        app.import(edited(fixture, "/planId" to text("aa-other"), "/plan/quotas/1/validFrom" to text("2027-01-01")))
        app.edit(planId, PlanEdits.setPlanField("timeZone", text("Pacific/Auckland")))
        val after = app.balance(planId, week)
        assertEquals(before.quotas.map { Triple(it.quotaKey, it.times, it.by()) }, after.quotas.map { Triple(it.quotaKey, it.times, it.by()) })
        assertEquals(before.completed to before.planned, after.completed to after.planned)

        // The user's own action on a workout of that week does change it.
        app.repository.unlink(ActivityRef(ACTIVITY_ENDURANCE, "r1"))
        assertEquals(0, app.quotaRow(planId, week, "easy-run").count)
    }

    @Test
    fun `another plan never takes a count away from a finished or a running week`() {
        // Finding 3: a backdated quota in a plan whose ID sorts first.
        val app = App(ms("2027-01-27T12:00:00Z"))
        app.import(edited(fixture, "/planId" to text("zz-plan")))
        app.activities += listOf(run("r1", "2027-02-02"), run("r2", "2027-02-09"))
        app.now = ms("2027-02-10T12:00:00Z")
        app.import(edited(fixture, "/planId" to text("aa-plan"), "/plan/quotas/1/validFrom" to text("2027-01-01")))
        assertEquals(listOf("r1"), app.quotaRow("zz-plan", week, "easy-run").counted.map { it.activityId }, "finished week")
        assertEquals(listOf("r2"), app.quotaRow("zz-plan", d("2027-02-08"), "easy-run").counted.map { it.activityId }, "running week")
        // The new plan owes nothing for a week that ended before it existed here, and a new run goes to it.
        assertTrue(app.balance("aa-plan", week).quotas.isEmpty())
        app.activities += run("r3", "2027-02-10")
        assertEquals(listOf("r3"), app.quotaRow("aa-plan", d("2027-02-08"), "easy-run").counted.map { it.activityId })
    }

    @Test
    fun `undo after a week ended does not bring back what that week asked for`() {
        val app = app()
        app.now = ms("2027-02-05T12:00:00Z")
        app.edit(planId, PlanEdits.putQuota(app.state(planId), app.quota(planId, "easy-run").copy(timesPerWeek = 4)))
        app.now = ms("2027-02-09T12:00:00Z")
        assertTrue(app.change { app.exchange.revertHead(planId) } is ApplyResult.Applied)
        assertEquals(4, app.quotaRow(planId, week, "easy-run").times)
        assertEquals(2, app.quotaRow(planId, d("2027-02-08"), "easy-run").times)
    }

    // ------------------------------------------------------------------ removing and re-creating (decisions C, D)

    @Test
    fun `removing a quota mid-week keeps what counted, explicit or automatic, and owes nothing more`() {
        // Finding 4 / decision C, once with an explicit and once with an automatic count.
        for (explicit in listOf(true, false)) {
            val app = app()
            app.now = ms("2027-02-03T12:00:00Z")
            val r1 = run("r1", "2027-02-02")
            app.activities += r1
            if (explicit) app.link(planId, "easy-run", r1, CountedBy.ASSIGNED)
            app.edit(planId, PlanEdits.removeQuota(app.state(planId), "easy-run"))
            fun check(label: String) {
                val row = app.quotaRow(planId, week, "easy-run")
                assertEquals(listOf("r1"), row.counted.map { it.activityId }, label)
                assertFalse(row.owed, label)
                assertEquals(1 to 0, row.done to row.open, label)
                assertNull(row.current, label)
                val b = app.balance(planId, week)
                assertEquals(1, b.completed, label)
                assertEquals(2 + 2 + 1, b.planned, "$label: strength 2, functional 2, the removed quota only what counted")
            }
            check("explicit=$explicit, running week")
            app.now = ms("2027-02-20T12:00:00Z")
            app.evaluate()
            check("explicit=$explicit, finished week")
        }
    }

    @Test
    fun `a removed quota without counts disappears from its week`() {
        val app = app()
        app.now = ms("2027-02-03T12:00:00Z")
        app.edit(planId, PlanEdits.removeQuota(app.state(planId), "easy-run"))
        assertTrue(app.balance(planId, week).quotas.none { it.quotaKey == "easy-run" })
    }

    @Test
    fun `a new quota never takes over a removed quota's identity`() {
        // Finding 6 / decision D: strength quota "A" with a linked workout is removed, an endurance quota "A" is created.
        val app = App(ms("2027-01-27T12:00:00Z"))
        app.change { app.exchange.create(planId, "Weekly", "Europe/Berlin") }
        app.edit(planId, PlanEdits.putQuota(app.state(planId), Quota(PlanEdits.newQuotaKey(app.state(planId), "A", app.repository.quotaKeys(planId)), "A", QuotaKind.STRENGTH, 2)))
        app.now = ms("2027-02-02T12:00:00Z")
        val s1 = strength("s1", "2027-02-01")
        app.activities += s1
        app.link(planId, "a", s1, CountedBy.STARTED)
        app.edit(planId, PlanEdits.removeQuota(app.state(planId), "a"))
        val key = PlanEdits.newQuotaKey(app.state(planId), "A", app.repository.quotaKeys(planId))
        assertEquals("a-2", key)
        app.edit(planId, PlanEdits.putQuota(app.state(planId), Quota(key, "A", QuotaKind.ENDURANCE, 1)))
        val rows = app.balance(planId, week).quotas.associateBy { it.quotaKey }
        assertEquals(listOf("s1"), rows.getValue("a").counted.map { it.activityId })
        assertEquals(QuotaKind.STRENGTH, rows.getValue("a").quota.kind)
        assertEquals(emptyList(), rows.getValue("a-2").counted, "the strength workout does not count for the new endurance quota")
        assertTrue(app.repository.internalId(planId, EntityId(EntityKind.QUOTA, "a")) != app.repository.internalId(planId, EntityId(EntityKind.QUOTA, "a-2")))
        // Copying also never reuses a key the plan ever had.
        app.edit(planId, PlanEdits.copyQuota(app.state(planId), "a-2", "A", app.repository.quotaKeys(planId)))
        assertEquals(listOf("a-2", "a-3"), app.state(planId).quotas().map { it.key })
    }

    // ------------------------------------------------------------------ assigning (finding 5)

    @Test
    fun `assigning offers the quotas of the workout's own week and day, also removed ones of a finished week`() {
        val app = app()
        // Functional applies from Friday 5 February in this variant.
        app.import(edited(fixture, "/baseRevision" to text(app.repository.head(planId)!!.id), "/plan/quotas/2/validFrom" to text("2027-02-05")))
        app.now = ms("2027-02-10T12:00:00Z")
        app.edit(planId, PlanEdits.removeQuota(app.state(planId), "easy-run"))
        fun keys(date: String) = app.book().assignable(d(date)).filter { it.first.planId == planId }.map { it.second.quota.key }
        assertEquals(listOf("strength-a", "easy-run"), keys("2027-02-01"), "last week, as it was; functional only from Friday")
        assertEquals(listOf("strength-a", "easy-run", "functional"), keys("2027-02-05"))
        assertEquals(listOf("strength-a", "functional"), keys("2027-02-10"), "this week: the current plan")
        val target = app.tracker.pinQuota(planId, "easy-run", d("2027-02-02"), CountedBy.ASSIGNED)!!
        assertEquals(2, target.quota.timesPerWeek)
        assertNull(app.tracker.pinQuota(planId, "functional", d("2027-02-01"), CountedBy.ASSIGNED), "not valid on Monday")
        val r1 = run("r1", "2027-02-02", sport = "bike")
        app.activities += r1
        app.link(planId, "easy-run", r1, CountedBy.ASSIGNED)
        assertEquals(listOf("r1" to CountedBy.ASSIGNED), app.quotaRow(planId, week, "easy-run").by())
    }

    // ------------------------------------------------------------------ plans from elsewhere (decision J)

    @Test
    fun `a snapshot imported on another installation invents nothing for weeks that ended before`() {
        val first = app()
        first.now = ms("2027-02-20T12:00:00Z")
        val other = App(first.now)
        other.import(edited(first.exchange.export(planId)!!, "/plan/quotas/0/validFrom" to text("2027-01-04")))
        other.activities += listOf(strength("s1", "2027-02-02"), strength("s2", "2027-02-16"))
        assertTrue(other.balance(planId, week).quotas.isEmpty(), "no owed and no fulfilled quotas before the import")
        assertNull(other.book().countOf(ActivityRef(ACTIVITY_STRENGTH, "s1")))
        assertTrue(other.book().assignable(d("2027-02-02")).none { it.first.planId == planId })
        assertEquals(listOf("s2"), other.quotaRow(planId, d("2027-02-15"), "strength-a").counted.map { it.activityId }, "the week of the import counts")
        assertEquals(d("2027-02-20"), other.book().firstDay(planId))
    }

    @Test
    fun `a quota ends with validUntil`() {
        val app = app()
        app.now = ms("2027-05-20T12:00:00Z")
        assertTrue(app.balance(planId, d("2027-04-26")).quotas.none { it.quotaKey == "functional" }, "validUntil ends it")
        assertTrue(app.balance(planId, d("2027-04-19")).quotas.any { it.quotaKey == "functional" })
    }

    // ------------------------------------------------------------------ pauses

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

    // ------------------------------------------------------------------ performance (finding 10)

    @Test
    fun `a snapshot tracker works out the counts once`() {
        val app = app()
        app.now = ms("2027-02-05T12:00:00Z")
        app.activities += (1..50).map { run("r$it", "2027-02-0${1 + it % 4}") }
        var reads = 0
        val tracker = PlanTracker(app.repository, { CATALOG }, clock = { app.now }, activities = { reads++; app.activities }, snapshot = true)
        repeat(20) { i ->
            tracker.weeklyBalance(planId, week.plusDays(i % 7.toLong()))
            tracker.quotas().countOf(ActivityRef(ACTIVITY_ENDURANCE, "r$i"))
        }
        assertEquals(1, reads)
    }

    // ------------------------------------------------------------------ pinned targets and evaluation export

    @Test
    fun `the pinned quota is stored as text and read back`() {
        val app = app()
        app.now = ms("2027-02-02T12:00:00Z")
        val target = app.tracker.pinQuota(planId, "strength-a", week, CountedBy.STARTED)!!
        assertEquals("Upper body A", target.templateName)
        assertEquals(target, quotaTargetFromJson(target.toJson()))
        assertNull(app.tracker.pinQuota(planId, "nope", week, CountedBy.STARTED))
        val closed = ClosedWeek(planId, "2027-02-01", "2027-02-07", "r1-x", "Europe/Berlin", listOf(WeekQuota("i", app.quota(planId, "strength-a"), "Upper body A")), 1)
        assertEquals(closed, closedWeekFromJson(closed.toJson()))
    }

    @Test
    fun `the evaluation export lists quotas of a week, but only workouts inside the period`() {
        val app = app()
        app.now = ms("2027-02-10T12:00:00Z")
        app.activities += listOf(run("mon", "2027-02-01"), run("wed", "2027-02-03"))
        val b = app.balance(planId, week)
        fun export(from: LocalDate, to: LocalDate) = Json.parseToJsonElement(
            Evaluation.write(
                EvaluationOptions(from, to),
                listOf(EvalActivity("wed", "endurance", d("2027-02-03"), "Europe/Berlin", 0, quota = EvalQuotaCount(planId, "easy-run", "Easy run", CountedBy.AUTOMATIC))),
                listOf(EvalWeek(planId, week, b.completed, b.planned, emptyList(), quotas = b.quotas, weekEnd = LocalDate.parse(b.weekEnd))), emptyList(), 0,
            ),
        ).jsonObject

        val whole = export(week, week.plusDays(6)).getValue("planWeeks").jsonArray.single().jsonObject
        assertEquals("2027-02-07", whole.getValue("weekEnd").jsonPrimitive.content)
        val run = whole.getValue("quotas").jsonArray.map { it as JsonObject }.first { it.getValue("quotaKey").jsonPrimitive.content == "easy-run" }
        assertEquals("2", run.getValue("timesPerWeek").jsonPrimitive.content)
        assertEquals(listOf("mon", "wed"), run.getValue("activities").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content })
        assertEquals("endurance", run.getValue("activities").jsonArray.first().jsonObject.getValue("kind").jsonPrimitive.content)

        // Finding 7: Wednesday only. The week's totals stay whole, Monday's workout is not named.
        val doc = export(d("2027-02-03"), d("2027-02-03"))
        val partial = doc.getValue("planWeeks").jsonArray.single().jsonObject.getValue("quotas").jsonArray.map { it as JsonObject }
            .first { it.getValue("quotaKey").jsonPrimitive.content == "easy-run" }
        assertEquals("2", partial.getValue("counted").jsonPrimitive.content)
        assertEquals(listOf("wed"), partial.getValue("activities").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content })
        assertFalse("\"mon\"" in doc.toString())
        assertEquals("easy-run", doc.getValue("activities").jsonArray.single().jsonObject.getValue("quota").jsonObject.getValue("quotaKey").jsonPrimitive.content)
    }

    @Test
    fun `the catalog leaves out an empty template list`() {
        val app = Installation()
        app.importFixture()
        assertFalse("strengthTemplates" in json(app.exchange.export(PLAN_ID)!!).jsonObject.getValue("catalog").jsonObject)
    }
}

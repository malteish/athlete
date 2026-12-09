package malteish.athlete.plan

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.jsonObject

class ImportTest {
    private val week2 = LocalDate.parse("2027-01-11")

    @Test
    fun `first import creates everything, grouped by day`() {
        val app = Installation()
        val preview = app.preview(resource(SNAPSHOT))

        assertTrue(preview.firstImport)
        assertTrue(preview.baseKnown)
        assertFalse(preview.freshExportNeeded)
        assertTrue(preview.changes.all { it.type == ChangeType.CREATE && it.cls == ChangeClass.PROPOSED })
        assertEquals(
            listOf("2027-01-04", "2027-01-05", "2027-01-07", "2027-01-09", "2027-01-11", "2027-01-12", "2027-01-14", "2027-01-16", null),
            preview.days.map { it.day },
        )
        assertEquals(0, app.revisionCount)

        val revision = app.applied(app.exchange.apply(preview))
        assertEquals(1, revision.number)
        assertTrue(Regex("r1-[0-9a-f]{12}").matches(revision.id))
        assertEquals(RevisionSource.IMPORT, revision.source)

        val plan = app.head.state.toPlan()
        assertEquals(8, plan.sessions.size)
        assertEquals("Europe/Berlin", plan.timeZone)
        val run = plan.sessions.single { it.key == "run-a" }
        assertEquals(listOf("run-a-warm-up", "run-a-main", "run-a-cool-down"), run.steps.map { it.key })
        assertEquals(4, run.steps[1].count)
        assertEquals(listOf("run" to 60, "walk" to 120), run.steps[1].steps.map { it.movement to it.durationSeconds })
        assertEquals(Load(62.5, "kg"), plan.sessions.single { it.key == "strength-a2" }.sets.first().load)
        assertTrue(plan.sessions.single { it.key == "trail-test" }.fixedDate)
    }

    @Test
    fun `readable keys are mapped once to internal ids and exported unchanged`() {
        val app = Installation()
        app.importFixture()
        val runB = EntityId(EntityKind.SESSION, "run-b")
        val internalId = assertNotNull(app.repository.internalId(PLAN_ID, runB))
        assertTrue(Regex("[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}").matches(internalId))

        app.edit("""[{"op":"set","entity":"session","id":"run-b","field":"title","value":"Intervals"}]""")
        assertEquals(internalId, app.repository.internalId(PLAN_ID, runB))
        assertTrue("\"run-b\"" in app.exchange.export(PLAN_ID)!!)
    }

    @Test
    fun `identical second import changes nothing`() {
        val app = Installation()
        val first = app.importFixture()

        // The very same document, also when formatted differently.
        for (document in listOf(resource(SNAPSHOT), json(resource(SNAPSHOT)).toString())) {
            val preview = app.preview(document)
            assertTrue(preview.alreadyApplied)
            assertEquals(emptyList(), preview.changes)
            assertEquals(ApplyResult.NoChange, app.exchange.apply(preview))
        }
        // The same plan content sent on the current base.
        val preview = app.preview(app.snapshotOn(first))
        assertFalse(preview.alreadyApplied)
        assertEquals(emptyList(), preview.changes)
        assertEquals(emptyList(), preview.keptLocal)
        assertEquals(ApplyResult.NoChange, app.exchange.apply(preview))
        assertEquals(1, app.revisionCount)
    }

    @Test
    fun `export and import round trip is lossless`() {
        val app = Installation()
        val first = app.importFixture()
        val exported = app.exchange.export(PLAN_ID)!!
        val fixture = json(resource(SNAPSHOT)).jsonObject
        val document = json(exported).jsonObject

        assertEquals(canonical(fixture.getValue("plan")), canonical(document.getValue("plan")))
        assertEquals(canonical(fixture.getValue("catalog")), canonical(document.getValue("catalog")))
        assertEquals(text(first.id), document.getValue("baseRevision"))

        // Importing the export where it came from changes nothing.
        val preview = app.preview(exported)
        assertEquals(emptyList(), preview.changes)
        assertEquals(ApplyResult.NoChange, app.exchange.apply(preview))
        assertEquals(1, app.revisionCount)

        // Importing it on a second installation reproduces the same state under the same revision id.
        val other = Installation()
        val copy = other.import(exported)
        assertEquals(first.state, copy.state)
        assertEquals(first.id, copy.id)
        assertEquals(canonical(json(exported)), canonical(json(other.exchange.export(PLAN_ID)!!)))
    }

    @Test
    fun `case 1 - moved, completed, changed externally`() {
        val app = Installation()
        val base = app.importFixture()
        val moved = app.edit("""[{"op":"set","entity":"session","id":"run-b","field":"localDate","value":"2027-01-13"}]""")
        val target = app.complete("run-b")
        assertEquals(4, target.session.steps[1].count)

        // The incoming plan still has Tuesday (it was written from the base) and sets five intervals.
        val preview = app.preview(app.snapshotOn(base, "/plan/sessions/$RUN_B/steps/1/count" to number(5)))
        assertTrue(preview.baseKnown)
        val change = preview.changes.single()
        assertEquals("step/run-b-main#count", change.id)
        assertEquals(ChangeClass.PROPOSED, change.cls)
        assertEquals(listOf(number(4), number(4), number(5)), listOf(change.base, change.local, change.incoming))
        assertEquals("2027-01-13", change.day)
        assertTrue(change.completedSession)
        assertEquals(listOf("session/run-b#localDate"), preview.keptLocal.map { it.id })

        val revision = app.applied(app.exchange.apply(preview))
        assertEquals(moved.id, revision.parentId)

        // Current plan: Wednesday with five.
        assertEquals("2027-01-13", app.session("run-b").localDate)
        assertEquals(5, app.session("run-b").steps[1].count)

        // The workout stays completed, scored against its pinned target of four.
        val balance = app.tracker.weeklyBalance(PLAN_ID, week2)
        val entry = balance.entries.single { it.sessionKey == "run-b" }
        assertEquals(BalanceStatus.COMPLETED, entry.status)
        assertEquals("2027-01-13", entry.localDate)
        assertEquals(4, entry.target.steps[1].count)
        assertEquals(5, entry.current?.steps?.get(1)?.count)
        assertTrue(entry.currentTargetDiffers)
        assertEquals("1 of 4 planned sessions", balance.summary)
    }

    @Test
    fun `case 2 - renamed key of a completed session`() {
        val app = Installation()
        val base = app.importFixture()
        app.complete("run-b")

        val preview = app.preview(app.snapshotOn(base, "/plan/sessions/$RUN_B/key" to text("lauf-b")))
        val archive = preview.change("session/run-b-archive")
        val create = preview.change("session/lauf-b+create")
        assertEquals(ChangeType.ARCHIVE, archive.type)
        assertEquals(ChangeClass.PROPOSED, archive.cls)
        assertTrue(archive.completedSession)
        assertEquals(ChangeType.CREATE, create.type)
        assertEquals(listOf("2027-01-12"), preview.days.map { it.day })

        val consequence = preview.consequences.single()
        assertEquals("run-b", consequence.archivedSession)
        assertEquals("lauf-b", consequence.createdSession)
        assertEquals("2027-01-12", consequence.day)
        assertTrue(consequence.archivedIsCompleted)
        assertTrue("new open session on 2027-01-12 next to the completed one" in consequence.message, consequence.message)
        assertTrue("import again with the original key 'run-b'" in consequence.message)
        assertEquals(consequence.message, archive.note)
        assertEquals(consequence.message, create.note)

        // The preview stores nothing, so the import can simply be cancelled.
        assertEquals(1, app.revisionCount)

        // Going ahead produces exactly what the note announced.
        app.applied(app.exchange.apply(preview))
        val balance = app.tracker.weeklyBalance(PLAN_ID, week2)
        assertEquals(
            listOf("lauf-b" to BalanceStatus.OPEN, "run-b" to BalanceStatus.COMPLETED),
            balance.entries.filter { it.localDate == "2027-01-12" }.map { it.sessionKey to it.status },
        )
        assertNull(balance.entries.single { it.sessionKey == "run-b" }.current)
        assertEquals("1 of 5 planned sessions", balance.summary)
    }

    @Test
    fun `case 3 - patch against an old but known base`() {
        val app = Installation()
        val base = app.importFixture()
        app.edit("""[{"op":"set","entity":"session","id":"run-b","field":"localDate","value":"2027-01-14"}]""")
        val document = app.patchOn(base, PATCH_STALE_BASE)

        val preview = app.preview(document)
        assertTrue(preview.baseKnown)
        assertFalse(preview.freshExportNeeded)
        assertEquals(setOf("session/run-b#localDate", "set/a2-squat#load"), preview.changes.map { it.id }.toSet())

        val conflict = preview.change("session/run-b#localDate")
        assertEquals(ChangeClass.CONFLICT, conflict.cls)
        assertEquals(listOf(text("2027-01-12"), text("2027-01-14"), text("2027-01-15")), listOf(conflict.base, conflict.local, conflict.incoming))
        val load = preview.change("set/a2-squat#load")
        assertEquals(ChangeClass.PROPOSED, load.cls)
        assertEquals("2027-01-11", load.day)

        // Nothing is preselected: without a choice nothing is stored.
        assertEquals(ApplyResult.Undecided(listOf("session/run-b#localDate")), app.exchange.apply(preview))
        assertEquals(2, app.revisionCount)

        app.applied(app.exchange.apply(preview, mapOf(conflict.id to Choice.LOCAL)))
        assertEquals("2027-01-14", app.session("run-b").localDate)
        assertEquals(Load(65.0, "kg"), app.session("strength-a2").sets.first().load)

        // The other choice, on a second installation in the same situation.
        val other = Installation()
        val otherBase = other.importFixture()
        other.edit("""[{"op":"set","entity":"session","id":"run-b","field":"localDate","value":"2027-01-14"}]""")
        other.import(other.patchOn(otherBase, PATCH_STALE_BASE), mapOf(conflict.id to Choice.INCOMING))
        assertEquals("2027-01-15", other.session("run-b").localDate)
    }

    @Test
    fun `patch against an unknown base leaves every change unconfirmed`() {
        val app = Installation()
        app.importFixture()
        app.edit("""[{"op":"set","entity":"session","id":"run-b","field":"localDate","value":"2027-01-14"}]""")
        val document = edited(resource(PATCH_STALE_BASE), "/baseRevision" to text("r7-0123456789ab"))

        val preview = app.preview(document)
        assertFalse(preview.baseKnown)
        assertTrue(preview.freshExportNeeded)
        assertEquals(setOf("session/run-b#localDate", "set/a2-squat#load"), preview.changes.map { it.id }.toSet())
        assertTrue(preview.changes.all { it.cls == ChangeClass.UNCONFIRMED })
        assertEquals(ApplyResult.Undecided(listOf("set/a2-squat#load", "session/run-b#localDate")), app.exchange.apply(preview))
        assertEquals(2, app.revisionCount)

        app.applied(app.exchange.apply(preview, mapOf("set/a2-squat#load" to Choice.INCOMING, "session/run-b#localDate" to Choice.LOCAL)))
        assertEquals("2027-01-14", app.session("run-b").localDate)
        assertEquals(Load(65.0, "kg"), app.session("strength-a2").sets.first().load)
    }

    @Test
    fun `snapshot with an empty base on an existing plan is treated as unknown base`() {
        val app = Installation()
        app.importFixture()
        val document = edited(resource(SNAPSHOT), "/plan/sessions/$RUN_B/title" to text("Intervals"), "/plan/sessions/7" to null)

        val preview = app.preview(document)
        assertTrue(preview.freshExportNeeded)
        assertEquals(
            mapOf("session/run-b#title" to ChangeType.SET_FIELD, "session/trail-test-archive" to ChangeType.ARCHIVE),
            preview.changes.associate { it.id to it.type },
        )
        assertTrue(preview.changes.all { it.cls == ChangeClass.UNCONFIRMED })
    }

    @Test
    fun `objects missing from a snapshot are proposed for archival`() {
        val app = Installation()
        val base = app.importFixture()
        val preview = app.preview(app.snapshotOn(base, "/plan/sessions/3" to null))

        val change = preview.changes.single()
        assertEquals("session/walk-a-archive", change.id)
        assertEquals(ChangeClass.PROPOSED, change.cls)
        assertEquals("2027-01-09", change.day)
        assertEquals(emptyList(), preview.consequences)

        // Declining the proposal keeps the session; then there is nothing to store.
        assertEquals(ApplyResult.NoChange, app.exchange.apply(preview, mapOf(change.id to Choice.LOCAL)))
        app.applied(app.exchange.apply(preview))
        assertFalse(EntityId(EntityKind.SESSION, "walk-a") in app.head.state)
        assertFalse(EntityId(EntityKind.STEP, "walk-a-main") in app.head.state)
    }

    @Test
    fun `removal against edit is a conflict, same change on both sides is merged`() {
        val app = Installation()
        val base = app.importFixture()
        app.edit(
            """[{"op":"set","entity":"step","id":"walk-a-main","field":"durationSeconds","value":3000},
                {"op":"set","entity":"session","id":"run-b","field":"title","value":"Intervals"}]""",
        )
        val preview = app.preview(app.snapshotOn(base, "/plan/sessions/$RUN_B/title" to text("Intervals"), "/plan/sessions/3" to null))

        assertEquals(ChangeClass.MERGED, preview.change("session/run-b#title").cls)
        val archive = preview.change("session/walk-a-archive")
        assertEquals(ChangeClass.CONFLICT, archive.cls)
        assertEquals(listOf(archive.id), preview.undecided.map { it.id })
        assertIs<ApplyResult.Undecided>(app.exchange.apply(preview))

        // Keeping the local side leaves nothing to store: a conflict is a decision, not an error.
        assertEquals(ApplyResult.NoChange, app.exchange.apply(preview, mapOf(archive.id to Choice.LOCAL)))
    }

    @Test
    fun `the documented patch example applies as a whole`() {
        val app = Installation()
        val base = app.importFixture()
        val preview = app.preview(app.patchOn(base, PATCH_EXAMPLE))
        assertEquals(
            setOf(
                "step/run-b-main#count", "session/strength-a2#window", "set/b2-hang+create", "set/b2-carry#order",
                "session/walk-b+create", "session/walk-a-archive",
            ),
            preview.changes.map { it.id }.toSet(),
        )
        assertTrue(preview.changes.all { it.cls == ChangeClass.PROPOSED })
        app.applied(app.exchange.apply(preview))

        assertEquals(listOf("b2-bench", "b2-hang", "b2-carry"), app.session("strength-b2").sets.map { it.key })
        assertNull(app.session("strength-a2").window)
        assertEquals(1800, app.session("walk-b").steps.single().durationSeconds)
        assertFalse(EntityId(EntityKind.SESSION, "walk-a") in app.head.state)
    }

    @Test
    fun `an applied document is recognised again after later local edits`() {
        val app = Installation()
        val base = app.importFixture()
        val patch = app.patchOn(base, PATCH_STALE_BASE)
        app.import(patch)
        app.edit("""[{"op":"set","entity":"session","id":"run-b","field":"localDate","value":"2027-01-13"}]""")
        assertEquals(3, app.revisionCount)

        for (document in listOf(patch, resource(SNAPSHOT))) {
            val preview = app.preview(document)
            assertTrue(preview.alreadyApplied)
            assertFalse(preview.freshExportNeeded)
            assertEquals(emptyList(), preview.changes)
            assertEquals(ApplyResult.NoChange, app.exchange.apply(preview))
        }
        assertEquals(3, app.revisionCount)
        assertEquals("2027-01-13", app.session("run-b").localDate)
    }

    @Test
    fun `an applied revision can be reverted and imported again`() {
        val app = Installation()
        val base = app.importFixture()
        val patch = app.patchOn(base, PATCH_STALE_BASE)
        val imported = app.import(patch)
        assertEquals("2027-01-15", app.session("run-b").localDate)

        val reverted = app.applied(app.exchange.revertHead(PLAN_ID))
        assertEquals(RevisionSource.REVERT, reverted.source)
        assertEquals(imported.id, reverted.parentId)
        assertEquals(base.state, reverted.state)
        assertEquals(3, reverted.number)
        assertEquals("2027-01-12", app.session("run-b").localDate)
        // History is kept: the reverted revision is still there.
        assertEquals(listOf(base.id, imported.id, reverted.id), app.repository.revisions(PLAN_ID).map { it.id })

        val again = app.preview(patch)
        assertFalse(again.alreadyApplied)
        assertEquals(2, again.changes.size)
        app.applied(app.exchange.apply(again))
        assertEquals("2027-01-15", app.session("run-b").localDate)
    }

    @Test
    fun `apply stores all or nothing`() {
        val app = Installation()
        val base = app.importFixture()

        // The plan moved on between preview and apply.
        val preview = app.preview(app.patchOn(base, PATCH_STALE_BASE))
        app.edit("""[{"op":"set","entity":"session","id":"walk-a","field":"title","value":"Walk"}]""")
        assertEquals(ApplyResult.Stale, app.exchange.apply(preview))
        assertEquals(2, app.revisionCount)

        // A combination of choices that leaves an invalid plan: the new date without the new window.
        val head = app.head
        val inside = app.preview(
            app.snapshotOn(
                head, "/plan/sessions/3/title" to text("Walk"),
                "/plan/sessions/$RUN_B/localDate" to text("2027-01-18"),
                "/plan/sessions/$RUN_B/window" to json("""{"earliest":"2027-01-18","latest":"2027-01-20"}"""),
            ),
        )
        val result = app.exchange.apply(inside, mapOf("session/run-b#window" to Choice.LOCAL))
        val errors = assertIs<ApplyResult.Invalid>(result).errors
        assertSingleError(errors, ErrorCode.IMPOSSIBLE_WINDOW, "/plan/sessions/$RUN_B/localDate")
        assertEquals(2, app.revisionCount)
        assertEquals("2027-01-12", app.session("run-b").localDate)
    }

    @Test
    fun `the pinned target carries full content and survives later changes`() {
        val app = Installation()
        app.importFixture()
        val target = app.complete("strength-a2")

        assertEquals("strength-a2", target.sessionKey)
        assertEquals(app.repository.internalId(PLAN_ID, EntityId(EntityKind.SESSION, "strength-a2")), target.sessionInternalId)
        assertEquals(app.head.id, target.planRevision)
        assertEquals("2027-01-11" to "Europe/Berlin", target.localDate to target.timeZone)
        assertEquals(Load(62.5, "kg"), target.session.sets.first().load)
        assertEquals(35, target.session.sets.last().durationSeconds)
        // The session has no goals of its own, so the plan's goal applies, in full text.
        assertEquals(listOf(NamedRef("local:trail-event-2027", "Finish the long trail event in autumn 2027")), target.goals)
        assertEquals(listOf("Maximum strength", "Pulling strength", "Grip"), target.abilities.map { it.text })
        assertEquals(listOf("Squat", "Weighted pull-up", "Dead hang"), target.exercises.map { it.text })

        app.edit(
            """[{"op":"set","entity":"set","id":"a2-squat","field":"load","value":{"value":70,"unit":"kg"}},
                {"op":"set","entity":"session","id":"strength-a2","field":"window","value":null},
                {"op":"set","entity":"session","id":"strength-a2","field":"localDate","value":"2027-01-19"}]""",
        )
        val stored = app.repository.completions(PLAN_ID).single().target
        assertEquals(target, stored)

        // Moved to another week after completion: it still counts where it was done and is not open anywhere.
        val done = app.tracker.weeklyBalance(PLAN_ID, week2)
        assertEquals(BalanceStatus.COMPLETED, done.entries.single { it.sessionKey == "strength-a2" }.status)
        assertEquals(Load(62.5, "kg"), done.entries.single { it.sessionKey == "strength-a2" }.target.sets.first().load)
        assertEquals(emptyList(), app.tracker.weeklyBalance(PLAN_ID, week2.plusDays(7)).entries)

        val open = done.entries.single { it.sessionKey == "run-b" }
        assertEquals(BalanceStatus.OPEN, open.status)
        assertEquals(open.target, open.current)
    }
}

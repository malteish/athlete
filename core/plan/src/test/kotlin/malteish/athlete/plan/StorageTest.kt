package malteish.athlete.plan

import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Test

/**
 * Plans as the app keeps them in its database, and the MVP acceptance path of spec 11 on that storage: an exported
 * plan is moved locally, sessions are done, the plan is changed outside and imported again, and after a restore onto
 * a fresh installation the pinned targets, the revisions and a second import against the old base still work.
 */
class StorageTest {
    private val catalog: Catalog = catalogFromJson(json(resource(SNAPSHOT)).jsonObject.getValue("catalog"))

    /** Everything a database would hold, in stored (text) form. */
    private data class Stored(
        val revisions: List<List<Any?>>,
        val keys: Map<Pair<String, EntityId>, String>,
        val applied: Set<Pair<String, String>>,
        val links: List<String>,
    )

    private class App(val stored: Stored, val catalog: Catalog) {
        var now = 1_800_000_000_000L

        fun repository(): SnapshotPlanRepository {
            val revisions = stored.revisions.map { r ->
                Revision(
                    r[0] as String, r[1] as Int, r[2] as String, r[3] as String?, planStateFromStoredJson(r[4] as String),
                    RevisionSource.valueOf(r[5] as String), r[6] as String?, r[7] as Long,
                )
            }
            val completions = stored.links.map(::targetVersionFromJson).map { Completion(it.planId, it.sessionInternalId, it, 0) }
            return SnapshotPlanRepository(revisions, stored.keys, stored.applied, completions)
        }

        /** Runs [block] on freshly loaded data and writes back what it committed, as the app's store does. */
        fun <T> transaction(block: (PlanExchange, PlanTracker, SnapshotPlanRepository) -> T): Pair<App, T> {
            val repo = repository()
            val result = block(PlanExchange(repo, { catalog }, { now++ }), PlanTracker(repo, { catalog }, { now++ }), repo)
            var s = stored
            for (c in repo.commits) {
                val r = c.revision
                s = s.copy(
                    revisions = s.revisions + listOf(listOf(r.id, r.number, r.planId, r.parentId, r.state.toStoredJson(), r.source.name, r.documentIdentity, r.createdAtUtcMs)),
                    keys = s.keys + c.newKeys.mapKeys { r.planId to it.key },
                    applied = (s.applied - setOfNotNull(c.forgetDocument?.let { r.planId to it })) + setOfNotNull(r.documentIdentity?.let { r.planId to it }),
                )
            }
            return App(s, catalog).also { it.now = now } to result
        }

        fun link(target: TargetVersion) = App(stored.copy(links = stored.links + target.toJson()), catalog).also { it.now = now }
    }

    @Test
    fun storedStateReadsBackWithTheSameChecksum() {
        val installation = Installation()
        val head = installation.importFixture()
        val text = head.state.toStoredJson()
        val back = planStateFromStoredJson(text)
        assertEquals(head.state, back)
        assertEquals(head.id, Revision.idFor(head.number, back))
    }

    @Test
    fun pinnedTargetReadsBackUnchanged() {
        val installation = Installation()
        installation.importFixture()
        val target = installation.complete("run-b")
        assertEquals(target, targetVersionFromJson(target.toJson()))
    }

    private fun preview(exchange: PlanExchange, document: String): ImportPreview =
        (exchange.preview(document) as? PreviewResult.Ready)?.preview ?: error("rejected: $document")

    @Test
    fun mvpAcceptancePathSurvivesARestore() {
        var app = App(Stored(emptyList(), emptyMap(), emptySet(), emptyList()), catalog)

        // A plan is imported and exported.
        val (a1, first) = app.transaction { ex, _, _ -> ex.apply(preview(ex, resource(SNAPSHOT))) }
        app = a1
        val base = assertIs<ApplyResult.Applied>(first).revision
        val (a2, exported) = app.transaction { ex, _, _ -> ex.export(PLAN_ID)!! }
        app = a2
        assertTrue(exported.contains(base.id))

        // Locally moved: run-b from Tuesday to Wednesday.
        val (a3, moved) = app.transaction { ex, _, repo ->
            val op = assertIs<EditResult.Ok>(PlanEdits.move(repo.head(PLAN_ID)!!.state, "run-b", LocalDate.parse("2027-01-13")))
            ex.editLocally(PLAN_ID, op.operations.toString())
        }
        app = a3
        assertIs<ApplyResult.Applied>(moved)

        // A strength and a walk-run session are started from the plan: their targets are pinned.
        val (a4, pins) = app.transaction { _, tracker, _ -> listOf(tracker.pin(PLAN_ID, "strength-a2")!!, tracker.pin(PLAN_ID, "run-b")!!) }
        app = pins.fold(a4) { acc, t -> acc.link(t) }
        assertEquals("2027-01-13", pins[1].localDate)

        // The plan is changed outside, against the exported base: five intervals instead of four.
        val incoming = edited(resource(PATCH_EXAMPLE), "/baseRevision" to text(base.id))
        val (a5, imported) = app.transaction { ex, _, _ ->
            val p = preview(ex, incoming)
            ex.apply(p, p.undecided.associate { it.id to Choice.INCOMING })
        }
        app = a5
        assertIs<ApplyResult.Applied>(imported)

        fun balance(app: App) = app.transaction { _, tracker, repo ->
            Triple(tracker.weeklyBalance(PLAN_ID, LocalDate.parse("2027-01-11")), repo.head(PLAN_ID)!!.state.toSession(EntityId(EntityKind.SESSION, "run-b")), repo.revisions(PLAN_ID).size)
        }.second

        val (week, current, revisionCount) = balance(app)
        assertEquals("2027-01-13", current.localDate, "the local move is kept")
        assertEquals(5, current.steps.single { it.type == StepType.REPEAT }.count, "the external change is taken over")
        val runB = week.entries.single { it.sessionKey == "run-b" }
        assertEquals(BalanceStatus.COMPLETED, runB.status)
        assertEquals(4, runB.target.steps.single { it.type == StepType.REPEAT }.count, "scored against its pinned target")
        assertTrue(runB.currentTargetDiffers)

        // Restore onto a fresh installation: only the stored text survives.
        val restored = App(app.stored.copy(), catalog)
        val (restoredWeek, restoredCurrent, restoredCount) = balance(restored)
        assertEquals(week, restoredWeek)
        assertEquals(current, restoredCurrent)
        assertEquals(revisionCount, restoredCount)

        // The same document again changes nothing; another change against the old base is still recognised.
        val (_, again) = restored.transaction { ex, _, _ -> ex.apply(preview(ex, incoming)) }
        assertEquals(ApplyResult.NoChange, again)
        val laterChange = edited(resource(PATCH_EXAMPLE), "/baseRevision" to text(base.id), "/operations/0/value" to JsonPrimitive(6))
        val (_, later) = restored.transaction { ex, _, _ -> preview(ex, laterChange) }
        assertTrue(later.baseKnown, "the old base is known after the restore")
        val count = later.change("step/run-b-main#count")
        assertEquals(ChangeClass.CONFLICT, count.cls, "local 5 (from the first import) against incoming 6, base 4")
    }

    @Test
    fun createAndCopyPlansInTheApp() {
        val installation = Installation()
        val created = installation.exchange.create("spring", "Spring", "Europe/Berlin")
        assertIs<ApplyResult.Applied>(created)
        assertEquals(RevisionSource.LOCAL, created.revision.source)
        assertIs<ApplyResult.Invalid>(installation.exchange.create("spring", "Again", "Europe/Berlin"))
        assertIs<ApplyResult.Invalid>(installation.exchange.create("Not A Key", "X", "Europe/Berlin"))
        assertIs<ApplyResult.Invalid>(installation.exchange.create("other", "X", "Mars/Olympus"))

        installation.importFixture()
        val copy = assertIs<ApplyResult.Applied>(installation.exchange.copy(PLAN_ID, "winter-b", "Winter block B")).revision
        assertEquals("Winter block B", copy.state.toPlan().name)
        assertEquals(installation.head.state.sessions().map { it.key }, copy.state.sessions().map { it.key })
    }
}

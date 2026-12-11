package malteish.athlete.plan

import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class LocalEditsTest {
    private val installation = Installation().apply { importFixture() }
    private val state get() = installation.head.state

    private fun apply(result: EditResult): Revision = installation.edit(assertIs<EditResult.Ok>(result).operations.toString())

    private fun id(key: String) = EntityId(EntityKind.SESSION, key)

    @Test
    fun moveInsideTheWindowKeepsTheWindow() {
        apply(PlanEdits.move(state, "run-b", LocalDate.parse("2027-01-14")))
        val s = installation.session("run-b")
        assertEquals("2027-01-14", s.localDate)
        assertEquals(DateWindow("2027-01-11", "2027-01-15"), s.window)
    }

    @Test
    fun moveBeyondTheWindowWidensItInTheSameStep() {
        val before = installation.revisionCount
        apply(PlanEdits.move(state, "run-b", LocalDate.parse("2027-01-17")))
        assertEquals(before + 1, installation.revisionCount, "one revision for the move and the window")
        assertEquals(DateWindow("2027-01-11", "2027-01-17"), installation.session("run-b").window)
    }

    @Test
    fun fixedDateDoesNotMove() {
        assertEquals(EditResult.Refused(PlanEdits.REFUSED_FIXED_DATE), PlanEdits.move(state, "trail-test", LocalDate.parse("2027-01-17")))
        assertEquals(EditResult.Refused(PlanEdits.REFUSED_UNKNOWN), PlanEdits.move(state, "nope", LocalDate.parse("2027-01-17")))
    }

    @Test
    fun swapExchangesDates() {
        apply(PlanEdits.swap(state, "strength-a2", "run-b"))
        assertEquals("2027-01-12", installation.session("strength-a2").localDate)
        assertEquals("2027-01-11", installation.session("run-b").localDate)
    }

    @Test
    fun revertTakesAnEditBack() {
        val original = state
        apply(PlanEdits.move(state, "run-b", LocalDate.parse("2027-01-14")))
        installation.applied(installation.exchange.revertHead(PLAN_ID))
        assertEquals(original, state)
        assertEquals(RevisionSource.REVERT, installation.head.source)
    }

    @Test
    fun replaceKeepsKeysAndInternalIds() {
        val internal = installation.repository.internalId(PLAN_ID, id("run-b"))
        val stepInternal = installation.repository.internalId(PLAN_ID, EntityId(EntityKind.STEP, "run-b-main"))
        val s = installation.session("run-b")
        val updated = s.copy(
            title = "Walk-run, longer",
            steps = s.steps.map { if (it.type == StepType.REPEAT) it.copy(count = 6) else it },
        )
        apply(PlanEdits.replaceSession(state, updated))
        assertEquals(updated, installation.session("run-b"))
        assertEquals(internal, installation.repository.internalId(PLAN_ID, id("run-b")))
        assertEquals(stepInternal, installation.repository.internalId(PLAN_ID, EntityId(EntityKind.STEP, "run-b-main")))
    }

    @Test
    fun replaceGivesTheSameStateAsSettingTheField() {
        val viaSet = Installation().apply { importFixture() }
        viaSet.edit("""[{"op":"set","entity":"step","id":"run-b-main","field":"count","value":6}]""")
        val s = installation.session("run-b")
        apply(PlanEdits.replaceSession(state, s.copy(steps = s.steps.map { if (it.type == StepType.REPEAT) it.copy(count = 6) else it })))
        assertEquals(viaSet.head.state, state)
        assertEquals(viaSet.head.id, installation.head.id)
    }

    @Test
    fun copyGetsNewKeysForEverythingNested() {
        apply(PlanEdits.copySession(state, "run-b", LocalDate.parse("2027-01-20")))
        val copy = state.sessions().single { it.key == "run-b-2" }
        assertEquals("2027-01-20", copy.localDate)
        assertNull(copy.window)
        assertEquals(listOf("run-b-warm-up-2", "run-b-main-2", "run-b-cool-down-2"), copy.steps.map { it.key })
        assertEquals(listOf("run-b-run-2", "run-b-walk-2"), copy.steps[1].steps.map { it.key })
        assertNotEquals(installation.repository.internalId(PLAN_ID, id("run-b")), installation.repository.internalId(PLAN_ID, id("run-b-2")))
    }

    @Test
    fun addAndRemoveSessions() {
        val session = Session(
            key = PlanEdits.uniqueKey("Easy Walk", state.entities.keys.map { it.key }.toSet()), title = "Easy walk",
            kind = SessionKind.ENDURANCE, sport = "walk", localDate = "2027-01-18",
            steps = listOf(Step("easy-walk-main", StepType.INTERVAL, movement = "walk", durationSeconds = 1800)),
        )
        assertEquals("easy-walk", session.key)
        apply(PlanEdits.addSession(state, session))
        assertEquals(session, installation.session("easy-walk"))
        assertEquals(EditResult.Refused(PlanEdits.REFUSED_KEY_TAKEN), PlanEdits.addSession(state, session))
        apply(PlanEdits.removeSession(state, "easy-walk"))
        assertTrue(id("easy-walk") !in state)
    }

    @Test
    fun strengthSessionWithDecimalLoadIsEditable() {
        val s = installation.session("strength-a2")
        val updated = s.copy(sets = s.sets.map { if (it.key == "a2-squat") it.copy(load = Load(63.75, "kg")) else it })
        apply(PlanEdits.replaceSession(state, updated))
        assertEquals(63.75, installation.session("strength-a2").sets.first().load?.value)
    }

    @Test
    fun phasesAndWeeks() {
        installation.edit(PlanEdits.putPhase(state, Phase("build", "Build", objective = "More running")).toString())
        assertEquals(listOf("base", "build"), installation.head.state.toPlan().phases.map { it.key })
        installation.edit(PlanEdits.putWeek(state, Week("w03", "2027-01-18", WeekType.RECOVERY, phase = "build", targets = mapOf("sessions" to 3.0))).toString())
        assertEquals(WeekType.RECOVERY, installation.head.state.toPlan().weeks.last().type)
        installation.edit(PlanEdits.putPhase(state, Phase("base", "Base (renamed)", minWeeks = 2, maxWeeks = 6)).toString())
        assertEquals(listOf("Base (renamed)", "Build"), installation.head.state.toPlan().phases.map { it.name })
        apply(PlanEdits.removePhase(state, "build"))
        assertNull(installation.head.state.toPlan().weeks.last().phase)
        apply(PlanEdits.removeWeek(state, "w03"))
        assertEquals(2, installation.head.state.toPlan().weeks.size)
    }

    @Test
    fun keysFromText() {
        assertEquals("grosse-runde", PlanEdits.keyFrom("Große Runde!"))
        assertEquals("item", PlanEdits.keyFrom("!!!"))
        assertEquals("a-3", PlanEdits.uniqueKey("A", setOf("a", "a-2")))
    }
}

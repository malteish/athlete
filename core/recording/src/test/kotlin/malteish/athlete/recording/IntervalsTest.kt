package malteish.athlete.recording

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IntervalsTest {
    private val program = IntervalProgram.walkRun(
        warmUpSeconds = 300, repeats = 3, first = Movement.RUN, firstSeconds = 60,
        second = Movement.WALK, secondSeconds = 90, coolDownSeconds = 120,
    )

    @Test
    fun unrollsRepeatsWithRounds() {
        assertEquals(1 + 3 * 2 + 1, program.steps.size)
        assertEquals((300 + 3 * 150 + 120) * 1000L, program.totalMs)
        val second = program.steps[3]
        assertEquals(Movement.RUN, second.movement)
        assertEquals(2, second.round)
        assertEquals(3, second.rounds)
        assertEquals(450_000L, second.startMs)
        assertEquals(0, program.steps[0].rounds)
    }

    @Test
    fun positionAtBoundaries() {
        val p0 = program.positionAt(0)
        assertEquals(0, p0.current!!.index)
        assertEquals(300_000, p0.remainingMs)
        val p1 = program.positionAt(300_000)
        assertEquals(1, p1.current!!.index)
        assertEquals(Movement.WALK, p1.next!!.movement)
        val end = program.positionAt(program.totalMs)
        assertTrue(end.finished)
        assertNull(end.next)
        assertEquals(0, program.positionAt(-5).current!!.index)
    }

    @Test
    fun encodeDecodeRoundTrip() {
        val text = program.encode()
        assertEquals("walk 300; 3x(run 60; walk 90); walk 120", text)
        assertEquals(program, IntervalProgram.decode(text))
        val nested = IntervalProgram.decode("2x(run 30; 3x(walk 10; rest 5)); other 1")
        assertEquals(2 * (1 + 3 * 2) + 1, nested.steps.size)
        assertEquals(nested, IntervalProgram.decode(nested.encode()))
    }

    @Test
    fun decodeRejectsGarbage() {
        listOf("", "swim 10", "walk", "walk 0", "3x(walk 10", "walk 10;", "0x(walk 1)", "walk 10 run 5", "101x(walk 1)")
            .forEach { bad -> assertFailsWith<IllegalArgumentException>(bad) { IntervalProgram.decode(bad) } }
    }

    @Test
    fun movementTotalsSplitRunAndWalk() {
        val totals = program.movementTotals(300_000 + 150_000 + 30_000)
        assertEquals(60_000L + 30_000L, totals[Movement.RUN])
        assertEquals(300_000L + 90_000L, totals[Movement.WALK])
        val all = program.movementTotals(program.totalMs + 99_000)
        assertEquals(180_000L, all[Movement.RUN])
    }

    @Test
    fun cuesFireOnceInOrder() {
        val t = CueTracker(program)
        val first = t.start(0)
        assertEquals(0, (first.single() as Cue.StepStarted).step.index)
        assertEquals(emptyList(), t.update(1_000))
        val warn = t.update(297_500)
        assertEquals(3, (warn.single() as Cue.EndingSoon).secondsLeft)
        assertEquals(emptyList(), t.update(298_000))
        val next = t.update(300_000).single() as Cue.StepStarted
        assertEquals(Movement.RUN, next.step.movement)
        assertEquals(1, next.step.round)
        assertEquals(0, next.skipped)
    }

    @Test
    fun lateTickAnnouncesOnlyNewestStep() {
        val t = CueTracker(program)
        t.start(0)
        val cues = t.update(450_000 + 10_000)
        val started = cues.first() as Cue.StepStarted
        assertEquals(3, started.step.index)
        assertEquals(2, started.skipped)
    }

    @Test
    fun pausedTimeProducesNoCues() {
        val t = CueTracker(program)
        t.start(0)
        // A pause: active time stays the same over many ticks.
        repeat(100) { assertEquals(emptyList(), t.update(120_000)) }
    }

    @Test
    fun continuedSessionResumesAtSameStep() {
        val t = CueTracker(program)
        val cues = t.start(310_000)
        val resumed = cues.single() as Cue.Resumed
        assertEquals(1, resumed.position.current!!.index)
        assertEquals(50_000, resumed.position.remainingMs)
        assertEquals(emptyList(), t.update(311_000))
    }

    @Test
    fun finishesOnce() {
        val t = CueTracker(program)
        t.start(0)
        assertEquals(listOf<Cue>(Cue.Finished), t.update(program.totalMs))
        assertEquals(emptyList(), t.update(program.totalMs + 60_000))
        assertNull(t.msUntilNextCue(program.totalMs + 1))
    }

    @Test
    fun sleepUntilWarningThenStepEnd() {
        val t = CueTracker(program)
        t.start(0)
        assertEquals(297_000, t.msUntilNextCue(0))
        t.update(297_000)
        assertEquals(3_000, t.msUntilNextCue(297_000))
    }

    @Test
    fun shortStepsGetNoWarning() {
        val p = IntervalProgram.decode("run 2; walk 2")
        val t = CueTracker(p)
        t.start(0)
        assertEquals(emptyList(), t.update(1_000))
    }
}

package malteish.athlete.recording

import java.time.LocalDate
import kotlin.test.assertEquals
import org.junit.Test

class VolumesTest {
    private val walkRun = IntervalProgram(
        listOf(
            ProgramNode.Step(Movement.WALK, 300),
            ProgramNode.Repeat(4, listOf(ProgramNode.Step(Movement.RUN, 60), ProgramNode.Step(Movement.WALK, 120))),
            ProgramNode.Step(Movement.REST, 60),
        ),
    )

    @Test
    fun aRunMinuteCountsAsRunAndAerobic() {
        assertEquals(ActiveTime(600_000, 0, 600_000), Volumes.activeTime(Sport.RUNNING, null, 600_000))
        assertEquals(ActiveTime(0, 600_000, 600_000), Volumes.activeTime(Sport.WALKING, null, 600_000))
        assertEquals(ActiveTime(0, 0, 600_000), Volumes.activeTime(Sport.CYCLING, null, 600_000))
    }

    @Test
    fun programStepsDecideTheSplitAndRestIsNotAerobic() {
        // Whole program (1080 s) plus 420 s more, counted by sport.
        val t = Volumes.activeTime(Sport.RUNNING, walkRun, 1_500_000)
        assertEquals(240_000L + 420_000, t.runMs)
        assertEquals(300_000L + 480_000, t.walkMs)
        assertEquals(1_500_000L - 60_000, t.aerobicMs)
        // Stopped during the second run step.
        val partial = Volumes.activeTime(Sport.RUNNING, walkRun, 300_000 + 180_000 + 30_000)
        assertEquals(ActiveTime(90_000, 420_000, 510_000), partial)
    }

    @Test
    fun weeksStartOnMondayAndEmptyWeeksStayVisible() {
        val items = listOf(
            Volumes.Item(LocalDate.parse("2027-01-04"), ActiveTime(1, 2, 3)),
            Volumes.Item(LocalDate.parse("2027-01-10"), ActiveTime(10, 20, 30)),
            Volumes.Item(LocalDate.parse("2027-01-19"), ActiveTime(100, 200, 300)),
        )
        val weeks = Volumes.weekly(items)
        assertEquals(listOf("2027-01-04", "2027-01-11", "2027-01-18"), weeks.map { it.weekStart.toString() })
        assertEquals(ActiveTime(11, 22, 33), weeks[0].time)
        assertEquals(2, weeks[0].sessions)
        assertEquals(0, weeks[1].sessions)
        assertEquals(emptyList(), Volumes.weekly(emptyList()))
        assertEquals(2, Volumes.weekly(emptyList(), LocalDate.parse("2027-01-04"), LocalDate.parse("2027-01-11")).size)
    }
}

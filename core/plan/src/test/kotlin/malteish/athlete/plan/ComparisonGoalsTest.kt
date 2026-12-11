package malteish.athlete.plan

import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

class ComparisonGoalsTest {
    private val installation = Installation().apply { importFixture() }

    @Test
    fun plannedMovementTimeMultipliesRepeats() {
        // run-b: 300 s walk, 4 × (90 s run, 120 s walk), 300 s walk.
        val planned = Compare.plannedMovementSeconds(installation.session("run-b").steps)
        assertEquals(mapOf("walk" to 300L + 4 * 120 + 300, "run" to 4 * 90L), planned)
    }

    @Test
    fun enduranceComparisonPutsPlannedNextToActual() {
        val target = installation.session("run-b")
        val c = Compare.endurance(target, ActualEndurance(1500, mapOf("walk" to 1100L, "run" to 360L, "rest" to 40L), 3100.0))
        val byKey = c.lines.associateBy { it.subject to it.quantity }
        assertEquals(1080.0, byKey.getValue("walk" to "seconds").planned)
        assertEquals(1100.0, byKey.getValue("walk" to "seconds").actual)
        assertEquals(null, byKey.getValue("rest" to "seconds").planned)
        assertEquals(1440.0, byKey.getValue("total" to "seconds").planned)
        assertEquals(1500.0, byKey.getValue("total" to "seconds").actual)
        assertEquals(3100.0, byKey.getValue("total" to "distanceMeters").actual)
        // Open session: planned only.
        assertTrue(Compare.endurance(target, null).lines.all { it.actual == null })
    }

    @Test
    fun strengthComparisonCountsSetsAndListsExtras() {
        val target = installation.session("strength-a2")
        val actual = ActualStrength(
            listOf(
                ActualSet("wger:squat", reps = 5, load = 62.5, loadUnit = "kg"),
                ActualSet("wger:squat", reps = 4, load = 62.5, loadUnit = "kg"),
                ActualSet("local:dead-hang", durationSeconds = 40),
                ActualSet("wger:bench-press", reps = 8, load = 40.0, loadUnit = "kg"),
            ),
        )
        val c = Compare.strength(target, actual)
        val byKey = c.lines.associateBy { it.subject to it.quantity }
        assertEquals(3.0, byKey.getValue("wger:squat" to "sets").planned)
        assertEquals(2.0, byKey.getValue("wger:squat" to "sets").actual)
        assertEquals(4.5, byKey.getValue("wger:squat" to "reps").actual)
        assertEquals(62.5, byKey.getValue("wger:squat" to "load").planned)
        assertEquals(0.0, byKey.getValue("local:weighted-pull-up" to "sets").actual)
        assertEquals(35.0, byKey.getValue("local:dead-hang" to "durationSeconds").planned)
        assertEquals(listOf("wger:bench-press"), c.extraExercises)
    }

    @Test
    fun plannedPoundsAreComparedInKilograms() {
        val base = installation.session("strength-a2")
        val target = base.copy(sets = base.sets.map { if (it.exercise == "wger:squat") it.copy(load = Load(100.0, "lb")) else it })
        val c = Compare.strength(target, ActualStrength(listOf(ActualSet("wger:squat", reps = 5, load = 45.0, loadUnit = "kg"))))
        val load = c.lines.single { it.subject == "wger:squat" && it.quantity == "load" }
        assertEquals("kg", load.unit)
        assertEquals(45.359237, load.planned!!, 1e-9)
        assertEquals(45.0, load.actual)
    }

    private fun goal(type: GoalType, target: Double?, direction: Direction = Direction.AT_LEAST) = Goal(
        "g", "Goal", type, "sessions per week", "sessions", direction, target,
        LocalDate.parse("2027-01-04"), LocalDate.parse("2027-01-31"),
    )

    @Test
    fun processGoalTellsWeeksWithoutEntriesFromWeeksBelowTarget() {
        val dates = listOf("2027-01-04", "2027-01-06", "2027-01-08", "2027-01-12", "2027-01-27").map(LocalDate::parse)
        val p = GoalProgress.process(goal(GoalType.PROCESS, 3.0), dates, LocalDate.parse("2027-02-10"))
        assertEquals(listOf(WeekState.REACHED, WeekState.NOT_REACHED, WeekState.NO_ENTRIES, WeekState.NOT_REACHED), p.weeks.map { it.state })
        assertEquals(1, p.reached)
        assertEquals(0.75, p.coverage)
        assertEquals(LocalDate.parse("2027-01-31"), p.until)
        // Before the window ends only weeks up to today count.
        assertEquals(2, GoalProgress.process(goal(GoalType.PROCESS, 3.0), dates, LocalDate.parse("2027-01-12")).weeks.size)
    }

    @Test
    fun performanceGoalBestFollowsTheDirection() {
        val entries = listOf(
            GoalEntry("1", LocalDate.parse("2027-01-05"), 60.0),
            GoalEntry("2", LocalDate.parse("2027-01-12"), 75.0),
            GoalEntry("3", LocalDate.parse("2027-03-01"), 90.0),
        )
        assertEquals("2", GoalProgress.best(goal(GoalType.PERFORMANCE, 80.0), entries)?.id, "outside the window does not count")
        assertEquals("1", GoalProgress.best(goal(GoalType.PERFORMANCE, 50.0, Direction.AT_MOST), entries)?.id)
        assertTrue(GoalProgress.meets(goal(GoalType.PERFORMANCE, 50.0, Direction.AT_MOST), 50.0))
    }

    @Test
    fun csvStatesUnitsTimeBaseFilterAndGaps() {
        val table = DataTable(
            "weekly-volumes",
            listOf(TableColumn("week"), TableColumn("run", "min"), TableColumn("note")),
            listOf(listOf("2027-01-04", "12.5", null), listOf("2027-01-11", null, "no entries, \"none\"")),
            timeBase = "week starting Monday, local date", filter = "all sessions", gaps = "a week without entries has an empty value",
        )
        val csv = TableCsv.write(table)
        val lines = csv.lines()
        assertEquals("# format: athlete-table-csv/1", lines[0])
        assertTrue(lines.any { it == "# time base: week starting Monday, local date" })
        val header = lines.indexOf("week,run [min],note")
        assertEquals("2027-01-04,12.5,", lines[header + 1])
        assertEquals("2027-01-11,,\"no entries, \"\"none\"\"\"", lines[header + 2])
        assertEquals(listOf(listOf("2027-01-11", null, "no entries, \"none\"")), table.select(listOf(1)).rows)
        assertEquals("0.1", TableCsv.number(0.1 + 0.2 - 0.2))
        assertEquals("3", TableCsv.number(3.0))
        assertEquals(null, TableCsv.number(Double.NaN))
    }

    @Test
    fun csvCellsCannotStartAFormula() {
        val table = DataTable(
            "t", listOf(TableColumn("=title"), TableColumn("value")),
            listOf(listOf("=HYPERLINK(\"x\")", "-1.5"), listOf("+1 extra", "@SUM(A1)"), listOf("-run", "-3")),
            timeBase = "-", filter = "-", gaps = "-",
        )
        val lines = TableCsv.write(table).lines().dropWhile { it.startsWith("#") }
        assertEquals("'=title,value", lines[0])
        assertEquals("\"'=HYPERLINK(\"\"x\"\")\",-1.5", lines[1])
        assertEquals("'+1 extra,'@SUM(A1)", lines[2])
        assertEquals("'-run,-3", lines[3])
    }

    @Test
    fun evaluationExportLeavesOutWhatIsNotChosen() {
        val target = installation.session("run-b")
        val activity = EvalActivity(
            id = "a", kind = "endurance", localDate = LocalDate.parse("2027-01-13"), timeZone = "Europe/Berlin", startUtcMs = 1,
            sport = "RUNNING", outdoor = true, activeSeconds = 1500, distanceMeters = 3100.25, note = "calf tight",
            startLatitude = 52.5, startLongitude = 13.4,
            planned = EvalPlanned("winter-a", "run-b", "r2-abc", target.title, target.localDate, Compare.endurance(target, ActualEndurance(1500, mapOf("run" to 360L), null))),
        )
        val outside = activity.copy(id = "b", localDate = LocalDate.parse("2027-02-01"))
        val defaults = EvaluationOptions(LocalDate.parse("2027-01-11"), LocalDate.parse("2027-01-17"))
        val doc = Json.parseToJsonElement(Evaluation.write(defaults, listOf(activity, outside), emptyList(), emptyList(), 0)).jsonObject
        assertEquals("athlete-evaluation/1", doc.getValue("format").jsonPrimitive.content)
        val a = doc.getValue("activities").jsonArray.single().jsonObject
        assertEquals("calf tight", a.getValue("note").jsonPrimitive.content)
        assertEquals("3100.3", a.getValue("distanceMeters").jsonPrimitive.content)
        assertTrue("start" !in a, "location is left out by default")
        assertTrue("planned" in a)

        val noNotes = Json.parseToJsonElement(
            Evaluation.write(defaults.copy(notes = false, location = true, planVsActual = false), listOf(activity), emptyList(), emptyList(), 0),
        ).jsonObject.getValue("activities").jsonArray.single().jsonObject
        assertTrue("note" !in noNotes)
        assertTrue("planned" !in noNotes)
        assertEquals("52.5", noNotes.getValue("start").jsonObject.getValue("latitude").jsonPrimitive.content)
    }

    @Test
    fun savingATickedMilestoneAgainKeepsWhenItWasTicked() {
        assertEquals(1_000L, milestoneDoneUtcMs(done = true, storedUtcMs = 1_000L, nowUtcMs = 5_000L))
        assertEquals(5_000L, milestoneDoneUtcMs(done = true, storedUtcMs = null, nowUtcMs = 5_000L))
        assertEquals(null, milestoneDoneUtcMs(done = false, storedUtcMs = 1_000L, nowUtcMs = 5_000L))
    }
}

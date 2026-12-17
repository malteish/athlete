package malteish.athlete.data

import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import malteish.athlete.plan.MeasurementProfile
import malteish.athlete.strength.Catalogue
import malteish.athlete.strength.Exercise
import malteish.athlete.strength.LoadConvention
import malteish.athlete.strength.LoggedSet
import malteish.athlete.strength.Muscle
import malteish.athlete.strength.SetFlags
import malteish.athlete.strength.SetValues
import malteish.athlete.strength.StrengthCorrection
import malteish.athlete.strength.StrengthData
import malteish.athlete.strength.StrengthField
import malteish.athlete.strength.StrengthImport
import malteish.athlete.strength.Template
import malteish.athlete.strength.TemplateItem
import malteish.athlete.strength.Workout
import malteish.athlete.strength.WorkoutEntry
import malteish.athlete.strength.WorkoutState
import malteish.athlete.strength.entriesForRepeat
import malteish.athlete.strength.exportStrength
import malteish.athlete.strength.importStrength
import malteish.athlete.strength.ownInstruction
import org.junit.Test

/**
 * The strength log through the database rows and the exchange format (spec 11, stage 2): a workout with a superset,
 * a decimal load and a withdrawn mis-confirmation goes database → export → import → database unchanged.
 */
class StrengthMappingTest {
    private val t0 = 1_796_000_000_000L

    private val data = StrengthData(
        exercises = listOf(
            Exercise(
                "local:ring-row", mapOf(Exercise.ANY_LANGUAGE to "Ring row"), MeasurementProfile.BODYWEIGHT_REPS, LoadConvention.TOTAL,
                listOf(Muscle.BACK), listOf(Muscle.BICEPS), "rings", "athlete:inverted-row",
                mapOf(Exercise.ANY_LANGUAGE to ownInstruction("Feet on a box.")), custom = true, createdUtcMs = t0 - 1,
            ),
        ),
        templates = listOf(
            Template(
                "upper-a", "Upper A", null, t0 - 10,
                items = listOf(
                    TemplateItem("athlete:bench-press", 1, 3, SetValues(loadMilli = 42_500, reps = 8)),
                    TemplateItem("local:ring-row", 1, 3, SetValues(reps = 10), note = "slow"),
                ),
            ),
        ),
        workouts = listOf(
            Workout(
                id = "0194f7a0-0000-7000-8000-00000000b001", state = WorkoutState.FINISHED, startUtcMs = t0, endUtcMs = t0 + 3_600_000,
                timeZone = "Europe/Berlin", localDate = "2026-11-30", templateId = "upper-a", note = "fine", bodyWeightG = 78_400,
                entries = listOf(
                    WorkoutEntry(
                        "e1", "athlete:bench-press", 1, "wider grip",
                        listOf(
                            LoggedSet("s1", SetValues(loadMilli = 42_500, reps = 8), 2.5, SetFlags(), t0 + 1),
                            LoggedSet("s2", SetValues(loadMilli = 42_500, reps = 8), null, SetFlags(), t0 + 2),
                            LoggedSet("s3", SetValues(loadMilli = 31_250, reps = 6), null, SetFlags(drop = true, failure = true), t0 + 3),
                        ),
                    ),
                    WorkoutEntry("e2", "local:ring-row", 1, null, listOf(LoggedSet("s4", SetValues(loadMilli = -5_000, reps = 10), confirmedUtcMs = t0 + 4))),
                ),
                corrections = listOf(
                    StrengthCorrection("c1", "s2", StrengthField.WITHDRAWN, "true", t0 + 5),
                    StrengthCorrection("c2", "s4", StrengthField.REPS, "9", t0 + 6, revokedUtcMs = t0 + 7),
                ),
            ),
        ),
    )

    @Test
    fun repeatedWorkoutKeepsItsSourceOnReopenAndExchange() {
        val source = data.workouts.single()
        var i = 0
        val active = Workout(
            "repeat", WorkoutState.ACTIVE, t0 + 5_000_000, null, "Europe/Berlin", "2026-11-30",
            entries = source.entriesForRepeat { "repeat-${i++}" },
        )
        val stored = data.copy(workouts = listOf(source, active)).toRows().toData()
        assertEquals(active, stored.workouts.last())
        val text = exportStrength(stored, Catalogue(data.exercises), t0 + 6_000_000)
        val result = assertIs<StrengthImport.Ready>(importStrength(text, StrengthData(), t0 + 7_000_000))
        assertEquals(active, result.toAdd.workouts.last())
    }

    @Test
    fun rowsRoundTrip() {
        assertEquals(data.canonical(), data.toRows().toData().canonical())
    }

    @Test
    fun exportImportThroughTheDatabaseKeepsEverything() {
        val catalogue = Catalogue(data.exercises)
        val stored = data.toRows()
        val text = exportStrength(stored.toData(), catalogue, t0 + 10)

        val result = importStrength(text, StrengthData(), t0 + 20)
        assertIs<StrengthImport.Ready>(result)
        val restored = result.toAdd.toRows()
        assertEquals(stored.copy(workouts = stored.workouts.sortedBy { it.id }), restored.copy(workouts = restored.workouts.sortedBy { it.id }))

        val again = importStrength(text, restored.toData(), t0 + 30)
        assertIs<StrengthImport.Ready>(again)
        assertTrue(again.isEmpty, "a second import of the same file changes nothing")
    }
}

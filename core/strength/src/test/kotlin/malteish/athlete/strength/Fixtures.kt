package malteish.athlete.strength

import malteish.athlete.plan.MeasurementProfile

/** Synthetic strength data: invented values, no personal data. */
object Fixtures {
    const val T0 = 1_796_000_000_000L // 2026-11-30T…Z

    val pullUp = Exercise(
        ref = "local:weighted-pull-up",
        names = mapOf(Exercise.ANY_LANGUAGE to "Weighted pull-up"),
        profile = MeasurementProfile.BODYWEIGHT_REPS,
        loadConvention = LoadConvention.TOTAL,
        primaryMuscles = listOf(Muscle.BACK),
        secondaryMuscles = listOf(Muscle.BICEPS),
        equipment = "belt",
        variantOf = "athlete:pull-up",
        instructions = mapOf(Exercise.ANY_LANGUAGE to ownInstruction("Belt with plate, full hang at the bottom.")),
        custom = true,
        createdUtcMs = T0 - 86_400_000,
    )

    val template = Template(
        id = "upper-a",
        name = "Upper A",
        note = "Superset rows with presses.",
        createdUtcMs = T0 - 3_600_000,
        items = listOf(
            TemplateItem("athlete:bench-press", 1, 3, SetValues(loadMilli = 42_500, reps = 8)),
            TemplateItem("athlete:barbell-row", 1, 3, SetValues(loadMilli = 40_000, reps = 8)),
            TemplateItem("local:weighted-pull-up", null, 3, SetValues(loadMilli = 2_500, reps = 5), note = "slow down"),
            TemplateItem("athlete:plank", null, 2, SetValues(durationS = 45)),
        ),
    )

    private fun set(id: String, at: Long, load: Long?, reps: Int?, flags: SetFlags = SetFlags(), rir: Double? = null) =
        LoggedSet(id, SetValues(loadMilli = load, reps = reps), rir, flags, at)

    /** Superset bench/row, a decimal load, a mis-confirmed set that was withdrawn, a corrected rep count. */
    val workout1 = Workout(
        id = "0194f7a0-0000-7000-8000-00000000a001",
        state = WorkoutState.FINISHED,
        startUtcMs = T0,
        endUtcMs = T0 + 3_000_000,
        timeZone = "Europe/Berlin",
        localDate = "2026-11-30",
        templateId = "upper-a",
        note = "Felt fine.",
        bodyWeightG = 78_400,
        entries = listOf(
            WorkoutEntry(
                "e1", "athlete:bench-press", 1, "Grip one finger wider.",
                listOf(
                    set("s1", T0 + 60_000, 20_000, 10, SetFlags(warmup = true)),
                    set("s2", T0 + 300_000, 42_500, 8, rir = 2.0),
                    set("s3", T0 + 480_000, 42_500, 8),
                    set("s4", T0 + 490_000, 42_500, 8), // confirmed twice by mistake
                    set("s5", T0 + 700_000, 32_500, 6, SetFlags(drop = true, failure = true)),
                ),
            ),
            WorkoutEntry(
                "e2", "athlete:barbell-row", 1, null,
                listOf(set("s6", T0 + 360_000, 40_000, 8), set("s7", T0 + 540_000, 41_250, 8)),
            ),
            WorkoutEntry(
                "e3", "local:weighted-pull-up", null, null,
                listOf(set("s8", T0 + 900_000, 2_500, 5), set("s9", T0 + 1_100_000, -10_000, 7)),
            ),
            WorkoutEntry("e4", "athlete:plank", null, "Hips sagged at the end.", listOf(LoggedSet("s10", SetValues(durationS = 52), confirmedUtcMs = T0 + 1_300_000))),
        ),
        corrections = listOf(
            StrengthCorrection("c1", "s4", StrengthField.WITHDRAWN, "true", T0 + 495_000),
            StrengthCorrection("c2", "s7", StrengthField.REPS, "7", T0 + 3_100_000),
            StrengthCorrection("c3", "s3", StrengthField.LOAD, "45", T0 + 3_200_000, revokedUtcMs = T0 + 3_210_000),
        ),
    )

    val workout2 = Workout(
        id = "0194f7a0-0000-7000-8000-00000000a002",
        state = WorkoutState.FINISHED,
        startUtcMs = T0 + 3 * 86_400_000L,
        endUtcMs = T0 + 3 * 86_400_000L + 2_000_000,
        timeZone = "Europe/Berlin",
        localDate = "2026-12-03",
        manual = true,
        entries = listOf(
            WorkoutEntry(
                "e5", "athlete:bench-press", null, null,
                listOf(
                    set("s11", T0 + 3 * 86_400_000L + 100_000, 45_000, 6),
                    set("s12", T0 + 3 * 86_400_000L + 300_000, 45_000, 5),
                    LoggedSet("s13", SetValues(loadMilli = 1_250, reps = 1), confirmedUtcMs = T0 + 4 * 86_400_000L, addedLater = true),
                ),
            ),
        ),
        corrections = listOf(StrengthCorrection("c4", "e5", StrengthField.EXERCISE, "athlete:incline-dumbbell-press", T0 + 4 * 86_400_000L)),
    )

    val data = StrengthData(listOf(pullUp), listOf(template), listOf(workout1, workout2))
}

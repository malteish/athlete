# Stage 2 acceptance: device test protocol

Covers the stage 2 acceptance criteria (spec 11): "a workout with a superset, a decimal load and a mis-confirmation,
without data loss; export → import round trip gives the same data". The logic is covered by unit tests
(`./gradlew :core:strength:test :app:testStableDebugUnitTest`: `StrengthTest`, `FormatDocsTest`,
`StrengthMappingTest`, `MigrationTest`, `DatabaseDumpTest`). The tests below check the screens, the process lifecycle
and accessibility (spec 6), which need a phone.

## Setup

As in [stage 1](acceptance-stage-1.md#setup): a stable debug build, `adb`, `sqlite3`. Record the build and app
version. Use only invented values. Put results in a copy of this file under `docs/acceptance/`.

## 1. Live workout with superset, decimal load and Undo (spec 3.2, 11)

1. *Training → Strength → Start empty workout*. Add *Bench press* and *Barbell row*; link them as a superset.
2. Bench press: confirm 3 sets, one with load `42,5` (decimal comma) and one with `41.25`.
   Expect: the loads show exactly as typed, the timer *since last set* restarts at each confirmation.
3. Confirm a row set, then press *Undo* at once. Expect: the set shows as withdrawn, its values are back in the
   input; *Restore* brings it back; it appears under *Corrections* and can be revoked there.
4. Tap a confirmed set, change reps. Expect: the new value shows, the correction is listed with time.
5. Add an own exercise from the picker (search a name that does not exist → *Create*), confirm a set with an
   assistance (negative) load for a body-weight exercise.
6. Swipe the app away from recents mid-workout, open it again. Expect: *Continue workout* with every confirmed set.
7. Finish, then open the workout from *History*. Add a forgotten set. Expect: marked as added later.
8. Copy the database (`run-as`), check: `strength_set` rows are never changed — each correction is its own
   `strength_correction` row.

## 2. Next workout: last time, template, progress (spec 3.2, 3.8)

1. *Save as template* from the finished workout. Start the template. Expect: rows pre-filled with last time's values,
   last time's note visible, the superset kept.
2. Open an exercise from the workout (or *Exercises*). Expect: personal bests, a progress chart once there are two
   workouts, all sets grouped by workout, the instruction with its source and licence line.

## 3. Export → import round trip (spec 4, 11)

1. *Profile → Strength data → Export JSON*; also *Export CSV* and open it in a spreadsheet.
2. Clear app data (or a fresh install), *Import* the JSON. Expect: the same workouts, sets, corrections, templates
   and own exercises. Import the same file again: "nothing new", no duplicates.
3. Edit one set value in the file and import: expect a `conflict` error report and nothing stored.

## 4. Large text, wet hands, screen reader (spec 6)

1. Font size and display size at maximum: run test 1 steps 1–3. Expect: nothing cut off, the confirm button
   reachable without scrolling sideways.
2. With TalkBack: every −/+ button, the confirm button, Undo and the set rows are announced with a meaning.
3. Gloves or wet fingers: the confirm and −/+ buttons hit reliably.

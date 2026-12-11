# Stage 3 acceptance: device test protocol

Covers the stage 3 acceptance path (spec 11): "An exported plan is moved locally, a strength and a walk-run session
are done and one entry is corrected; then the plan is changed outside the app, imported again and checked in plan vs
actual; finally everything is restored on a fresh installation. There, actual data, corrections, plan versions and a
new import against the old base must keep working."

The logic is covered by unit tests (`./gradlew :core:plan:test :core:recording:test :core:strength:test
:app:testStableDebugUnitTest`): `StorageTest` runs the whole path through a simulated restore, `LocalEditsTest`,
`ComparisonGoalsTest`, `VolumesTest`, `AcceptancePlanTest` (the plan file below imports on a fresh install),
`MigrationTest` (database 6 → 7) and `DatabaseDumpTest` (plan rows in the backup, a version 6 backup restored into
version 7). The steps below check the screens and the real backup, which need a phone.

## Setup

As in [stage 1](acceptance-stage-1.md#setup): a stable debug build, `adb`. Record the build and app version. Use
only invented values. Put results in a copy of this file under `docs/acceptance/`.

Copy the synthetic plan [acceptance-files/stage-3-plan.json](acceptance-files/stage-3-plan.json) to the phone
(`adb push docs/acceptance-files/stage-3-plan.json /sdcard/Download/`). Its sessions lie in the week of 4 January
2027 and the next one; use *Next week* / *Previous week* on the plan page to get there. Starting from the plan works
on any day.

## 1. Import, look, export (spec 3.4, 3.5)

1. *Plan → Import plan → Choose file*, pick `stage-3-plan.json`. Expect the preview "New plan: everything in the
   file will be added" with the sessions grouped by day. *Apply*. Expect "Plan imported" and a version `r1-…`.
2. *Open plan*. Expect week of 4 Jan 2027: "Load week · phase Base", "0 of 3 planned sessions done", three
   sessions each with "open" in words (not colour only), the key session marked.
3. *Change → Export plan file*, save as `acceptance-3-v1.json`. Copy it to the PC
   (`adb pull /sdcard/Download/acceptance-3-v1.json`). Check: `baseRevision` is the `r1-…` shown in the app.

## 2. Move locally (spec 3.4)

1. Open *Strength B* (7 Jan) → *Move* → 8 Jan. Expect it under 8 Jan; *Versions* lists a new version "changed in
   the app".
2. Open *Test event* (16 Jan). Expect *Move* and *Swap* disabled with "fixed date" explained.
3. *Versions → Undo last change*, confirm; then move *Strength B* to 8 Jan again. Expect three local versions, the
   last two with the move.

## 3. Strength session from the plan (spec 3.2, 3.4)

1. Open *Strength A* → *Start strength workout*. Expect the workout screen with back squat, bench press and dead hang,
   the input prefilled from the plan (5 reps 40 kg, 8 reps 30 kg, 20 s).
2. Confirm 3 squat sets, 3 bench sets (one with 7 reps) and 2 hangs. *Finish*.
3. In the workout, tap the bench set with 7 reps and **correct** it to 6 reps. Expect it in *Corrections*.
4. Back on the planned session: expect "done", the table *What / Planned / Done* per exercise (sets, reps, time),
   with the correction applied (bench reps: planned 8 per set, done 7.3 = average of 8, 8 and 6, with the note that values are per set), and "Compared with plan version r…".
5. On the workout page expect the *Plan* card "Counts for: Strength A".

## 4. Walk-run session from the plan (spec 3.1, 3.4)

1. Open *Walk-run intervals* → choose *indoor* (no GPS) → *Start recording*. Expect the live screen with the interval
   program `walk 60; 2x(run 30; walk 30)` announced.
2. Let it run to the end (3 minutes) plus about 30 s, finish, enter exertion 4 and a note.
3. Planned session: expect "done", lines for run and walk time (planned 60 s / 120 s, done about 60 s / 150 s),
   total time.
4. *Insights → Weekly volumes*: week of the recording shows run ≈1 min, walk ≈2.5 min, aerobic ≈3.5 min,
   1 endurance session, 1 strength workout. Weeks without sessions say "No entries this week".
5. *Insights → Planned vs done*: week of 4 Jan shows "2 of 3 planned sessions done", Strength B open.

## 5. Change outside the app and import again (spec 3.5)

On the PC, edit `acceptance-3-v1.json` (keep `baseRevision` as it is):

- In `strength-b`, set the carry load `value` to `18`.
- In `walk-run-a`, change `"count": 2` to `"count": 3`.
- Add a session (copy `walk-long` with key `walk-long-2` and `localDate` `2027-01-14`; give its one step the key
  `wl2-main`).
- Set `strength-b`'s `localDate` to `2027-01-09` (the app moved it to 8 Jan: a conflict).

1. Copy the file back, *Plan → Import plan*. Expect "The file is based on version r1-…; the app has version r…".
2. Expect: the carry load and the new session as "Change from the file"; *Strength B* date as "Changed differently
   on both sides: please decide" with before 2027-01-07, in the app 2027-01-08, in the file 2027-01-09;
   *Walk-run intervals* marked "already done; its comparison stays with the version at its start". *Apply* stays
   disabled until the conflict is decided. Choose *Keep app version*, *Apply*.
3. Open *Walk-run intervals*: expect "The plan has changed since this session was started", *At the start*
   `2 × (…)`, *Now in the plan* `3 × (…)`, and the comparison still against the start version.
4. Import the same file again. Expect "This file has already been imported".
5. Import a file with an error (e.g. exercise `athlete:no-such`). Expect "not imported", the list of problems with
   allowed values, *Save list of problems*; nothing changed.

## 6. Goals, calendar, table export, evaluation export (spec 3.5, 3.6, 3.8)

1. *Plan → Add goal*: process goal "Sessions per week", at least 2, from 4 Jan 2027. Expect weeks with
   "no entries" counted separately, not as missed.
2. Add a performance goal (unit `s`, at least 60), enter two values; expect the best one and a table.
3. *Plan → Calendar*, January 2027 and the month of the recordings: planned sessions with open/done in words,
   logged workouts; tapping opens them.
4. In *Weekly volumes* select two rows, *Export 2 selected rows as CSV*. Expect the `# format`, `# time base`,
   `# filter`, `# gaps` lines and units in the header ([table-csv.md](formats/table-csv.md)).
5. *Plan → Evaluation export*: period covering the recordings, location off. *Preview*; expect activities, sets,
   plan comparison, no `start`. Save; check it against [evaluation-format.md](formats/evaluation-format.md).

## 7. Restore on a fresh installation (spec 4, 11)

1. *Profile → Data → Back up now* (as in [stage 1, test 6](acceptance-stage-1.md)); copy the backup off the phone.
   Note: plan versions (*Versions* list), the two workouts with their comparisons, the bench correction, the goals.
2. Uninstall, install, *Data → Choose backup file*, restore.
3. Expect identical: plan with the same version ids, *Versions* list, the moved Strength B, both workouts linked
   ("done"), the bench correction (6 reps) and its history, the walk-run comparison against the start version,
   goals with entries and milestones, weekly volumes.
4. **New import against the old base:** on the PC, edit `acceptance-3-v1.json` again (still based on `r1-…`): change
   the `walk-long` title to "Long walk (easy)". Import on the restored phone. Expect the base recognised (no "unknown
   base"), only the title as a change from the file, the earlier decisions kept. *Apply*.
5. Export the plan; check `baseRevision` is the new version and an import of that export says "already imported".
6. **Older backup:** restore a backup made with the stage 2 release (database 6). Expect it restored; the plan area
   is empty and usable.

## 8. Large text and screen reader (spec 6)

With font and display size at maximum and with TalkBack, go through 1.2, 3.4, 5.2 and 6.3. Expect nothing cut off,
every status announced in words ("done", "open", "conflict"), the choice chips and *Apply* reachable.

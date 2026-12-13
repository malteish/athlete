# Table export (CSV), version 1

Every table view of stage 3 (weekly volumes, plan vs actual, goal progress) and the morning-measurement comparison can export its rows as CSV (spec 3.8,
4). With rows selected, only those are written; with none selected, all rows. The code is
`core/plan/.../TableCsv.kt`.

## File

- UTF-8, comma as separator, decimal point, `\n` line ends.
- First come metadata lines starting with `# `, as `# key: value`. The first line without `#` is the header.
- A cell containing `,`, `"`, `#` or a line break is quoted with `"`; a `"` inside is doubled.
- A text cell starting with `=`, `+`, `-`, `@`, a tab or a carriage return gets a leading `'`, so a spreadsheet does
  not run it as a formula. Numbers such as `-1.5` are written unchanged.
- A **missing value is an empty cell**. It never means zero.

Metadata keys, always in this order:

| key | meaning |
| --- | --- |
| `format` | `athlete-table-csv/1` |
| `view` | which view the rows come from, e.g. `volumes`, `plan-vs-actual-<planId>`, `goal-<key>` |
| `time base` | how time is given, e.g. "week starting Monday, by local training date" |
| `filter` | which rows are in the table, in words |
| `gaps` | what a gap is in this table and how it appears |
| `missing value` | `empty cell` |

Header cells are `name [unit]`, or only `name` for columns without a unit (dates, keys, text). Numbers have no
exponent and no trailing zeros.

## Example

```csv
# format: athlete-table-csv/1
# view: volumes
# time base: week starting Monday, by local training date
# filter: finished endurance sessions, corrections applied, last 4 weeks
# gaps: a week without endurance sessions has empty minute cells; it is not counted as zero
# missing value: empty cell
week_start,run [min],walk [min],aerobic [min],endurance_sessions [count],strength_workouts [count]
2027-01-11,,,,0,1
2027-01-04,2,6,8,1,2
```

## Views

| view | columns |
| --- | --- |
| `volumes` | `week_start`, `run [min]`, `walk [min]`, `aerobic [min]`, `endurance_sessions [count]`, `strength_workouts [count]` |
| `plan-vs-actual-<planId>` | `week_start`, `planned_date`, `session_key`, `title`, `status` (`completed`/`open`/`paused`), `plan_changed_since` (`true`/`false`, empty for open sessions). A weekly quota is a row with `session_key` `quota:<key>`, no `planned_date`, and `status` written as counted of asked, e.g. `3 of 2`, followed by `, removed` (no longer in the plan that week; nothing open) or `, paused`. Weeks are the plan's weeks (a plan week, else Monday to Sunday, shorter next to a plan week). |
| `goal-<key>` (process goal) | `week_start`, `sessions [count]` (empty: no entries), `target [count]`, `state` (`reached`, `not_reached`, `no_entries`) |
| `goal-<key>` (performance or event goal) | `date`, `<metric> [<unit>]`, `note` |
| `morning-notes` | `local_date`, `start_time` (HH:mm, local), `protocol`, `validity` (`valid`, `too_many_artifacts`, `too_short`, `interrupted`, `no_rr`, `pending`), `counted_for_baseline` (`true`/`false`: the day's first valid measurement, if its protocol is the one in effect that day), `resting_hr [bpm]`, `rmssd [ms]`, `ln_rmssd [ln ms]`, `baseline_position` (`below`, `within`, `above`, `not_enough_data`; empty when not valid), `note`, `feeling` (`1`–`5`, empty for none) |

The `morning-notes` view (morning measurement) has one row per measurement attempt, oldest first; figures that are
not valid are empty. `note` is the measurement's note, `feeling` its 5-point feeling rating (1 very bad, 2 bad,
3 okay, 4 good, 5 very good); an empty cell means none, never the middle point. The export always holds every value,
whether values are shown on screen or not. Files written by v0.7.x have the former blind-mode columns instead
(`taken_blind`, `note_written_blind`, `note_written_blind_at`, `note_later`, `note_later_at`, `feeling_given_blind`,
`feeling_given_blind_at`, `feeling_later`, `feeling_later_at`).

Running and walking minutes: with an interval program, its steps decide (rest counts as neither and not as
aerobic); time beyond the program, and sessions without one, count by sport. Hiking counts as walking. Aerobic is
running, walking, hiking, cycling, rowing and other cardio without rest.

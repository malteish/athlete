# Athlete plan exchange format, version 1

This document tells a plan author, human or AI assistant, how to write a training plan that the
Athlete app accepts. The machine-readable counterpart is [`plan-v1.schema.json`](plan-v1.schema.json).
The schema covers structure. The app additionally checks content (references, units, windows,
nesting) and answers with the errors described at the end.

The examples in this document are the files the app's tests run against
(`core/plan/src/test/resources/plan/`).

## How the exchange works

1. The app **exports** the current plan as a snapshot document. The export contains the plan, a
   `baseRevision` string and a `catalog` section listing every exercise, ability and goal that exists,
   and under `strengthTemplates` every strength template (left out when the app has none).
2. The author changes the plan and returns either a complete **snapshot** or a **patch** with single
   operations. The `baseRevision` of the export is copied unchanged into the answer.
3. The app shows a **preview** grouped by training day. Nothing is stored before the user confirms.
4. If the document is invalid, the app returns an **error report**. The author fixes exactly the
   places it names and sends the whole document again.

The user keeps training while the author works. The app therefore compares three states for every
field: the base revision, the local state and the incoming document.

| Situation | Result in the preview |
|---|---|
| Only the incoming document changed the field | proposed, taken over unless the user declines |
| Only the user changed it locally | the local value stays |
| Both changed it to the same value | merged, nothing to do |
| Both changed it to different values | conflict, the user chooses |
| One side removed an object the other side edited | conflict, the user chooses |
| The app does not know the `baseRevision` | every change needs confirmation; the app offers a fresh export |

A conflict is not an error. It is a valid change that needs a decision.

## Rules

- **Send JSON only.** One object, no comments, no trailing commas.
- **Copy `baseRevision` from the export** you worked from, character by character. Use `null` only
  for the first import of a plan that does not exist in the app yet.
- **Keys are identity.** Every phase, week, session, step, set and quota has a `key`. Keep the keys of the
  export. A new key is always a new object: renaming `run-b` to `lauf-b` archives `run-b` and creates
  a new session, even if everything else is the same. The app never guesses that two keys mean the
  same object.
- **Keys are unique per object type in the whole plan**, not only inside their parent. Two sessions
  cannot both have a step called `warm-up`; use `run-a-warm-up` and `run-b-warm-up`.
- A key is 1 to 64 characters: lower-case letters, digits, `.`, `_`, `-`; it starts with a letter or digit.
- **Reference only what the catalog lists.** Exercises, abilities and goals are written as
  `namespace:id`, exactly as in the `catalog` section of the export. Do not invent references. If an
  exercise is missing, tell the user to create it in the app first. Strength templates are referenced by
  their `id` as listed under `strengthTemplates` (no namespace). A `catalog` section in a document
  you send is ignored.
- **Dates are local dates** written `YYYY-MM-DD`, meant in the `timeZone` of the plan.
- **Leave out what you do not set.** Optional fields are omitted, not written as empty strings.
- **Unknown fields are errors.** Use only the fields listed below.
- **Free text is only text.** `notes`, `note`, `objective`, `title` and criteria texts are shown to
  the user and never executed or interpreted. Instructions for the app do not belong there.
- **Do not reorder for no reason.** List position is the order of phases, steps and sets.

## Document

| Field | Required | Meaning |
|---|---|---|
| `schemaVersion` | yes | Always `1`. Other versions are rejected. |
| `mode` | yes | `snapshot` or `patch`. |
| `planId` | yes | Key of the plan. Keep the one from the export. |
| `baseRevision` | yes | String from the export, or `null` for a first import. |
| `plan` | snapshot only | The complete plan. |
| `operations` | patch only | List of operations. |
| `catalog` | no | Written by the app on export. Ignored on import. |

## Objects and fields

### `plan`

| Field | Required | Type | Meaning |
|---|---|---|---|
| `name` | yes | string, at most 200 characters | Name of the plan. |
| `timeZone` | yes | IANA zone, e.g. `Europe/Berlin` | Zone of all local dates. |
| `goals` | no | list of goal references | Goals the plan serves. |
| `notes` | no | text, at most 4000 characters | Free text. |
| `phases`, `weeks`, `sessions`, `quotas` | no | lists | The objects below. |

### Plan, template, session, quota

A **plan** is the whole programme over several weeks. A **template** (strength template, "Vorlage" in
the app) is the content of one strength session: its exercises and set counts. The app fills each set
row with the values of last time, so weights and repetitions follow progress, not the plan. A plan
says when or how often things are done, in two ways that can be mixed:

- **sessions** on a date (below), for what has a day: a race, a test, a planned long run;
- **quotas** ("Wochenvorgaben"): "per week 2 times strength A, 2 times an easy run", without a date or
  time. A plan may consist of quotas only.

### `phase`

| Field | Required | Type | Meaning |
|---|---|---|---|
| `key` | yes | key | |
| `name` | yes | string | |
| `objective` | no | text | What the phase is for. |
| `minWeeks`, `maxWeeks` | no | integer 1 to 520 | Planned duration range. `minWeeks` is not larger than `maxWeeks`. |
| `entryCriteria`, `exitCriteria` | no | list of criteria | Each has a unique `key`, `text` and optionally either manual `done` (boolean) or an automatic `rule`. |

An automatic condition holds when at least one result from the referenced benchmark and protocol version
meets the inclusive threshold. Set `atLeast` to true for ≥ and false for ≤. Use the benchmark's unit, a
positive integer version, a finite numeric target and the local benchmark ID in key format. A plan carries
the rule alone. Missing results or references leave the condition open. An example exit condition follows.

```json
{"key":"hang-time","text":"Hang for 40 seconds","rule":{"benchmarkId":"hang","version":1,"atLeast":true,"target":40}}
```

### `week`

| Field | Required | Type | Meaning |
|---|---|---|---|
| `key` | yes | key | |
| `startDate` | yes | date | First day of the week. |
| `type` | yes | `load`, `recovery`, `taper`, `race` | Kind of week. |
| `phase` | no | key of a phase of this plan | |
| `targets` | no | object of numbers | Free names mapped to target values, e.g. `{"sessions": 4}`. |
| `notes` | no | text | |

### `session`

A session is one planned workout or event on one day.

| Field | Required | Type | Meaning |
|---|---|---|---|
| `key` | yes | key | |
| `title` | yes | string | |
| `kind` | yes | `endurance`, `strength`, `event`, `other` | |
| `sport` | no | `run`, `walk`, `hike`, `bike`, `cardio`, `other` | |
| `localDate` | yes | date | Day the session is planned for. |
| `fixedDate` | no | boolean | `true` for a date that never moves, such as a race. |
| `window` | no | `{"earliest": date, "latest": date}` | Days between which the session may be moved. `localDate` lies inside. Not together with `fixedDate`. |
| `priority` | no | `key`, `normal`, `optional` | Importance within the week. |
| `abilities` | no | list of ability references | What the session trains. |
| `goals` | no | list of goal references | Without it the goals of the plan apply. |
| `notes` | no | text | |
| `steps` | no | list of steps | For endurance sessions. |
| `sets` | no | list of set specifications | For strength sessions. |

A session has `steps` or `sets`, never both. It may have neither (an event, a free session).

### `quota`

A weekly quota: do this a number of times per week, on any days. The app counts the finished workouts
of each week against it: a workout started from the quota, one the user assigns to it afterwards, and
one that clearly matches. Extra workouts are shown as extra, never as an error.

Clear matches, counted automatically:

- a strength quota with `strengthTemplateId`: strength workouts started from that template;
  without it: any strength workout ("no template: any strength training");
- an endurance quota with `sport`: endurance workouts of that sport; without it: any endurance workout;
- a quota of kind `other` is never matched automatically; workouts are started from it or assigned.

A workout counts once. It counts automatically only when all the quotas it matches belong to one plan;
when quotas of several plans match, it counts for none of them until the user assigns it. When it matches
several quotas of one plan, a quota that still needs workouts that week goes first, and among those a
quota with a template or sport goes before one without; then list position. So a full quota with a
template never blocks an open one without, and when all are full the extra workout goes to the quota
with a template or sport.

A finished week is stored in the app (its quotas, what counted, its dated sessions and its paused
days). Later plan or template changes, a later import included, do not change that week's quotas: their
wording, target, template name, which workouts counted, and the totals. The user's own corrections to
that week's workouts or days (a late or imported workout, deleting, assigning, detaching, "do not
count", a pause marker) update the stored week, each only its own entry. Week type, phase and the
numeric week targets are read from the current plan and shown as they are today, also for past weeks.
Dated sessions of a finished week: the weekly balance uses the list and titles stored when the week
closed, while a workout's page and its entry in the evaluation export use the target pinned to that
workout; after a later rename the two can differ. When quotas of more than one plan fit a workout,
nothing is counted automatically; the user assigns it. A dated session is held by at most one workout;
a quota takes any number (spec 3.4). A quota added in the app always gets a key that the plan never used before.

| Field | Required | Type | Meaning |
|---|---|---|---|
| `key` | yes | key | |
| `title` | yes | string | Shown on Today and in the plan week, e.g. "Strength A". |
| `kind` | yes | `strength`, `endurance`, `other` | `other` is anything else, e.g. functional training. |
| `timesPerWeek` | yes | integer 1 to 99 | How many times per week. |
| `strengthTemplateId` | no | template `id` from `catalog.strengthTemplates` | Strength quotas only: the template that is done. Without it any strength workout counts. |
| `sport` | no | `run`, `walk`, `hike`, `bike`, `cardio`, `other` | Endurance quotas only. Workouts of this sport count automatically; without it any endurance workout does. |
| `notes` | no | text | |
| `validFrom` | no | date | First day the quota applies. Without it the quota applies from the week it was added to the plan. |
| `validUntil` | no | date | Last day the quota applies. Without it: open end. Not before `validFrom`. |

The quota applies in every week that has at least one day between `validFrom` and `validUntil`; a
week that is only partly inside still asks for the full number. List position is the display order.
Do not describe loads, weekdays or rotations in a quota; weights and repetitions come from the
template and from the user's last workout.

**Weeks.** A quota counts per week of the plan: a plan `week` (seven days from its `startDate`; where
two overlap, the later one wins), otherwise Monday to Sunday. A Monday-to-Sunday week that meets a plan
week is cut short there, so every day belongs to exactly one week. A plan whose `weeks` do not start on
Mondays therefore has short weeks before and after them; a quota still asks for its full number in a
short week.

**History.** Changing a quota changes the current and later weeks only. When a week is over (midnight
after its last day in the plan's `timeZone`) the app stores what it asked for and which workouts
counted; no later change to any plan, time zone or quota changes that week again. Removing a quota in
the middle of a week keeps the workouts that already counted for it; the rest is no longer owed.
A snapshot or patch carries only the current plan, never past weeks: these travel only with a full
backup of the app. On a new installation, a plan asks for nothing in weeks that ended before it was
first imported there, whatever `validFrom` says.

If a referenced template is later deleted in the app, the quota stays and shows that its template is
missing; a new import that still names it gets an `unknown_reference` error listing the templates
that exist.

### `step`

| Field | Required | Type | Meaning |
|---|---|---|---|
| `key` | yes | key | |
| `type` | yes | `interval`, `repeat` | One timed step, or a group done several times. |
| `movement` | for `interval` | `walk`, `run`, `hike`, `bike`, `row`, `rest`, `other` | |
| `durationSeconds` | for `interval` | integer 1 to 86400 | |
| `count` | for `repeat` | integer 1 to 100 | How often the group is done. |
| `steps` | for `repeat` | list of steps | At least one. |
| `note` | no | text | |

An `interval` has no `count` and no nested `steps`. A `repeat` has no `movement` and no
`durationSeconds`. Repeat groups may be nested two levels deep (a repeat inside a repeat), not deeper.

"Four times: run one minute, walk two minutes" is one `repeat` with `count` 4 containing two
intervals. Changing the number of intervals means changing `count`.

### `set`

One line of a strength session: an exercise with its prescription.

| Field | Required | Type | Meaning |
|---|---|---|---|
| `key` | yes | key | |
| `exercise` | yes | exercise reference | |
| `sets` | yes | integer 1 to 50 | Number of sets. |
| `reps` | depends | integer 1 to 1000 | Repetitions per set. |
| `durationSeconds` | depends | integer 1 to 86400 | Duration per set. |
| `distanceMeters` | depends | integer 1 to 1000000 | Distance per set. |
| `load` | depends | `{"value": number, "unit": "kg"}` | Load per set. |
| `note` | no | text | |

Which of these apply depends on the measurement profile of the exercise. The catalog names the
profile of every exercise, and repeats what it requires (`requires`) and which units its load may
have (`loadUnits`).

| Profile | Required | Load | Not allowed |
|---|---|---|---|
| `weight_reps` | `reps` | optional, `kg` or `lb` | `durationSeconds`, `distanceMeters` |
| `bodyweight_reps` | `reps` | optional added load, `kg` or `lb` | `durationSeconds`, `distanceMeters` |
| `reps` | `reps` | none | `durationSeconds`, `distanceMeters`, `load` |
| `time` | `durationSeconds` | none | `reps`, `distanceMeters`, `load` |
| `weight_time` | `durationSeconds` | optional, `kg` or `lb` | `reps`, `distanceMeters` |
| `distance_weight` | `distanceMeters` | optional, `kg` or `lb` | `reps`, `durationSeconds` |
| `distance_time` | `distanceMeters` | none | `reps`, `load` |
| `machine_level` | `reps` | optional, unit `level` | `durationSeconds`, `distanceMeters` |

## Snapshot

A snapshot describes exactly one plan completely. **Whatever is missing from a snapshot is proposed
for archival.** Send a snapshot only if you return the whole plan; for a few changes a patch is safer.

The example is a first import (`baseRevision` is `null`) of two weeks: strength sessions, walk-run
interval sessions, a custom exercise (`local:weighted-pull-up`) and one event with a fixed date.

<!-- file: winter-a.snapshot.json -->
```json
{
  "schemaVersion": 1,
  "mode": "snapshot",
  "planId": "winter-a",
  "baseRevision": null,
  "plan": {
    "name": "Winter block A",
    "timeZone": "Europe/Berlin",
    "goals": ["local:trail-event-2027"],
    "notes": "Two example weeks: four sessions each, strength first, short walk-run intervals.",
    "phases": [
      {
        "key": "base",
        "name": "Base",
        "objective": "Regular strength work and a careful return to running.",
        "minWeeks": 2,
        "maxWeeks": 6,
        "exitCriteria": [
          {"key": "run-20", "text": "20 minutes of easy running without a walk break"},
          {"key": "two-weeks", "text": "Two weeks in a row with every key session done"}
        ]
      }
    ],
    "weeks": [
      {"key": "w01", "startDate": "2027-01-04", "type": "load", "phase": "base", "targets": {"sessions": 4, "runMinutes": 4}},
      {"key": "w02", "startDate": "2027-01-11", "type": "load", "phase": "base", "targets": {"sessions": 4, "runMinutes": 6}}
    ],
    "sessions": [
      {
        "key": "strength-a1",
        "title": "Strength A",
        "kind": "strength",
        "localDate": "2027-01-04",
        "window": {"earliest": "2027-01-04", "latest": "2027-01-06"},
        "priority": "normal",
        "abilities": ["local:max-strength", "local:pulling", "local:grip"],
        "sets": [
          {"key": "a1-squat", "exercise": "wger:squat", "sets": 3, "reps": 5, "load": {"value": 60, "unit": "kg"}},
          {"key": "a1-pull-up", "exercise": "local:weighted-pull-up", "sets": 3, "reps": 5, "load": {"value": 5, "unit": "kg"}},
          {"key": "a1-hang", "exercise": "local:dead-hang", "sets": 2, "durationSeconds": 30, "note": "Stop before the grip fails."}
        ]
      },
      {
        "key": "run-a",
        "title": "Walk-run intervals",
        "kind": "endurance",
        "sport": "run",
        "localDate": "2027-01-05",
        "window": {"earliest": "2027-01-04", "latest": "2027-01-08"},
        "priority": "key",
        "abilities": ["local:aerobic-base"],
        "steps": [
          {"key": "run-a-warm-up", "type": "interval", "movement": "walk", "durationSeconds": 300},
          {
            "key": "run-a-main",
            "type": "repeat",
            "count": 4,
            "steps": [
              {"key": "run-a-run", "type": "interval", "movement": "run", "durationSeconds": 60},
              {"key": "run-a-walk", "type": "interval", "movement": "walk", "durationSeconds": 120}
            ]
          },
          {"key": "run-a-cool-down", "type": "interval", "movement": "walk", "durationSeconds": 300}
        ]
      },
      {
        "key": "strength-b1",
        "title": "Strength B",
        "kind": "strength",
        "localDate": "2027-01-07",
        "priority": "normal",
        "abilities": ["local:max-strength", "local:grip"],
        "sets": [
          {"key": "b1-bench", "exercise": "wger:bench-press", "sets": 3, "reps": 8, "load": {"value": 40, "unit": "kg"}},
          {"key": "b1-carry", "exercise": "local:farmers-carry", "sets": 3, "distanceMeters": 40, "load": {"value": 20, "unit": "kg"}}
        ]
      },
      {
        "key": "walk-a",
        "title": "Long walk",
        "kind": "endurance",
        "sport": "walk",
        "localDate": "2027-01-09",
        "priority": "optional",
        "abilities": ["local:aerobic-base"],
        "steps": [
          {"key": "walk-a-main", "type": "interval", "movement": "walk", "durationSeconds": 2700}
        ]
      },
      {
        "key": "strength-a2",
        "title": "Strength A",
        "kind": "strength",
        "localDate": "2027-01-11",
        "window": {"earliest": "2027-01-11", "latest": "2027-01-13"},
        "priority": "normal",
        "abilities": ["local:max-strength", "local:pulling", "local:grip"],
        "sets": [
          {"key": "a2-squat", "exercise": "wger:squat", "sets": 3, "reps": 5, "load": {"value": 62.5, "unit": "kg"}},
          {"key": "a2-pull-up", "exercise": "local:weighted-pull-up", "sets": 3, "reps": 5, "load": {"value": 5, "unit": "kg"}},
          {"key": "a2-hang", "exercise": "local:dead-hang", "sets": 2, "durationSeconds": 35}
        ]
      },
      {
        "key": "run-b",
        "title": "Walk-run intervals",
        "kind": "endurance",
        "sport": "run",
        "localDate": "2027-01-12",
        "window": {"earliest": "2027-01-11", "latest": "2027-01-15"},
        "priority": "key",
        "abilities": ["local:aerobic-base"],
        "steps": [
          {"key": "run-b-warm-up", "type": "interval", "movement": "walk", "durationSeconds": 300},
          {
            "key": "run-b-main",
            "type": "repeat",
            "count": 4,
            "steps": [
              {"key": "run-b-run", "type": "interval", "movement": "run", "durationSeconds": 90},
              {"key": "run-b-walk", "type": "interval", "movement": "walk", "durationSeconds": 120}
            ]
          },
          {"key": "run-b-cool-down", "type": "interval", "movement": "walk", "durationSeconds": 300}
        ]
      },
      {
        "key": "strength-b2",
        "title": "Strength B",
        "kind": "strength",
        "localDate": "2027-01-14",
        "priority": "normal",
        "abilities": ["local:max-strength", "local:grip"],
        "sets": [
          {"key": "b2-bench", "exercise": "wger:bench-press", "sets": 3, "reps": 8, "load": {"value": 40, "unit": "kg"}},
          {"key": "b2-carry", "exercise": "local:farmers-carry", "sets": 3, "distanceMeters": 40, "load": {"value": 22.5, "unit": "kg"}}
        ]
      },
      {
        "key": "trail-test",
        "title": "Guided winter trail hike",
        "kind": "event",
        "sport": "hike",
        "localDate": "2027-01-16",
        "fixedDate": true,
        "priority": "key",
        "notes": "Booked group event. The date cannot move."
      }
    ]
  },
  "catalog": {
    "exercises": [
      {"ref": "wger:squat", "name": "Squat", "profile": "weight_reps", "requires": ["reps"], "loadUnits": ["kg", "lb"]},
      {"ref": "wger:bench-press", "name": "Bench press", "profile": "weight_reps", "requires": ["reps"], "loadUnits": ["kg", "lb"]},
      {"ref": "local:weighted-pull-up", "name": "Weighted pull-up", "profile": "bodyweight_reps", "requires": ["reps"], "loadUnits": ["kg", "lb"]},
      {"ref": "local:dead-hang", "name": "Dead hang", "profile": "time", "requires": ["durationSeconds"], "loadUnits": []},
      {"ref": "local:farmers-carry", "name": "Farmer's carry", "profile": "distance_weight", "requires": ["distanceMeters"], "loadUnits": ["kg", "lb"]}
    ],
    "abilities": [
      {"ref": "local:aerobic-base", "name": "Aerobic base"},
      {"ref": "local:max-strength", "name": "Maximum strength"},
      {"ref": "local:pulling", "name": "Pulling strength"},
      {"ref": "local:grip", "name": "Grip"}
    ],
    "goals": [
      {"ref": "local:trail-event-2027", "title": "Finish the long trail event in autumn 2027"}
    ]
  }
}
```

### A plan of quotas only

A first import of a plan without dates: two strength sessions of template `upper-a`, two easy runs
and two functional sessions per week, the last only from February to April.

<!-- file: weekly-a.snapshot.json -->
```json
{
  "schemaVersion": 1,
  "mode": "snapshot",
  "planId": "weekly-a",
  "baseRevision": null,
  "plan": {
    "name": "Weekly routine",
    "timeZone": "Europe/Berlin",
    "notes": "No dates: each week two strength sessions, two easy runs and two functional sessions.",
    "quotas": [
      {
        "key": "strength-a",
        "title": "Strength A",
        "kind": "strength",
        "timesPerWeek": 2,
        "strengthTemplateId": "upper-a",
        "notes": "Same exercises every time; weights follow the day's form."
      },
      {
        "key": "easy-run",
        "title": "Easy run",
        "kind": "endurance",
        "timesPerWeek": 2,
        "sport": "run"
      },
      {
        "key": "functional",
        "title": "Functional training",
        "kind": "other",
        "timesPerWeek": 2,
        "validFrom": "2027-02-01",
        "validUntil": "2027-04-25"
      }
    ]
  }
}
```

## Patch

A patch lists operations. What it does not mention stays as it is; removing is explicit.

| Operation | Fields | Effect |
|---|---|---|
| `set` | `entity`, `id`, `field`, `value` | Sets one field. The value has the same form as in a snapshot. `null` clears an optional field. For `entity` `plan` no `id` is needed. |
| `add` | `entity`, `value` | Adds one new object, written as in a snapshot, with everything nested in it. |
| `remove` | `entity`, `id` | Removes one object with everything nested in it. |

`entity` is one of `plan` (only for `set`), `phase`, `week`, `session`, `step`, `set`, `quota`.

In a snapshot, nesting says where a step or set belongs and list position says in which order. A
patch says both explicitly, with two extra fields:

- `parent`: `session:<key>` for a step or set of a session, `step:<key>` for a step inside a repeat group.
- `order`: position among its siblings, starting at 0. An added object is inserted at that position
  and the following ones move back. A phase has `order` too; a quota may have it (without it an
  added quota goes last).

An `add` of a `phase`, `step` or `set` needs them in its `value`. Objects nested inside the added
value take their place from the nesting, as in a snapshot. Both fields can be changed with `set` to
move or reorder an object.

The example is based on the revision that the snapshot above produces. It sets the interval count,
clears a window, inserts a set specification at the second position, adds a session with its step
and removes a session.

<!-- file: winter-a.patch-example.json -->
```json
{
  "schemaVersion": 1,
  "mode": "patch",
  "planId": "winter-a",
  "baseRevision": "r1-2c8eac3593c7",
  "operations": [
    {"op": "set", "entity": "step", "id": "run-b-main", "field": "count", "value": 5},
    {"op": "set", "entity": "session", "id": "strength-a2", "field": "window", "value": null},
    {
      "op": "add",
      "entity": "set",
      "value": {
        "key": "b2-hang",
        "parent": "session:strength-b2",
        "order": 1,
        "exercise": "local:dead-hang",
        "sets": 2,
        "durationSeconds": 30
      }
    },
    {
      "op": "add",
      "entity": "session",
      "value": {
        "key": "walk-b",
        "title": "Easy walk",
        "kind": "endurance",
        "sport": "walk",
        "localDate": "2027-01-17",
        "priority": "optional",
        "steps": [
          {"key": "walk-b-main", "type": "interval", "movement": "walk", "durationSeconds": 1800}
        ]
      }
    },
    {"op": "remove", "entity": "session", "id": "walk-a"}
  ]
}
```

## Errors

A rejected document changes nothing. The app answers with a list of errors; each has

- `path`: a JSON Pointer to the place in the document **as you sent it** (in a patch for example
  `/operations/0/value`). An empty path means the document as a whole.
- `code`: one of the stable codes below.
- `message`: an explanation in words.
- `value`: what was found there, if anything.
- `expected`: the type, range or field that is expected.
- `allowed`: the values or references that would be accepted. For long catalogs this is a
  selection of the most similar entries.

Example: a snapshot with an invented unit and an invented exercise reference.

<!-- file: error-report.json -->
```json
{
    "errors": [
        {
            "path": "/plan/sessions/0/sets/0/load/unit",
            "code": "wrong_unit",
            "message": "'pounds' is not a unit a load can have.",
            "value": "pounds",
            "expected": "unit of the load",
            "allowed": [
                "kg",
                "lb",
                "level"
            ]
        },
        {
            "path": "/plan/sessions/0/sets/1/exercise",
            "code": "unknown_reference",
            "message": "'wger:pullup' is not in the catalog of exercise entries. Use one of the allowed references.",
            "value": "wger:pullup",
            "expected": "catalog reference written as namespace:id",
            "allowed": [
                "wger:squat",
                "wger:bench-press",
                "local:weighted-pull-up",
                "local:dead-hang",
                "local:farmers-carry"
            ]
        }
    ]
}
```

How to react to each code:

| Code | Meaning | What to do |
|---|---|---|
| `invalid_json` | The text is not JSON. | Send one valid JSON object without comments or text around it. |
| `unsupported_schema_version` | `schemaVersion` is not one the app reads. | Write the format described here with `schemaVersion` 1. Do not just change the number. |
| `missing_field` | A required field is absent. `expected` names it; `path` is the object that lacks it. | Add the field. |
| `unknown_field` | The object has no such field. `allowed` lists its fields. | Remove it or use the right name. Do not move the content into a free-text field unless it is a note. |
| `wrong_type` | The value has the wrong JSON type. | Write the type named in `expected`, e.g. seconds as an integer, not `"5 min"`. |
| `invalid_value` | Right type, value out of range or not in the list. | Choose from `allowed` or stay within `expected`. |
| `unknown_reference` | The reference does not exist: a catalog entry, a strength template, a phase key or a `parent`. | Use an entry from `allowed`. If nothing fits, ask the user to create the exercise, ability, goal or template in the app; do not invent an ID. |
| `unknown_entity` | A patch operation names a key the plan does not have. | Use a key from `allowed`, or `add` the object if it is meant to be new. Check that `baseRevision` is the export you worked from. |
| `duplicate_id` | The key is used twice for the same object type, or an `add` uses an existing key. | Give the new object its own key, or use `set` to change the existing one. |
| `wrong_unit` | The unit does not exist or does not fit the exercise. | Use a unit from `allowed`. Convert the value if you change the unit. |
| `invalid_combination` | Fields that exclude each other: `steps` with `sets`, `count` on an `interval`, `reps` on a timed exercise, `strengthTemplateId` on a quota that is not `strength`, `sport` on a quota that is not `endurance`. | Keep the fields that fit the `type` or the measurement profile; `expected` says which. |
| `impossible_window` | `earliest` is after `latest`, `localDate` is outside the `window`, a session has `fixedDate` and a `window`, or a quota's `validUntil` is before its `validFrom`. | Move the date into the window, widen the window in the same document, or drop one of the two. |
| `cycle` | A step is nested inside itself through its `parent`. | Give the step a `parent` that leads up to a session. |
| `nesting_too_deep` | More than two levels of repeat groups. | Flatten the structure. |

Fix every reported place and send the complete document again. The paths refer to the document that
was rejected, so do not reuse them after changing the document.

## Versions

`schemaVersion` is the major version. The app rejects versions it does not know instead of guessing.
Within version 1 no field will change its meaning. Version 1 may gain optional objects and fields;
documents without them stay valid and mean the same.

Additions within version 1:

- 2026-12-13: `quotas` (weekly quotas) and the catalog section `strengthTemplates`. An app version
  from before this addition rejects a document that contains `quotas` with `unknown_field`; leave
  the list out entirely (also an empty one) for such a version.

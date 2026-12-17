# Athlete strength data format, version 1

This document describes how the Athlete app exports and imports strength training data (spec 3.2, 4):
workouts with their sets, notes and corrections, templates, and the user's own exercises. A human or an AI
assistant can read an export, and can write templates or workouts for the app to import. The
machine-readable counterpart is [`strength-v1.schema.json`](strength-v1.schema.json). The schema covers
structure; the app also checks content (references, ids, units, measurement profiles) and answers with errors in the
same form as the [plan exchange](plan-format.md#errors).

The example in this document is the file the app's tests run against
(`core/strength/src/test/resources/strength/example.json`).

Where it is in the app: *Profile → Strength data*. Export writes JSON (for exchange) or CSV (for reading in a
spreadsheet); import reads JSON. A full backup (see [backup-format.md](backup-format.md)) contains the strength
tables too; this format is for exchange, not for backups.

## Rules

- **JSON only**, one object, UTF-8, no comments.
- **Exercise references** are written `namespace:id`, as in the plan exchange. `athlete:` are the exercises
  shipped with the app, `local:` the user's own. Use only references from the `catalog` section of an export, or
  `local:` exercises defined in the same document. Do not invent references.
- **Ids are identity.** Workouts, exercise entries, sets and corrections have an `id`; the app creates UUIDv7
  values. Templates have an `id` that may be readable (`upper-a`). Ids are 1 to 64 characters: lower-case letters,
  digits, `.`, `_`, `-`, starting with a letter or digit. An id is unique among its kind in the whole document;
  entry and set ids share one namespace because corrections address both.
- **Import is all or nothing.** If anything is wrong, nothing is stored and the app shows an error report.
- **Importing again changes nothing.** An object whose id already exists in the app with the same content is
  skipped. The same id with *other* content is a `conflict`: nothing is imported, because merging is the user's
  decision (spec 4). Give a new object a new id.
- **Free text is only text.** `note` and `instructions` are shown and never interpreted.
- **Leave out what you do not set.** Optional fields are omitted; `false` flags are omitted on export.
- **Unknown fields are errors.**
- **Times** are UTC instants such as `2026-11-30T17:05:04Z` (milliseconds allowed). A workout also has the IANA
  `timeZone` and the `localDate` of its start (spec 3.3); the training day is the `localDate`.
- **Numbers**: decimal point. Loads have at most three decimals and are stored exactly (`42.5`, `1.25`).

## Document

| Field | Required | Meaning |
|---|---|---|
| `format` | yes | Always `athlete-strength`. |
| `schemaVersion` | yes | Always `1`. Other versions are rejected. |
| `exported` | no | When the app wrote the file. Ignored on import. |
| `exercises` | no | The user's own exercises (below). |
| `templates` | no | Templates (below). |
| `workouts` | no | Workouts (below). |
| `catalog` | no | Written on export: every exercise with `ref`, `name`, `names` per language, `profile`, `requires`, `loadUnits`, `loadConvention`, muscles, `variantOf` and its `instructions` per language, each with `text`, `source`, `author`, `licence` and `link` (spec 4: every passed-on text carries its source and licence). Ignored on import. |

### Own exercise (`exercises`)

| Field | Required | Meaning |
|---|---|---|
| `ref` | yes | `local:<id>`. |
| `name` | yes | Name, at most 200 characters. |
| `profile` | yes | Measurement profile, see below. Decides the fields of every set. |
| `loadConvention` | no | `total` (default) or `per_side`: the load is that of one of two implements, e.g. one dumbbell. |
| `primaryMuscles`, `secondaryMuscles` | no | Lists of `chest`, `back`, `shoulders`, `biceps`, `triceps`, `forearms`, `core`, `lower_back`, `glutes`, `quadriceps`, `hamstrings`, `calves`. Used only for the weekly count of working sets: primary counts as direct, secondary as indirect. |
| `equipment` | no | Free text. |
| `variantOf` | no | Reference of the exercise this one is a variant of. Comparisons stay per exercise. |
| `instructions` | no | Free text, the user's own. |
| `archived` | no | `true` hides it from pickers; its sets stay. |
| `created` | no | Creation time; the import time if left out. |

### Measurement profiles

The same profiles as in the plan exchange. They decide which fields a set or template line has.

| Profile | Required in a set | Load | Not allowed |
|---|---|---|---|
| `weight_reps` | `reps` | optional, `kg` or `lb` | `durationSeconds`, `distanceMeters` |
| `bodyweight_reps` | `reps` | optional added load, `kg` or `lb`; **negative = assistance** | `durationSeconds`, `distanceMeters` |
| `reps` | `reps` | none | `durationSeconds`, `distanceMeters`, `load` |
| `time` | `durationSeconds` | none | `reps`, `distanceMeters`, `load` |
| `weight_time` | `durationSeconds` | optional, `kg` or `lb` | `reps`, `distanceMeters` |
| `distance_weight` | `distanceMeters` | optional, `kg` or `lb` | `reps`, `durationSeconds` |
| `distance_time` | `distanceMeters` | none | `reps`, `load` |
| `machine_level` | `reps` | optional, unit `level` (never converted to kg) | `durationSeconds`, `distanceMeters` |

A `load` is `{"value": number, "unit": "kg" | "lb" | "level"}`. Pounds are converted to kilograms on import
(1 lb = 0.45359237 kg, rounded to the gram); exports always write `kg`. A body weight is a load in `kg` or `lb`.

### Template (`templates`)

| Field | Required | Meaning |
|---|---|---|
| `id` | yes | Key, e.g. `upper-a`. |
| `name` | yes | Name. |
| `note` | no | Free text. |
| `archived` | no | Hidden from the start list. |
| `created` | no | Creation time; the import time if left out. |
| `exercises` | no | Lines in order: `exercise` (reference, required), `sets` (1 to 50, required), `superset` (group number, see below), the starting values `load`, `reps`, `durationSeconds`, `distanceMeters` as the profile allows (none is required), `note`. |

In a workout each set row is pre-filled with the values of the same set last time; the template's values are used
only when the exercise has no last time.

### Workout (`workouts`)

| Field | Required | Meaning |
|---|---|---|
| `id` | yes | |
| `state` | no | `finished` (default) or `active`. At most one workout is `active` in the app. |
| `start` | yes | UTC start. |
| `end` | no | UTC end, not before `start`. |
| `timeZone` | yes | IANA zone, e.g. `Europe/Berlin`. |
| `localDate` | yes | Training day `YYYY-MM-DD` in `timeZone`. |
| `template` | no | Id of the template it was started from. |
| `note` | no | Note on the workout. |
| `bodyWeight` | no | Body weight entered for this workout. |
| `manual` | no | `true` if the workout was entered afterwards rather than trained live. |
| `corrections` | no | Corrections of the workout itself: the effort rating `rpe` (below). |
| `exercises` | no | Exercise entries in order (below). |

An exercise entry has `id`, `exercise` (reference), optionally `superset`, `note` (the note on this exercise in
this workout, spec 3.2), `sets` in order and `corrections` of the entry. When repeating a workout, optional
`sourceEntry` is the key of the earlier exercise entry chosen for comparison. This hint can refer to an entry
that has since been deleted. Only a matching exercise in a different, finished workout supplies values.

**Supersets** are a grouping, not a set type: consecutive entries with the same `superset` number belong together.
The app numbers groups 1, 2, … within a workout or template.

### Set

A set is stored exactly as it was confirmed and never changed (spec 1.2).

| Field | Required | Meaning |
|---|---|---|
| `id` | yes | |
| `confirmed` | yes | When it was confirmed; for `addedLater` sets, when it was entered. |
| `load`, `reps`, `durationSeconds`, `distanceMeters` | by profile | Measured values. |
| `rir` | no | Reps in reserve, 0 to 10 in half steps. Hidden in the app unless switched on. |
| `warmup`, `drop`, `failure` | no | Combinable properties. A `drop` part belongs to the set before it. |
| `addedLater` | no | Entered afterwards, e.g. a forgotten set (spec 3.3). |
| `corrections` | no | Corrections of this set (below). |

### Correction

Changes after confirming are corrections lying over the set: rows are only added, and taking one back sets
`revoked` instead of deleting it. The value of a field is that of the newest correction without `revoked`; without
one, the recorded value applies. "Newest" is the position in the list: each `corrections` list is written oldest
first, in the order the app stored the corrections, and is read back in that order. `created` is shown, but it does
not decide which correction applies, so a device clock that was set back cannot make an older correction win.

| Field | Required | Meaning |
|---|---|---|
| `id` | yes | |
| `field` | yes | See below. |
| `value` | yes | Text as below, or `null` to remove the value. |
| `created` | yes | When it was made. |
| `revoked` | no | When it was taken back. |

| `field` | On | `value` |
|---|---|---|
| `load` | set | Decimal in the profile's unit (kg or level), e.g. `"62.5"`. |
| `reps`, `durationSeconds`, `distanceMeters` | set | Whole number, e.g. `"7"`. |
| `rir` | set | `"2"` or `"2.5"`. |
| `flags` | set | `warmup`, `drop`, `failure` comma-separated in this order, or `""`. |
| `withdrawn` | set | `"true"`: the set does not count (a mis-confirmation or a set that did not happen); `"false"` puts it back. Pressing *Undo* right after confirming writes this. |
| `exercise` | entry | Reference of another exercise with the same profile, when the wrong one was picked. |
| `rpe` | workout | Rating of perceived exertion of the whole workout, a whole number `"0"` to `"10"`; `null` removes it. `created` is the time of rating (spec 3.9). |

## Example

A first import of one own exercise, one template and one workout with a superset (bench press and rows), decimal
loads, a set confirmed twice by mistake and withdrawn, a corrected rep count, a revoked load correction, a drop
part, a set with assistance (negative load) and a timed exercise.

<!-- file: example.json -->
```json
{
  "format": "athlete-strength",
  "schemaVersion": 1,
  "exported": "2026-12-11T09:00:00Z",
  "exercises": [
    {
      "ref": "local:weighted-pull-up",
      "name": "Weighted pull-up",
      "profile": "bodyweight_reps",
      "loadConvention": "total",
      "primaryMuscles": ["back"],
      "secondaryMuscles": ["biceps"],
      "equipment": "dip belt",
      "variantOf": "athlete:pull-up",
      "instructions": "Plate on a dip belt, full hang at the bottom.",
      "created": "2026-11-20T18:00:00Z"
    }
  ],
  "templates": [
    {
      "id": "upper-a",
      "name": "Upper A",
      "note": "Bench and rows as a superset.",
      "created": "2026-11-20T18:05:00Z",
      "exercises": [
        {"exercise": "athlete:bench-press", "superset": 1, "sets": 3, "load": {"value": 42.5, "unit": "kg"}, "reps": 8},
        {"exercise": "athlete:barbell-row", "superset": 1, "sets": 3, "load": {"value": 40, "unit": "kg"}, "reps": 8},
        {"exercise": "local:weighted-pull-up", "sets": 3, "load": {"value": 2.5, "unit": "kg"}, "reps": 5},
        {"exercise": "athlete:plank", "sets": 2, "durationSeconds": 45, "note": "Stop when the hips sag."}
      ]
    }
  ],
  "workouts": [
    {
      "id": "0194f7a0-0000-7000-8000-00000000a001",
      "state": "finished",
      "start": "2026-11-30T17:00:00Z",
      "end": "2026-11-30T17:50:00Z",
      "timeZone": "Europe/Berlin",
      "localDate": "2026-11-30",
      "template": "upper-a",
      "note": "Short on sleep.",
      "bodyWeight": {"value": 78.4, "unit": "kg"},
      "exercises": [
        {
          "id": "0194f7a0-0000-7000-8000-00000000e001",
          "exercise": "athlete:bench-press",
          "superset": 1,
          "note": "Grip one finger wider.",
          "sets": [
            {"id": "0194f7a0-0000-7000-8000-00000000f001", "confirmed": "2026-11-30T17:01:00Z", "load": {"value": 20, "unit": "kg"}, "reps": 10, "warmup": true},
            {"id": "0194f7a0-0000-7000-8000-00000000f002", "confirmed": "2026-11-30T17:05:00Z", "load": {"value": 42.5, "unit": "kg"}, "reps": 8},
            {
              "id": "0194f7a0-0000-7000-8000-00000000f003",
              "confirmed": "2026-11-30T17:05:04Z",
              "load": {"value": 42.5, "unit": "kg"},
              "reps": 8,
              "corrections": [
                {"id": "0194f7a0-0000-7000-8000-00000000c001", "field": "withdrawn", "value": "true", "created": "2026-11-30T17:05:06Z"}
              ]
            },
            {"id": "0194f7a0-0000-7000-8000-00000000f004", "confirmed": "2026-11-30T17:09:00Z", "load": {"value": 32.5, "unit": "kg"}, "reps": 6, "drop": true, "failure": true}
          ]
        },
        {
          "id": "0194f7a0-0000-7000-8000-00000000e002",
          "exercise": "athlete:barbell-row",
          "superset": 1,
          "sets": [
            {"id": "0194f7a0-0000-7000-8000-00000000f005", "confirmed": "2026-11-30T17:07:00Z", "load": {"value": 41.25, "unit": "kg"}, "reps": 8, "rir": 2},
            {
              "id": "0194f7a0-0000-7000-8000-00000000f006",
              "confirmed": "2026-11-30T17:11:00Z",
              "load": {"value": 41.25, "unit": "kg"},
              "reps": 8,
              "corrections": [
                {"id": "0194f7a0-0000-7000-8000-00000000c002", "field": "reps", "value": "7", "created": "2026-11-30T18:30:00Z"},
                {"id": "0194f7a0-0000-7000-8000-00000000c003", "field": "load", "value": "45", "created": "2026-11-30T18:31:00Z", "revoked": "2026-11-30T18:31:30Z"}
              ]
            }
          ]
        },
        {
          "id": "0194f7a0-0000-7000-8000-00000000e003",
          "exercise": "local:weighted-pull-up",
          "sets": [
            {"id": "0194f7a0-0000-7000-8000-00000000f007", "confirmed": "2026-11-30T17:20:00Z", "load": {"value": 2.5, "unit": "kg"}, "reps": 5},
            {"id": "0194f7a0-0000-7000-8000-00000000f008", "confirmed": "2026-11-30T17:24:00Z", "load": {"value": -10, "unit": "kg"}, "reps": 7}
          ]
        },
        {
          "id": "0194f7a0-0000-7000-8000-00000000e004",
          "exercise": "athlete:plank",
          "sets": [
            {"id": "0194f7a0-0000-7000-8000-00000000f009", "confirmed": "2026-11-30T17:40:00Z", "durationSeconds": 52}
          ]
        }
      ]
    }
  ]
}
```

## CSV

*Export sets as CSV* writes one row per set, for reading in a spreadsheet; it is not read back. UTF-8,
comma-separated, header row, decimal point, CRLF line ends, fields with commas, quotes or line breaks quoted as in
RFC 4180, an empty field is "no value". Values are those in force after corrections; withdrawn sets are included
with `withdrawn` = 1. A text field that starts with `=`, `+`, `-`, `@`, tab or carriage return and is not a number
gets a leading `'`, so a spreadsheet does not run it as a formula; numbers such as `-1.5` are written unchanged.

| Column | Meaning |
|---|---|
| `workout_id`, `local_date`, `start_utc`, `time_zone` | The workout. |
| `exercise`, `exercise_name` | Reference and name (in the app language for built-in exercises). |
| `superset` | Group number or empty. |
| `exercise_position`, `set_position` | Position of the entry in the workout and of the set in the entry, from 1. |
| `load`, `load_unit` | Load and `kg` or `level`. |
| `reps`, `duration_s`, `distance_m`, `rir` | Values. |
| `warmup`, `drop`, `failure`, `withdrawn`, `added_later` | 1 or 0. |
| `corrected` | Fields changed by a correction, space-separated. |
| `confirmed_utc` | When the set was confirmed. |
| `exercise_note` | Note on the exercise in this workout. |

## Errors

A rejected document changes nothing. Errors have the form of the plan exchange: `path` (JSON Pointer into the
document as sent), `code`, `message`, `value`, `expected`, `allowed`.

| Code | Meaning | What to do |
|---|---|---|
| `invalid_json` | The text is not JSON. | Send one valid JSON object. |
| `unsupported_schema_version` | `schemaVersion` is not 1. | Write this format with `schemaVersion` 1. |
| `missing_field` | A required field is absent; for a set, a field its profile requires. | Add it. |
| `unknown_field` | No such field here. `allowed` lists the fields. | Remove it or use the right name. |
| `wrong_type` | Wrong JSON type. | Write the type in `expected`. |
| `invalid_value` | Value out of range, malformed time, date, zone or id, or a negative load outside `bodyweight_reps`. | Stay within `expected`. |
| `unknown_reference` | The exercise reference is not in the catalog. | Use one from `allowed`, or define the `local:` exercise in `exercises`; do not invent one. |
| `duplicate_id` | An id is used twice in the document. | Give each object its own id. |
| `wrong_unit` | The load unit does not fit the exercise. | Use one from `allowed`. |
| `invalid_combination` | A field the profile does not have, e.g. `reps` on a `time` exercise. | Keep the fields of the profile. |
| `conflict` | The app already has this id with other content, or a second `active` workout. | Use a new id for a new object, or leave the object out. |

## Versions

`schemaVersion` is the major version. Within version 1 no field changes its meaning; new optional fields may be
added and are listed here.

- 1.1 (2026-12): optional `corrections` on a workout, with the field `rpe` (effort rating of the workout). Older
  files are read unchanged; an older app rejects a file that uses it with `unknown_field`.

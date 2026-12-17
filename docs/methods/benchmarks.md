# Method sheet: benchmarks

Spec 3.4 ("Benchmarks sind frei definierbare Tests mit Aufbau, Seite, Ausrüstung, Abbruchbedingung,
Messrichtung und Protokollversion … sie vergleichen nur Versuche derselben Fassung"). Reference implementation:
`core/training` (`Benchmarks.kt`); the worked example below is the unit test `BenchmarksTest.workedExample`. Stored
in Room version 9 (tables `benchmark`, `benchmark_version`, `benchmark_result`).

There is nothing to estimate: a benchmark is your own test, and the app only keeps its protocol and results in
order.

## Definition

| Field | Changeable later | Note |
|---|---|---|
| Name, abilities, archived | yes | abilities are free identifiers, e.g. from the plan |
| Unit (e.g. s, cm, kg) | no | |
| Direction: higher or lower is better | no | |
| Protocol: setup, side, equipment, stop condition | creates a new version | setup and stop condition are required; side and equipment optional |

Text is trimmed; an empty optional field is "not given". A changed protocol (after trimming) is a new **version**
numbered 1, 2, …; the newest is current. The result form names the selected version so a past attempt can be added
to the version it was taken under. Results keep that version.

## History and best so far

- The history of a version lists its results by date, then by entry order. Results of other versions are never
  part of it and are never compared with it.
- A result is the **best so far** when it is the first of the version or **strictly** better than every earlier
  one in the given direction. An equal value is not a new best; the earlier one stays best.
- The best of a version is the last result marked best so far.

## Worked example

"Hängen", unit s, higher is better. Version 1: bar 3 cm, arms straight, both sides, chalk, stop when the grip
opens. Version 2 changes only the bar to 4 cm.

| Date | Version | Value | Best so far |
|---|---|---|---|
| 2027-01-04 | 1 | 38 s | yes (first) |
| 2027-01-11 | 1 | 41.5 s | yes |
| 2027-01-18 | 1 | 40 s | no |
| 2027-01-25 | 2 | 33 s | yes (first of version 2, although 41.5 was higher under version 1) |
| 2027-02-01 | 2 | 35.5 s | yes |

Best of version 1: 41.5 s; best of version 2: 35.5 s. A result row pointing at an unknown version is left out. With
"lower is better" the same version 1 gives best so far yes, no, no (38 s stays best).

## Limits

The app does not check that a test was carried out as the protocol says, and it does not convert between versions.

## Phase conditions

A [plan rule](../formats/plan-format.md) selects one benchmark ID and protocol version. For a lower bound,
compare the maximum recorded result with the target using ≥. For an upper bound, compare the minimum using ≤.
The selected comparison controls this check. The benchmark direction supplies its initial value in the editor.
All attempts of that version count, including earlier phases. In the example above, a target of at least
41.5 s is reached for version 1 even after the 40 s attempt. Version 2 remains below that target.
A missing benchmark, missing version or empty series leaves the condition open. Athlete recalculates the
display from the current results. The user decides when to change phase.

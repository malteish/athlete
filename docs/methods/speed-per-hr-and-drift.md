# Method sheet: speed per heart rate and drift

Method sheet in the sense of spec 3.9 ("Geschwindigkeit je Herzfrequenz und Drift"). Reference implementation:
`core/training` (`Efficiency.kt`); the worked example below is the unit test `EfficiencyTest.workedExample_byHand`.
Background: research report [01](../research/01-endurance-physiology.md), sections 2.5, 4.10 and 4.12.

| Part | Version | Constant |
|---|---|---|
| Steady section, quotient, drift | 1 | `EfficiencyParams.VERSION` |

No rating bands: the practitioner thresholds for decoupling (e.g. "< 5 %") have no validation study and are not
shown.

## Inputs

| Input | Unit | Source |
|---|---|---|
| Heart rate | bpm | strap, valid values only |
| Position | accepted fixes of the track filter (streckenfilter v1) | outdoor sessions |
| Active intervals | – | start, pause, resume, stop |

## The steady section ("gleichmäßig" in numbers)

1. The **longest active interval** of the session, without its first **10 min** (warm-up). Trim any partial
   minute from the end so every part of the selected section contributes to the steadiness check.
2. At least **20 min** remain.
3. One accepted GPS segment covers the section, with the first and last fixes within **15 s** of the edges and
   no spacing above **15 s** (the track filter's gap). A break between GPS segments invalidates the section.
4. Mean speed at least **0.5 m/s**.
5. The section is cut into whole **1-min blocks**; the speeds of the blocks have a coefficient of variation
   (SD / mean) of at most **10 %**. A walk-run session, intervals or stops fail here.
6. Each half has valid heart rate for at least **90 %** of its time.

Excluded: warm-up, paused time, other active intervals, sessions without a track (indoor). Terrain is not
corrected: hills, wind and heat change the quotient. All numbers are product conventions, not study results.

## Figures

- Distance in a time range = sum of the straight lines between consecutive accepted fixes; a pair that straddles
  an edge counts in proportion to its time, so the two halves add up to the whole section.
- Heart rate of a range = time-weighted mean: a valid value holds until the next valid value within 5 s.
- **Quotient** = speed in m/min ÷ heart rate in bpm = metres per heartbeat.
- **Drift** = 100 × (quotient second half / quotient first half − 1). A negative value means less speed per
  heartbeat in the second half.

## Worked example (with a gap)

Active 0–40 min, 3.0 m/s throughout, fixes every 5 s. Heart rate every 5 s: 140 bpm until 25 min, 150 bpm after;
the values at 30:05, 30:10 and 30:15 are missing (20 s without a value).

| | First half 10–25 min | Second half 25–40 min |
|---|---|---|
| Distance | 2700 m | 2700 m |
| Speed | 180 m/min | 180 m/min |
| Heart rate | 140 bpm | 150 bpm |
| Heart-rate coverage | 900 / 900 s = 100 % | 880 / 900 s = 97.8 % (the 20 s gap) |
| Quotient | 180 / 140 = 1.2857 m/beat | 180 / 150 = 1.2000 m/beat |

Whole section: mean heart rate = (900 × 140 + 880 × 150) / (900 + 880) = 144.9438 bpm. Its quotient is
180 / 144.9438 = **1.2419 m per beat**. Drift = 100 × (1.2000 / 1.2857 − 1) = **−6.67 %**: in the second half
the same speed needed more beats. Block speeds are all 3.0 m/s, coefficient of variation 0 %.

Refused cases (unit tests): speed alternating 2 and 4 m/s by minute (not steady), 29 min active (too short),
a 20 s hole in the fixes (GPS gap), 2 min without heart rate in the second half (too little heart rate).

## Limits

Cardiac drift rises with heat, dehydration and duration, so a change in drift is not specific to fitness. The
quotient depends on terrain and surface. The app displays it on each session. The across-session comparison
described in spec 3.9 is the view [speed at similar heart rate](speed-at-similar-hr.md).

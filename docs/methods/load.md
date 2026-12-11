# Method sheet: load (subjective load, TRIMP, short and long average)

Method sheet in the sense of spec 3.9 ("Last"). Reference implementation: `core/training` (`Load.kt`); the worked
examples below are the unit tests `LoadTest.workedExample_averages`, `LoadTest.workedExample_trimp` and
`LoadTest.trimpWithGapIsNotGiven`. Background and sources: research report [01](../research/01-endurance-physiology.md),
sections 4.1, 4.5 and 4.7.

| Part | Version | Constant |
|---|---|---|
| Subjective load, TRIMP, averages | 1 | `LoadParams.VERSION` |

The app shows load; it does not predict performance, fatigue or injury and shows no traffic light (spec 3.7, 10).
Subjective load and TRIMP are **two separate series and are never added**. An average is always computed from one
series.

## Subjective load

| Input | Unit | Allowed |
|---|---|---|
| Rating of perceived exertion (Belastungsempfinden) | 0–10, whole, labelled anchors | as entered after the session or later |
| Duration | minutes | endurance: the session's active time; strength: start to end of the finished workout |
| Time of rating | UTC | stored with the correction row that holds the rating |

**Subjective load = rating × minutes**, in arbitrary units (AU), once per session (Foster et al. 2001,
*J Strength Cond Res* 15:109). The duration includes rests between steps and sets and excludes explicitly paused
sections, so it is the session's active time. A session without a rating has no subjective load. The time the
rating was entered is shown next to the value ("bewertet am …"), because a rating given days later is a different
measurement from one given 30 minutes after the session.

**Strength workouts** have a rating too: after finishing (or later) the workout screen offers the same 0–10 scale.
It is stored as a correction row on the workout (field `rpe` in the strength format), so its time is the time of
rating and a change can be revoked. The duration is the time from start to end of the finished workout: it includes
the rests between sets, and a strength workout has no explicit pause to take out (spec 3.9). A workout still active
has no subjective load. Example (`LoadTest.workedExample_strengthWorkout`; storage and exchange in `StrengthTest.workoutRatingIsACorrectionOnTheWorkoutAndSurvivesTheExchange`): a
workout from 17:00 to 17:50, rated 6 and later corrected to 7, gives 7 × 50 = **350 AU**, with the time of the
second rating shown. Endurance and strength loads of one day add up in the subjective series, since both are the
same measure (rating × minutes). TRIMP needs heart rate and stays an endurance series.

## TRIMP (Banister), optional

Off by default; switched on in the load settings with a choice of coefficients.

| Input | Unit | Allowed |
|---|---|---|
| Heart rate | bpm, about 1 per second | valid values in active time |
| Resting and maximum heart rate | bpm | from the zone set the session uses (see the zones sheet); both plausible (rest 30–100, maximum 120–230, maximum ≥ rest + 40) and the maximum *entered*, not estimated |
| Coefficients | – | 0.64 / 1.92 (men) or 0.86 / 1.67 (women), chosen by the user |

TRIMP = Σ Δt · HRr · a · e^(b · HRr), Δt in minutes, HRr = (HR − rest) / (max − rest), limited to 0…1.

- This is cumulative TRIMP with Banister's weights. The original session calculation applies the weight to the
  session-mean HR reserve fraction. The cumulative method applies it per interval. Athlete uses valid HR sample
  pairs as the intervals. [García-Ramos et al. 2015](https://pubmed.ncbi.nlm.nih.gov/24942164/).
- Summed over pairs of valid values, with the rule of the zones sheet: a value holds until the next valid value if
  that follows within 5 s in the same active interval. Gaps are not filled.
- **Coverage:** TRIMP is given only when valid heart rate covers **at least 90 %** of active time (product
  convention); otherwise it says "zu wenig Herzfrequenz" with the coverage.
- The exponential weighting comes from a generic lactate curve of a small group, not from the person.
- **Cache.** Each session's TRIMP is kept in memory by session ID, last recorded sequence, active and elapsed time,
  resting and maximum heart rate, coefficients and method version (`TrimpKey`). The zone set selected for a session
  is checked each time, so changed anchors use a new key and ineligible anchors give no TRIMP. Correcting a note,
  distance or effort rating leaves TRIMP's inputs the same (`CacheTest`).

## Short and long average

| Input | Unit | Allowed |
|---|---|---|
| Load series | AU (subjective) or TRIMP | one at a time |
| Short and long period | days | 7 and 42 by default; 2–90 as a setting (product convention, spec 13) |
| Confirmed rest days | dates | set by the user |

Exponential average per day: A(today) = A(yesterday) + (load(today) − A(yesterday)) · k, with k = 1 − e^(−1/N)
(N = 7: k = 0.1331; N = 42: k = 0.0235).

- **Start value:** 0 on the day before the first day that has a session or a confirmed rest day.
- **Day kinds:** each day is one of *load* (sessions, all with a value), *rest* (confirmed rest day without a
  session: 0), *incomplete* (a session without a value in this series, e.g. no rating) or *no entry*. A day without
  an entry is never a rest day (spec 3.6).
- Because an exponential average needs a value every day, incomplete and no-entry days enter with the sum of the
  known values (0 for no entry). That is why both averages carry their **coverage**: the share of the last N days
  whose load is known (load or rest days). Days before the first day count as not known. The view shows the day kind
  of every day and the coverage next to each average.
- **Difference** short − long is shown as a descriptive figure; it is not a prediction of performance or fatigue.
  The acute:chronic ratio is not shown (spec 3.7).

## Worked example (with a gap)

Averages over subjective load, defaults 7 and 42 days. Monday 2027-01-04: run, rating 5, 60 min active → 300 AU.
Tuesday: confirmed rest day. Wednesday: nothing entered. Thursday: a session without rating. Friday: rating 7,
40 min → 280 AU.

| Day | Kind | Load | Short (7) | Long (42) | Short − long |
|---|---|---|---|---|---|
| Mon | load | 300 | 0 + 300 · 0.1331 = 39.937 | 0 + 300 · 0.0235 = 7.058 | 32.878 |
| Tue | rest | 0 | 39.937 · 0.8669 = 34.620 | 6.892 | 27.728 |
| Wed | no entry | (0) | 30.011 | 6.730 | 23.281 |
| Thu | incomplete | (0) | 26.016 | 6.572 | 19.444 |
| Fri | load | 280 | 26.016 + (280 − 26.016) · 0.1331 = 59.827 | 13.005 | 46.822 |

Coverage on Friday: 3 known days (Mon, Tue, Fri) of the last 7 → 43 %; of the last 42 → 7 %. The low coverage says
that the averages rest on few known days.

TRIMP: rest 50 bpm, maximum 190 bpm (entered), coefficients 0.64 / 1.92. Active 0–60 s; heart rate every 5 s,
120 bpm at 0–25 s and 155 bpm at 30–55 s.

| Pairs | Time | HRr | Per minute | Contribution |
|---|---|---|---|---|
| 6 at 120 bpm | 30 s | 70 / 140 = 0.50 | 0.50 · 0.64 · e^0.96 = 0.8357 | 0.4179 |
| 5 at 155 bpm | 25 s | 105 / 140 = 0.75 | 0.75 · 0.64 · e^1.44 = 2.0259 | 0.8441 |

TRIMP = **1.262**, coverage 55 s / 60 s = 92 % (the last value holds no time). Without the value at 45 s the pair
40 → 50 s is a 10 s gap, coverage falls to 45 / 60 = 75 % and TRIMP is not given.

## Not yet covered

- Edwards and Lucia TRIMP, hrTSS scaling, monotony and strain (research report 01) are not part of the spec.

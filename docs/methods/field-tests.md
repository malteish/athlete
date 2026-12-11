# Method sheet: field tests

Method sheet in the sense of spec 3.9 ("Tests"). Reference implementation: `core/training` (`FieldTests.kt`); the
worked examples are the unit tests in `FieldTestsTest`. Background and sources: research reports
[01](../research/01-endurance-physiology.md) (1.2, 2.2, 2.4) and [07](../research/07-ultra-ocr-return-to-run.md)
(Rockport).

Every test is **voluntary** and can be **cancelled at any time**; a cancelled test stores nothing and changes
nothing. A test that does not suit the person can be hidden from the list. The measured performance (time,
distance, heart rate) is always stored and shown; estimates are separate series per method. Only results that
concern zones (peak, 30-min time trial, talk test) **offer** a new zone set with the value; it is saved only after
confirmation, never automatically. No test result is a medical statement or a clearance to train.

| Test | Version | Stored as |
|---|---|---|
| Peak heart rate in a field test | 1 | `TestKind.HR_PEAK` |
| 30-min time trial | 1 | `TestKind.TIME_TRIAL_30` |
| Talk test | 1 | `TestKind.TALK` |
| Rockport walking test | 1 | `TestKind.ROCKPORT` |
| Cooper test | 1 | `TestKind.COOPER` |
| 2.4 km run | 1 | `TestKind.RUN_2400` |
| Critical speed | 1 | `TestKind.CRITICAL_SPEED` |

A result stores kind, method version, date, its inputs as entered, an optional session and a note.

## Peak heart rate in a field test

- **Protocol** (running, research report 01, 1.2): 15–20 min easy with strides; 3 min hard; 2–3 min easy; 2–3 min
  progressively faster uphill or on a track, the last 30–60 s as hard as possible. Only when healthy and rested.
- **Input:** a recorded session (heart rate, active time) and its sport.
- **Rule:** for every valid value, the mean of the valid values in the preceding 5 s (both endpoints inclusive)
  of the same active interval, if there are at least 3; the
  highest of these means, rounded to whole bpm. A single spike does not become the peak.
- **Name:** "beobachtete Spitze", never "HFmax": a field test may not reach the maximum.
- **Reference group, error:** none; it is a measurement of this session. The strap's own error applies.
- **Offer:** set it as the maximum of the sport's zone set.

Worked example: one value per second 180, 181, 182, 183, **200**, 183, 182, 181, 180, 179. The best 5-s mean ends
at the spike: (180 + 181 + 182 + 183 + 200) / 5 = 185.2 → **185 bpm** observed peak, not 200.

## 30-min time trial

- **Protocol** (Friel): warm up separately or at the start; then 30 min alone, as hard as can be held evenly, on a
  flat route or a repeatable loop; no race, no group. Sport and pacing matter: running and cycling values differ.
- **Input:** a recorded session; the test starts at an offset into the first active interval (default 0 min).
- **Rule:** the 30 min must lie in one active interval (a pause makes it invalid). Result = time-weighted mean heart
  rate of the **last 20 min**, valid heart rate covering at least **90 %** of them.
- **Meaning:** a protocol-specific estimator of the second threshold (LTHR). The rule has no direct validation
  study (research report 01, 2.2).
- **Offer:** set it, rounded, as threshold 2.

Worked example (with a gap): active 0–40 min, one value per second, 160 bpm until 20 min, 170 bpm after; nothing
received from 25:01 to 25:29. Window 10–30 min: 600 s at 160, 570 s at 170 (the pair 25:00 → 25:30 is a gap),
coverage 1170 / 1200 = 97.5 %; mean (600 · 160 + 570 · 170) / 1170 = 164.87 → **165 bpm**.

## Talk test

- **Protocol:** steps of 2–3 min, each a little faster. In the last 20 s of a step read the fixed text aloud:
  *„Ich laufe heute in ruhigem Tempo und kann diesen Satz ohne Mühe laut vorlesen. Mein Atem ist gleichmäßig, und
  ich muss keine Pause machen.“* Answer per step: **bequem / unsicher / nicht bequem**, and enter the heart rate at
  the end of the step.
- **Rule:** the heart rate of the last comfortable step before the first unsure or uncomfortable step.
  At least one step on each side of that transition is needed.
- **Reference group, error:** the app uses the last comfortable stage as a conservative cross-check. The first
  unsure stage was closest to the ventilatory threshold in the studies below. They do not report an individual
  error in bpm for the app's rule or validate its reading passage.
  [Persinger et al. 2004](https://pubmed.ncbi.nlm.nih.gov/15354048/),
  [Rodríguez-Marroyo et al. 2013](https://pubmed.ncbi.nlm.nih.gov/23007491/).
- **Offer:** set it as threshold 1.

Worked example: 120 bequem, 130 bequem, 140 bequem, 148 unsicher, 155 nicht bequem → **140 bpm** (step 3); first
unsure at 148 bpm. Unsure already in the first step: no result.

## Rockport walking test

- **Protocol** (Kline et al. 1987): walk one measured mile (1609.344 m) as fast as possible, without running.
  Enter heart rate at the end of the last quarter mile. The study monitored heart rate continuously and
  recorded it at each quarter-mile mark. [Kline et al. 1987](https://pubmed.ncbi.nlm.nih.gov/3600239/).
- **Inputs:** walking time (min:s), end heart rate (bpm), age (years), body weight (kg), coefficient for sex
  (1 for men, 0 for women, as in the equation).
- **Equations** (weight W in lb = kg · 2.2046, time T in min):
  relative VO2max = 132.853 − 0.0769 W − 0.3877 age + 6.315 sex − 3.2649 T − 0.1565 HR (ml/kg/min);
  absolute VO2max = 6.9652 + 0.0091 W − 0.0257 age + 0.5955 sex − 0.2240 T − 0.0115 HR (L/min).
  The two are separate series.
- **Reference group:** 343 adults aged 30–69 years. The estimate requires that age range and all equation inputs.
  The walking time is available on its own.
- **Error:** for the absolute equation, development r = 0.93, SEE 0.325 L/min, cross-validation r = 0.92,
  SEE 0.355 L/min. The relative equation has a reported development SEE of about 5 ml/kg/min. Fit people may
  walk too slowly for their capacity, which underestimates it.

Worked example: 15:30 min, 130 bpm, 40 years, 80 kg (176.37 lb), sex coefficient 1 → **39.1 ml/kg/min** and
**3.17 L/min**, walking time 15:30. Same at 25 years: only the walking time.

## Cooper test and 2.4 km run

- **Cooper:** run as far as possible in 12 min on a track; result: distance in m. **2.4 km:** run 2.4 km as fast as
  possible; result: time. Two separate series, because they measure different things (spec 3.9).
- No VO2max estimate is given in this version; the performance is the result.
- Worked example: 2800 m covered in 12 min gives a Cooper result of **2800 m**. A 2.4 km run entered as 10:30
  stores **630 s**, displayed as **10:30**.

## Critical speed

- **Protocol:** at least three maximal runs of different length between 2 and 20 min, on a track or flat route,
  rested, within about two weeks (e.g. 3, 7 and 12 min, or 1000, 2000, 3000 m).
- **Model:** the linear distance–time model d = CS · t + D′, least squares (Jones et al. 2019; Poole et al. 2016).
- **Rules:** at least 3 trials, each 120–1200 s and with a positive distance, durations at least 60 s apart.
- **Output:** CS (m/s and min/km), D′ (m), each trial's residual (measured − modelled distance), R² and the standard
  error of CS. No result without three usable trials.

Worked example: 1000 m in 200 s, 2000 m in 450 s, 3000 m in 720 s. Means t̄ = 456.67 s, d̄ = 2000 m;
Sxx = 135 266.7, Sxy = 520 000 → **CS = 3.844 m/s** (4:20 min/km), **D′ = 244.5 m**; residuals −13.3, +25.6,
−12.3 m; R² = 0.9995; standard error of CS 0.085 m/s.

## Not included

Passive VO2max estimates from everyday runs and the Conconi test (spec 3.9 "[Nicht]").

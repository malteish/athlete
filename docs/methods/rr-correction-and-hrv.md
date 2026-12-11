# Method sheet: RR correction and time-domain HRV

Method sheet in the sense of spec 3.9 for the HRV figures of a session (spec 3.8, 3.10) and the
morning measurement (spec 3.11, [its own sheet](morning-measurement.md)). Reference implementation: `core/hrv` (`RrCorrection.kt`, `Hrv.kt`); the
worked examples below are the unit tests `RrCorrectionTest.workedExampleWithMissedBeatAndGap`,
`RrCorrectionTest.belowFloorValueThatCompletesItsNeighbourIsAnExtraBeat` and
`MorningTest.aNoisyRecordingCannotHideItsArtefactsInShortStretches`; the synthetic breathing cases are
`RrPhysiologyTest`.

| Part | Version | Constant |
|---|---|---|
| RR correction | 4 | `RrCorrectionParams.VERSION` |
| HRV figures and rolling RMSSD | 2 | `HrvParams.VERSION` |

**RR correction version 4.** A lost-contact notification ends a segment even if it carries no RR intervals.
Only positive intervals can be merged, and merges and splits must leave intervals within the configured RR range.
A pair merged below the floor can no longer be selected for another correction by the classifier.

**HRV version 2.** Rolling windows use beat timestamps for membership even when receipt jitter puts an earlier
packet's beat timestamp after one from the next packet. Differences still use adjacent beats in recording order.

**Changes in RR correction version 3** (decided 2026-12-11): step 2 no longer compares each interval with a
fixed 20 % band around its local median. It uses the beat classification of Lipponen & Tarvainen (2019) with
thresholds that adapt to the recording, floored at a 20 % beat-to-beat change. Reason: the old rule treated
breathing as artefacts (see "Why version 3" below). Steps 1 and 3 are unchanged.

**Changes in RR correction version 2** (decided 2026-12-11):

1. Intervals in segments too short to analyse (`SHORT_SEGMENT`) count in the artefact share, in the numerator
   and the denominator, like removed impossible values already did. A noisy recording that falls apart into
   short pieces can no longer hide its artefacts by leaving them out.
2. An interval below `minRrMs` that, merged with its previous or next interval, lies within `relativeThreshold`
   of the local median is an extra beat (`EXTRA_MERGED`) instead of being removed with a segment break.
3. Display only: a share above 0 but below 0.1 % is shown as "< 0.1 %" instead of "0.0 %".

Earlier algorithm versions are not kept: figures are computed from the stored raw intervals, and stored morning results are
recomputed when a version changes.

Changing a default parameter or a rule below requires bumping the version and updating this sheet. The app
shows both versions under the HRV figures. HRV figures are computed when a session is viewed and are not
stored, so no stored summary has to be recomputed when a version changes.

## Inputs

| Input | Unit | Source |
|---|---|---|
| RR intervals | 1/1024 s, unsigned 16 bit, 0..n per notification | `hr_sample.rr_1024`, as the strap sent them |
| Receipt time of each notification | ms, session clock (UTC) | `hr_sample.utc_ms` |
| Skin contact | yes / no / not reported | `hr_sample.contact` |
| Active spans | ms, [start, end) | session events (start, pause, resume, stop, interruption) |

RR values are converted with `ms = raw × 1000 / 1024` and never rounded. A beat's time is the receipt time of
its notification minus the RR intervals that follow it in the same notification. The time is used for charts,
segmenting and windows only; the figures themselves use the interval lengths.

## Step 1: segments and exclusions

Received intervals are analysed in segments. Differences are never taken across a segment boundary. A segment
ends at:

| Event | What happens to the intervals |
|---|---|
| Notification outside the active spans (paused, interrupted) | not analysed (`INACTIVE`) |
| Notification with contact = no, even without intervals | ends the segment; any intervals are marked `NO_CONTACT` |
| Receipt gap: time since the last notification with RR, minus the RR intervals of this one, exceeds `gapToleranceMs` | none lost; a new segment starts |
| Interval above `maxRrMs` | removed (`REMOVED_IMPOSSIBLE`), counts as a correction |
| Interval below `minRrMs` that fits no neighbour (see below) | removed (`REMOVED_IMPOSSIBLE`), counts as a correction |

**Below the floor (version 2).** An interval below `minRrMs` is first compared with its neighbours: `med` is the
median of up to `medianHalfWindow` intervals on each side that are not themselves below the floor. If
\|RR[i] + RR[i−1] − med\| ≤ tol or \|RR[i] + RR[i+1] − med\| ≤ tol (tol = `relativeThreshold` × med), the two are merged as an
extra beat (`EXTRA_MERGED`, both count as changed) and the segment goes on; if both neighbours fit, the closer
sum wins, the next interval on a tie. Otherwise the interval is removed and ends the segment, as in version 1.
Since version 3 the neighbour may itself lie below the floor: at a high heart rate both parts of a split interval
do (400 ms arriving as 200 + 200, or 160 + 240), and they are merged instead of being removed with two segment
breaks. A second low value is paired with the one before it unless it fits its next neighbour strictly better.
From version 4, both values must be positive, the merged interval must be in range, and the merged pair is not
eligible for another correction.

A segment with fewer than `minSegmentBeats` intervals is too short to judge and is excluded (`SHORT_SEGMENT`):
its intervals are not analysed, but they count as artefacts in the share (version 2), and its time is reported as
excluded.

## Step 2: artefact detection and correction

Rule (introduced in version 3): beat classification after Lipponen & Tarvainen (2019, J Med Eng Technol 43:173–181,
doi:10.1080/03091902.2019.1640306), the method behind Kubios' automatic correction, with two floors and some
small additions described below. It works on each segment separately. A beat is only suspect if it changes
**abruptly** from the beat before: detection errors and ectopic beats do that, breathing does not.

**Series.** For each interval RR[i] of a segment:

| Series | Definition |
|---|---|
| medRR[i] | median of `medianWindow` = 11 intervals centred on i, RR[i] included (fewer at the segment ends) |
| dRR[i] | RR[i] − RR[i−1]; for the first interval RR[0] − medRR[0] |
| mRR[i] | RR[i] − medRR[i], doubled when negative (short beats weigh more, as in the paper) |
| th1[i] | max(`alpha` × QD of \|dRR\| over `thresholdWindow` = 91 intervals centred on i, `minBeatChange` × medRR[i]) |
| th2[i] | max(`alpha` × QD of \|mRR\| over the same window, `minMedianDeviation` × medRR[i]) |

QD is the quartile deviation (Q3 − Q1) / 2, with quartiles interpolated linearly between order statistics.
dRRn = dRR / th1. Beyond the segment end dRRn counts as 0.

**Decision, for i in order:**

1. \|dRRn[i]\| ≤ 1: normal, kept.
2. Ectopic pattern: S12 = max(dRRn[i−1], dRRn[i+1]) if dRRn[i] > 0, else the min. If dRRn[i] > 1 and
   S12 < −c1·dRRn[i] − c2, or dRRn[i] < −1 and S12 > −c1·dRRn[i] + c2: the interval is replaced by the median of
   up to `medianHalfWindow` intervals on each side (`LONG_REPLACED` / `SHORT_REPLACED` by its sign against
   medRR). For a compensatory pause (dRRn > 0) the short interval before it, the premature beat itself, is
   replaced too if it lies below its medRR and was not already classified.
3. Otherwise S22 = min(dRRn[i+1], dRRn[i+2]) if dRRn[i] ≥ 0, else the max. The interval is an artefact if it
   jumps up and comes back (dRRn > 1 and S22 < −1), jumps down and comes back (dRRn < −1 and S22 > 1), or lies far
   from the median (\|mRR[i]\| > 3·th2[i]). Then:

| Condition | Classification | Correction |
|---|---|---|
| jumped down, and \|RR[i] + RR[i+1] − medRR[i]\| < th2[i] | extra beat (noise split one beat) | RR[i] and RR[i+1] merged |
| RR[i] > medRR[i], k = round(RR[i]/medRR[i]) ∈ {2, 3} and \|RR[i]/k − medRR[i]\| < th2[i] | missed beat(s) | split into k equal intervals |
| otherwise | too long / too short | replaced by the median of up to `medianHalfWindow` neighbours on each side |

**Additions to the published method**, each because a synthetic case failed without it:

- **Floors.** Without them, a very regular series (all differences alike) has a quartile deviation of 0 and every
  small change becomes "abrupt"; and in a person with little beat-to-beat variation a deep breath looked like a
  short beat. `minBeatChange` = 20 % is inspired by the beat-to-beat criterion of Malik et al. (1989). Athlete
  scales the floor by the local median and can still include a smaller change as part of a pair correction.
  `minMedianDeviation` = 10 % keeps the median test and the tolerance for missed/extra beats from becoming
  tighter than ordinary breathing swings.
- **The beat after an artefact** is measured from the artefact's corrected value instead of the raw artefact.
  Otherwise the normal beat after a compensatory pause, whose large drop is only the pause's echo, could itself
  be judged ectopic.
- **Premature beat with its pause.** In a recording with large swings (slow breathing) the adaptive threshold is
  wide, and a moderately premature beat can stay below it while its pause does not; the pause's ectopic pattern
  then also corrects the premature beat.
- **Late beat (long-short).** If an ectopic drop follows a long interval and the two together make up two normal
  beats better than the drop and the next interval do, one beat was detected late: the long interval is replaced
  too (the mirror image of the premature beat with its pause).
- **Pause taken along.** A short beat whose next interval is long and makes up two normal beats with it
  (\|RR[i] + RR[i+1] − 2·medRR[i]\| < th2[i]) is corrected together with that pause. Measured from the corrected
  premature beat, the pause would otherwise sit right at the floor (at 400 ms, a beat 20 % early is followed by a
  pause only 20 % above the median) and stay.
- **Missed beats** are recognised by the median test as well as by the jump test, and a triple interval
  (k = 3, two beats missed) is split in three; the paper splits only in two.
- **Correction** by the local median instead of interpolation, as in version 2.
- **Segment edges and adjacent candidates.** The paper starts dRR at 0. Athlete starts it at the difference
  from the local median. The paper can nominate the next interval for the S2 test based on the next two
  differences. Athlete re-evaluates it during the sequential pass, using the corrected previous interval
  when available. The mirrored short-beat test follows the text and S2 figure. Equation 13 repeats the long condition.

**Limit of the floors during exercise.** At a high heart rate the beat-to-beat variation is a few milliseconds,
and the original adaptive threshold would be correspondingly tight. The 20 % floor keeps any single change below
a fifth of the interval: missed and extra beats and ectopic beats more than about 12 % early are still found
(`RrExerciseTest`), but a beat detected 10 % late (40 ms at 400 ms) is kept and raises RMSSD during exercise
noticeably (`RrExerciseTest.smallTimingErrorBelowTheFloorIsKept`). Exercise RMSSD is therefore less robust than
the resting measurement.

Not compared with NeuroKit2 or Kubios on recorded data; the published sensitivity and specificity apply to the
original method, not to this variant. Its behaviour on the synthetic cases is below.

Parameters (versions 3 and 4):

| Parameter | Value | Meaning |
|---|---|---|
| `minRrMs` | 300 ms | below: impossible (above 200 bpm) |
| `maxRrMs` | 3000 ms | above: impossible as a single interval, even a triple missed beat at 60 bpm |
| `gapToleranceMs` | 2000 ms | receipt time not explained by RR intervals before a new segment starts |
| `alpha` | 5.2 | threshold = alpha × quartile deviation (paper) |
| `thresholdWindow` | 91 | intervals the quartile deviation is taken over (paper) |
| `medianWindow` | 11 | intervals of the median filter medRR (paper) |
| `c1`, `c2` | 0.13, 0.17 | ectopic decision line (paper) |
| `minBeatChange` | 0.20 | floor of th1 as a fraction of medRR (Malik et al. 1989) |
| `minMedianDeviation` | 0.10 | floor of th2 as a fraction of medRR (product choice, see above) |
| `medianHalfWindow` | 5 | neighbours on each side for the replacement median and for merging a value below `minRrMs` |
| `relativeThreshold` | 0.20 | below-floor merge only: allowed deviation of the merged pair from the median |
| `minSegmentBeats` | 20 | shortest segment that is analysed |

### Why version 3

Version 2 flagged an interval when it differed by more than 20 % from the median of its ±5 neighbours. At rest,
breathing itself moves the interval (respiratory sinus arrhythmia, RSA: inhaling shortens it, exhaling lengthens
it), and that movement is exactly what RMSSD measures. Correcting it removes real variation and can make a good
measurement invalid. A user's recording showed a correction in the middle of a deep breath (1100 → 840 ms over a
few beats and back).

Synthetic 120 s recordings, about 55 bpm (1100 ms), mean over 50 random seeds each (`RrPhysiologyTest`,
`classificationReport`). Artefacts added: one missed beat, one extra beat (40/60 split), one ectopic beat 30 %
early with its compensatory pause, i.e. 5 received intervals that should be corrected.

| Case | Version 2: corrected (share) | Version 3: corrected (share) |
|---|---|---|
| Rest, RSA ±6.5 % at 14/min | 0 (0 %) | 0 (0 %) |
| One deep breath, 1100 → 820 ms over 4 beats and back over 4 | 1.0 (0.9 %) | 0 (0 %) |
| One deep breath −30 % over 3 beats, very little RSA (±1.5 %) | 1.9 (1.7 %) | 0 (0 %) |
| Slow breathing 6/min, ±15 % | 29.7 (27 %, invalid) | 0 (0 %) |
| Rest + the 3 artefacts | 5.0 (4.5 %) | 5.0 (4.5 %) |
| Deep breath + the 3 artefacts | 6.0 (5.5 %, invalid) | 5.0 (4.5 %) |
| Slow breathing + the 3 artefacts | 35.6 (32 %, invalid) | 5.0 (4.5 %) |

In version 3 every artefact was classified correctly (missed split, extra merged, ectopic pair replaced) in all
seeds, on all four backgrounds tested. Slow breathing is the worst case for version 2: at 6 breaths per minute
one breath spans about 9 beats, so the ±5-beat window reaches into the opposite half of the breath and the
median sits far from the peaks and troughs.

### How a deep breath changes the figures

One deliberate deep breath in the 120 s window, kept as it is (version 3), on the same synthetic recordings
(`RrPhysiologyTest.deepBreathEffectOnTheFigures`):

| | RMSSD | ln RMSSD | Mean HR |
|---|---|---|---|
| Normal RSA (±6.5 %) | 70.2 → 73.2 ms (+4 %) | 4.25 → 4.29 | 54.6 → 55.2 bpm |
| Very little RSA (±1.5 %) | 17.5 → 25.5 ms (+46 %) | 2.86 → 3.24 | 54.6 → 55.1 bpm |

A single deep breath hardly moves the resting heart rate (+0.5 bpm). Its effect on RMSSD depends on how much the
heart rate otherwise varies: small when breathing already moves it a lot, large when the series is otherwise
calm, because a few large differences dominate a root mean square. This is why the protocol asks for relaxed,
even breathing. A deep breath or a sigh is real physiology, not an artefact, so it is not corrected; a
measurement with one is valid but reads somewhat high.

## Step 3: figures

On the corrected series (NN) of all analysed segments:

- **RMSSD** = √( Σ (NN[j] − NN[j−1])² / D ), summed over neighbours within the same segment, D = number of such
  differences. As in Kubios, corrected intervals take part.
- **ln RMSSD** = ln(RMSSD in ms). It is absent when RMSSD is zero.
- **SDNN** = sample standard deviation (n − 1) of all NN of all segments.
- **Artefact share** = (changed + removed + not judgeable received intervals) / (received intervals in analysed
  segments + removed ones + those in too short segments) × 100. A merged extra beat counts as two changed
  intervals, a split missed beat as one. Intervals during pauses or without skin contact are in neither count.
  Shown with one decimal; a share above 0 but below 0.1 % reads "< 0.1 %".
- **Usable time** = Σ NN over analysed segments; **longest uninterrupted stretch** = the largest segment's Σ NN.

Coverage and validity rule (`HrvParams`, unchanged in version 2):

| Rule | Value | Status |
|---|---|---|
| Artefact share more than `maxArtifactPercent` (exactly 5 % is still valid) | 5 % | product convention (spec 3.11, 13), not a study result |
| Usable time below `minValidMs` | 60 s | shortest window with good agreement to 5 min at rest (Esco & Flatt 2014) |

Without any analysed segment (nothing received, or only stretches too short to judge) the reason shown is "no
stretch long enough" rather than "too many artefacts".

An invalid session shows "not valid" with the reason instead of RMSSD, ln RMSSD and SDNN.

**Rolling RMSSD.** Windows of `windowMs` = 60 s, started every `windowStepMs` = 10 s from each segment's start,
lying wholly inside one segment. A window holds the beats whose time lies in [start, end); its differences are
those between consecutive beats in recording order when both lie in the window. A window with more than 5 % corrected beats has no value
and is drawn as a gap. The value is placed at the window's middle.

## Limits

- During exercise RMSSD falls steeply with intensity and depends on pace, breathing and posture; a session value
  mixes all of that. It is mainly a signal-quality and curiosity figure (the app says so), not a recovery measure.
- SDNN over a session is dominated by heart-rate changes (warm-up, intervals) and grows with duration.
- No individual error is known. Polar H10 RR intervals agree closely with ECG (Gilgen-Ammann et al. 2019), but
  agreement says nothing about how well this correction rule handles a given recording.
- Genuine ectopic beats are treated like artefacts. The app makes no statement about heart rhythm (spec 3.11, 10).
- A missed beat at a very low heart rate is not repaired. Below 40 bpm (intervals above 1500 ms) a single missed
  beat already gives an interval above `maxRrMs` (3000 ms), which is removed as impossible and ends the segment
  instead of being split in two. Example: at 38.4 bpm (1562.5 ms, raw 1600) an exact double interval of 3125 ms
  (raw 3200) is removed; the beat counts as a correction and the stretches on either side are judged separately.
  Such resting heart rates occur in some well-trained people lying down; the ceiling is kept because an interval
  above 3 s is far more often a dropout than one heartbeat.

## Worked example (with an artefact and a gap)

Received, one interval per notification, each notification arriving when its interval ends:

1. Segment A: 62 beats alternating 1000 ms and 1062.5 ms (raw 1024 and 1088), except that beats 30 and 31 arrive
   as one interval of 2062.5 ms (raw 2112) — the strap missed a beat. 61 received intervals.
2. Then 10 s without any notification (radio dropout).
3. Segment B: 40 beats alternating 1000 ms and 1062.5 ms.

**Segments.** The first notification after the dropout arrives 11 s after the previous one but carries only
1 s of RR: 10 s are unexplained, more than 2 s, so segment A ends. Both segments have at least 20 intervals.

**Correction (version 3).** All beat-to-beat differences except two are ±62.5 ms, so their quartile deviation
is 0 and th1 is its floor, 20 % of medRR (200 or 212.5 ms). The ordinary differences (62.5 ms) stay below it.
The 2062.5 ms interval: medRR, the median of the 11 intervals centred on it (five of 1000, five of 1062.5 and
itself), is 1062.5 ms; dRR = 2062.5 − 1062.5 = 1000 ms, 4.7 × th1. No ectopic pattern (the difference before
it is +62.5 ms). It jumps up and the next difference comes back down (1000 − 2062.5 = −1062.5 ms, −5 × th1):
an artefact. k = round(2062.5 / 1062.5) = 2, and 2062.5 / 2 = 1031.25 lies 31.25 ms from medRR, within th2
(at least its floor of 106.25 ms): a missed beat, split into 1031.25 + 1031.25 ms. The next interval (1000 ms)
is measured from the corrected 1031.25 ms: a difference of 31.25 ms, normal.

**Artefact share.** 1 changed interval of 61 + 40 = 101 analysed: 0.99 % → valid.

**RMSSD.** Segment A (62 NN): 58 differences of ±62.5 ms, two of −31.25 ms (1062.5 → 1031.25 and 1031.25 → 1000)
and one of 0. Segment B (40 NN): 39 differences of 62.5 ms. The difference across the dropout is not taken.

```
Σ d² = 58 × 62.5² + 2 × 31.25² + 0 + 39 × 62.5² = 226 562.5 + 1 953.125 + 152 343.75 = 380 859.375 ms²
D    = 61 + 39 = 100
RMSSD = √(380 859.375 / 100) = 61.71 ms;  ln RMSSD = 4.1225
```

**SDNN.** Mean NN = 1031.25 ms (50 values of 1000, 50 of 1062.5 and the two halves of 1031.25); SDNN = 31.09 ms.

**Time.** Segment A Σ NN = 63 937.5 ms, segment B = 41 250 ms; usable 105.2 s ≥ 60 s; longest stretch 63.9 s.
The 10 s dropout is neither usable time nor bridged.

## Worked example (version 2: a value below the floor)

30 intervals of 1000 ms, then 250 ms and 750 ms (raw 256 and 768), then 30 more of 1000 ms.

**Below the floor.** 250 ms < 300 ms. Its plausible neighbours (five on each side, the 750 ms included) have the
median 1000 ms; tol = 200 ms. With the previous interval: 1000 + 250 = 1250 ms, 250 ms off: does not fit. With
the next: 250 + 750 = 1000 ms, 0 ms off: fits. The two are merged into one interval of 1000 ms (an extra beat),
and the segment goes on. Version 1 removed the 250 ms value and split the series into 30 + 31 intervals, and the
750 ms interval was then replaced by the median.

**Result.** One segment of 61 corrected intervals, all 1000 ms. 62 received intervals, 2 changed:
2 / 62 = 3.23 %.

## Worked example (version 2: short stretches count as artefacts)

A morning window of 70 s of clean 1000 ms beats, then ten pieces of 10 beats each, every piece after a 3 s
dropout (each dropout ends a segment).

- Analysed: one segment of 70 intervals, no corrections.
- Too short to judge: 10 × 10 = 100 intervals.
- Share = (0 + 100) / (70 + 100) = **58.8 %** → not valid. Version 1 left the pieces out and reported 0 % (valid),
  although more than half of the recording was unusable.

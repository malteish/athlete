# Method sheet: RR correction and time-domain HRV

Method sheet in the sense of spec 3.9 for the HRV figures of a session (spec 3.8, 3.10) and the
morning measurement (spec 3.11, [its own sheet](morning-measurement.md)). Reference implementation: `core/hrv` (`RrCorrection.kt`, `Hrv.kt`); the
worked examples below are the unit tests `RrCorrectionTest.workedExampleWithMissedBeatAndGap`,
`RrCorrectionTest.belowFloorValueThatCompletesItsNeighbourIsAnExtraBeat` and
`MorningTest.aNoisyRecordingCannotHideItsArtefactsInShortStretches`.

| Part | Version | Constant |
|---|---|---|
| RR correction | 2 | `RrCorrectionParams.VERSION` |
| HRV figures and rolling RMSSD | 1 | `HrvParams.VERSION` |

**Changes in RR correction version 2** (decided 2026-12-11):

1. Intervals in segments too short to analyse (`SHORT_SEGMENT`) count in the artefact share, in the numerator
   and the denominator, like removed impossible values already did. A noisy recording that falls apart into
   short pieces can no longer hide its artefacts by leaving them out.
2. An interval below `minRrMs` that, merged with its previous or next interval, lies within `relativeThreshold`
   of the local median is an extra beat (`EXTRA_MERGED`) instead of being removed with a segment break.
3. Display only: a share above 0 but below 0.1 % is shown as "< 0.1 %" instead of "0.0 %".

Version 1 is not kept: figures are computed from the stored raw intervals, and stored morning results are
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
| Notification with contact = no | not analysed (`NO_CONTACT`) |
| Receipt gap: time since the last notification with RR, minus the RR intervals of this one, exceeds `gapToleranceMs` | none lost; a new segment starts |
| Interval above `maxRrMs` | removed (`REMOVED_IMPOSSIBLE`), counts as a correction |
| Interval below `minRrMs` that fits no neighbour (see below) | removed (`REMOVED_IMPOSSIBLE`), counts as a correction |

**Below the floor (version 2).** An interval below `minRrMs` is first compared with its neighbours: `med` is the
median of up to `medianHalfWindow` intervals on each side that are not themselves below the floor. If
\|RR[i] + RR[i−1] − med\| ≤ tol or \|RR[i] + RR[i+1] − med\| ≤ tol (tol as in step 2), the two are merged as an
extra beat (`EXTRA_MERGED`, both count as changed) and the segment goes on; if both neighbours fit, the closer
sum wins, the next interval on a tie. Otherwise the interval is removed and ends the segment, as in version 1.

A segment with fewer than `minSegmentBeats` intervals is too short to judge and is excluded (`SHORT_SEGMENT`):
its intervals are not analysed, but they count as artefacts in the share (version 2), and its time is reported as
excluded.

## Step 2: artefact detection and correction

Rule: relative deviation from the local median. Each interval RR[i] of a segment is compared with the median
`med` of up to `medianHalfWindow` intervals on each side within the segment, RR[i] itself excluded (so a single
artefact cannot pull its own reference). With `tol = relativeThreshold × med`:

| Condition | Classification | Correction |
|---|---|---|
| \|RR[i] − med\| ≤ tol | normal | kept |
| RR[i] > med, k = round(RR[i]/med) ∈ {2, 3} and \|RR[i]/k − med\| ≤ tol | missed beat(s) | split into k equal intervals |
| RR[i] > med, otherwise | too long (e.g. compensatory pause after an ectopic beat) | replaced by med |
| RR[i] < med and \|RR[i] + RR[i+1] − med\| ≤ tol | extra beat (noise split one beat) | RR[i] and RR[i+1] merged |
| RR[i] < med, otherwise | too short (e.g. ectopic beat) | replaced by med |

Background and choice: the 20 % beat-to-beat criterion goes back to Malik et al. (1989); comparing with a local
median instead of the previous beat is more robust to steps in heart rate, and classifying missed and extra
beats by whether the halved interval or the merged pair fits the median follows the decision rules of
Lipponen & Tarvainen (2019, J Med Eng Technol 43:173–181, doi:10.1080/03091902.2019.1640306), without their
adaptive quartile-based thresholds. See research report 02, section 3.2 ("simpler fallback"). The simpler rule
was chosen because it can be explained in two sentences, checked by hand and does not fail on very regular
series where adaptive thresholds approach zero. Its sensitivity and specificity have not been measured against
an annotated reference in this project. Upgrading to the full Lipponen & Tarvainen classification would be
version 2.

Parameters (version 1):

| Parameter | Value | Meaning |
|---|---|---|
| `minRrMs` | 300 ms | below: impossible (above 200 bpm) |
| `maxRrMs` | 3000 ms | above: impossible as a single interval, even a triple missed beat at 60 bpm |
| `gapToleranceMs` | 2000 ms | receipt time not explained by RR intervals before a new segment starts |
| `medianHalfWindow` | 5 | intervals on each side for the local median (11-beat window minus itself) |
| `relativeThreshold` | 0.20 | allowed deviation from the local median |
| `minSegmentBeats` | 20 | shortest segment that is analysed |

## Step 3: figures

On the corrected series (NN) of all analysed segments:

- **RMSSD** = √( Σ (NN[j] − NN[j−1])² / D ), summed over neighbours within the same segment, D = number of such
  differences. As in Kubios, corrected intervals take part.
- **ln RMSSD** = ln(RMSSD in ms).
- **SDNN** = sample standard deviation (n − 1) of all NN of all segments.
- **Artefact share** = (changed + removed + not judgeable received intervals) / (received intervals in analysed
  segments + removed ones + those in too short segments) × 100. A merged extra beat counts as two changed
  intervals, a split missed beat as one. Intervals during pauses or without skin contact are in neither count.
  Shown with one decimal; a share above 0 but below 0.1 % reads "< 0.1 %".
- **Usable time** = Σ NN over analysed segments; **longest uninterrupted stretch** = the largest segment's Σ NN.

Coverage and validity rule (`HrvParams`, version 1):

| Rule | Value | Status |
|---|---|---|
| Artefact share more than `maxArtifactPercent` (exactly 5 % is still valid) | 5 % | product convention (spec 3.11, 13), not a study result |
| Usable time below `minValidMs` | 60 s | shortest window with good agreement to 5 min at rest (Esco & Flatt 2014) |

Without any analysed segment (nothing received, or only stretches too short to judge) the reason shown is "no
stretch long enough" rather than "too many artefacts".

An invalid session shows "not valid" with the reason instead of RMSSD, ln RMSSD and SDNN.

**Rolling RMSSD.** Windows of `windowMs` = 60 s, started every `windowStepMs` = 10 s from each segment's start,
lying wholly inside one segment. A window holds the beats whose time lies in [start, end); its differences are
those between consecutive beats both in the window. A window with more than 5 % corrected beats has no value
and is drawn as a gap. The value is placed at the window's middle.

## Limits

- During exercise RMSSD falls steeply with intensity and depends on pace, breathing and posture; a session value
  mixes all of that. It is mainly a signal-quality and curiosity figure (the app says so), not a recovery measure.
- SDNN over a session is dominated by heart-rate changes (warm-up, intervals) and grows with duration.
- No individual error is known. Polar H10 RR intervals agree closely with ECG (Gilgen-Ammann et al. 2019), but
  agreement says nothing about how well this correction rule handles a given recording.
- Genuine ectopic beats are treated like artefacts. The app makes no statement about heart rhythm (spec 3.11, 10).

## Worked example (with an artefact and a gap)

Received, one interval per notification, each notification arriving when its interval ends:

1. Segment A: 62 beats alternating 1000 ms and 1062.5 ms (raw 1024 and 1088), except that beats 30 and 31 arrive
   as one interval of 2062.5 ms (raw 2112) — the strap missed a beat. 61 received intervals.
2. Then 10 s without any notification (radio dropout).
3. Segment B: 40 beats alternating 1000 ms and 1062.5 ms.

**Segments.** The first notification after the dropout arrives 11 s after the previous one but carries only
1 s of RR: 10 s are unexplained, more than 2 s, so segment A ends. Both segments have at least 20 intervals.

**Correction.** The 2062.5 ms interval's neighbours (five on each side) are five of 1000 ms and five of
1062.5 ms, median 1031.25 ms; it deviates by 100 %. It is long, k = round(2062.5 / 1031.25) = 2 and
2062.5 / 2 = 1031.25 lies within 20 % of the median: a missed beat, split into 1031.25 + 1031.25 ms. No other
interval deviates by more than 20 % from its median (the largest deviation is 1000 vs. 1062.5, 5.9 %).

**Artefact share.** 1 changed interval of 61 + 40 = 101 analysed: 0.99 % → valid.

**RMSSD.** Segment A (62 NN): 58 differences of ±62.5 ms, two of 31.25 ms (1000 → 1031.25 and 1031.25 → 1062.5)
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

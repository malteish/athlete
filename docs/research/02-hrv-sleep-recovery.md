# 02 – Resting HRV, Resting Heart Rate, Sleep and Recovery/Readiness

Research strand 2 of 6 for the first specification. Scope: resting (not exercise) HRV, resting heart rate, sleep and recovery/readiness for one user with a Pixel 8 Pro (GrapheneOS) and a Polar H10 chest strap. All data is local only.

Status: research input, not a final spec. Claims are tagged:

- **[strong]**: several peer-reviewed studies or reviews agree.
- **[moderate]**: some peer-reviewed support, small samples or mostly one research group.
- **[weak/practice]**: practitioner convention, vendor documentation or expert opinion.
- **[unverified]**: comes from memory or secondary sources and I could not check it against the primary source during this research. Verify before you hard-code it.

---

## 0. Executive summary

| Topic | Recommendation | Class |
|---|---|---|
| Default measurement | Guided morning recording right after waking and after voiding the bladder. Same posture every day (supine by default, seated as an option). Free breathing. 60 s stabilisation, then 120 s of analysis (3 min in total). | MVP |
| Orthostatic test | An optional "supine 2–3 min → stand 2–3 min" protocol that reports supine and standing lnRMSSD/HR plus the HR peak after standing. | Later (cheap to add) |
| Nocturnal HRV/HR | Optional: overnight H10 recording (internal RR recording or BLE stream). Gives nocturnal RMSSD/HR and the lowest HR. | Later |
| Headline metric | lnRMSSD, shown to the user as RMSSD in ms. All statistics run on ln. | MVP |
| Secondary | Mean HR (= resting HR), artefact %, recording quality. | MVP |
| Advanced | SDNN, pNN50, SD1/SD2 + Poincaré plot, HF power (ln), RR tachogram, respiratory rate estimate. | MVP (advanced screen) / later |
| LF/HF | Do not show it as "sympatho-vagal balance". Omit it or show it in advanced only with a disclaimer. | Omit |
| Artefact handling | 3 stages: (1) range filter, (2) Lipponen & Tarvainen 2019 beat classification with correction, (3) quality gate. Reject a recording with more than 5 % corrected beats. Warn above 2 %. | MVP |
| Readiness logic | Transparent rule-based "traffic light" per marker: 7-day rolling lnRMSSD against a 60-day individual normal range, plus RHR and a wellness questionnaire. No single composite 0–100 score. | MVP |
| Resting HR | The morning-recording mean HR is primary. The nocturnal lowest 5-min mean is secondary once nocturnal recording exists. | MVP / later |
| Sleep | Manual sleep log (bed/wake time, quality 1–5, awakenings), duration, regularity and timing. Nocturnal HR/HRV from the H10 is optional. | MVP (log) / later (H10 night) |
| Sleep staging | Do not implement it. With this hardware and no validated open model, stages would be pseudo-precise. | Omit |
| Sleep/wake from H10 ACC+HR | Possible research-grade feature. | Later / experimental |
| Import | Health Connect read (if available on GrapheneOS), CSV import. | Later |
| Subjective wellness | A short daily questionnaire (McLean-style, 5 items) plus context flags (illness, alcohol, travel, menstrual phase, body weight). | MVP |

---

## 1. Resting HRV measurement protocol

### 1.1 Why the morning measurement is the standard

Daily monitoring of vagally mediated HRV in athletes rests on one premise. A short, highly standardised measurement right after waking reflects cardiac parasympathetic (vagal) activity well enough to track the response to training and life stress. This is the approach of Plews et al. (2012, 2013), Buchheit (2014), Flatt & Esco, and Altini's HRV4Training. **[strong]**

Main confounders to control are posture, time since waking, bladder state, breathing, caffeine/food, talking, movement and the previous night's alcohol. The rule is not to aim for the "perfect" condition. **Use the same condition every day**, because the user is compared only with themselves.

### 1.2 Posture

- **Supine.** Lowest HR and highest RMSSD. It is the easiest position right after waking. Caveat: in highly trained athletes with very low resting HR (roughly below 45–50 bpm), supine RMSSD can show **parasympathetic saturation**. RR intervals are long, and RMSSD no longer rises (or even falls) as vagal activity increases, so low values can be misread as fatigue (Plews et al. 2012/2013; Kiviniemi et al. 2004 reported the phenomenon). **[moderate]**
- **Seated.** Commonly used in smartphone studies (Flatt & Esco; HRV4Training lets the user choose). It slightly reduces the saturation problem and is more practical. **[moderate]**
- **Standing.** Less saturation and more sympathetic loading. It is more sensitive in some athletes (Schmitt et al. 2013) but noisier, and it requires stabilisation after standing up. **[moderate]**

**Recommendation:** let the user pick supine (default) or seated once during onboarding. Store the posture with every measurement and never mix postures in one baseline. Show a hint that suggests switching to seated or standing when resting HR is under ~45 bpm and RMSSD is very high (above ~150 ms) or behaves paradoxically. That hint is a heuristic, **[weak/practice]**.

### 1.3 Duration and stabilisation: is 1 minute enough?

- The classic Task Force (1996) standard is 5 min for short-term recordings. That is needed for frequency-domain analysis (LF needs at least ~2 min, and 5 min is preferred).
- For **lnRMSSD**, ultra-short recordings agree well with 5 min. Esco & Flatt (2014, JSSM 13:535) found 60 s lnRMSSD comparable to the 5-min criterion at rest and post-exercise. Agreement degrades for shorter windows: ICC fell from 0.98 to 0.81 and typical error rose from 0.11 to 0.34 as the window shrank from 60 s to 10 s. **[strong for 60 s RMSSD; weak below 60 s]**
- **Stabilisation matters.** A study on stabilisation periods (PMC6175275, 2018) found that ultra-short lnRMSSD stabilises after about 60 s in endurance athletes and about 90 s in less trained people. Shorter stabilisation gave positive bias. **[moderate]**
- The other measurements (HR, mean RR) stabilise similarly.

**Recommendation (MVP default):** a 3-minute session.

1. 0–60 s: stabilisation. Nothing is analysed, but the data is kept, so the user sees "settling".
2. 60–180 s: analysis window. Compute RMSSD over the whole 120 s, and also over the last 60 s for consistency checks.
3. An optional "quick" mode uses 60 s stabilisation + 60 s analysis. Store which mode was used, and never mix modes within one baseline unless the user accepts that.

Rationale: 120 s halves the effect of a single artefact compared with 60 s, adds only 1 min, and gives some frequency-domain usefulness (HF). The cost is small for a chest-strap user who is lying in bed anyway.

### 1.4 Breathing: paced or free?

- **Free (spontaneous) breathing** is the norm for daily monitoring (Plews, Buchheit, Altini). The goal is to capture the current autonomic state, not to provoke a maximal response. **[strong as practice]**
- Paced slow breathing (around 6/min) strongly increases RMSSD and LF power through resonance. It turns the measurement into a different test and reduces sensitivity to day-to-day state. Paced breathing at "normal" rates (12–15/min) has been proposed to reduce variance. The evidence is mixed, and it adds burden. **[moderate; details unverified]**
- **Very low breathing rates** (below ~9/min) move respiratory sinus arrhythmia into the LF band. That is a further reason not to over-interpret HF/LF.

**Recommendation:** free, relaxed breathing; no talking or moving. The app does not show a pacing animation by default. The app estimates respiratory rate (see 2.6) and flags recordings with very slow breathing in advanced mode.

### 1.5 Timing and standardisation checklist (show during onboarding and before each measurement)

1. Measure right after waking, within roughly 5 minutes of waking and after using the toilet. Do it before coffee, food, checking messages or exercise.
2. Wet the strap electrodes. A dry strap is the most common cause of artefacts in the first minute.
3. Use the same posture as always and stay still. Breathe normally without speaking.
4. Do not measure after an alarm-driven, stressful wake-up if you can avoid it. If you do, the app should let the user add a "rushed/disturbed" tag.

### 1.6 Orthostatic test (supine → standing)

- **Polar's version** (Polar Orthostatic Test white paper and manuals) runs 2 min lying (or seated) still, then stands for about 2 more minutes. It reports: HR rest (mean supine), HR peak (highest HR after standing; the white paper uses the shortest NN interval after standing), HR stand (mean HR standing, roughly 60–120 s after standing), RMSSD rest and RMSSD stand. Results are compared with a personal baseline built from several tests per week. The method traces back to Rusko and colleagues (Finnish Olympic Research). **[weak/practice for the decision rules, vendor documentation]**
- **Scientific basis:** Schmitt, Regnard, Millet and colleagues followed 57 elite Nordic skiers over 4 years (Schmitt et al. 2013, PLoS ONE 8:e71588). HRV was lower in "fatigue" than in "no-fatigue" states. Supine and standing HRV were affected **independently**, and fatigue "types" could be distinguished (Schmitt et al. 2015, IJSM; Schmitt et al. 2015, Front Physiol 6:343). That supports the information value of adding a standing phase. **[moderate]**
- Cost: about 4–6 min instead of 3, standing right after waking (orthostatic dizziness), and a more complex analysis (stabilisation after standing takes about 60–90 s).

**Recommendation:** the default is the single-posture morning measurement. Offer the orthostatic test as an **optional protocol (later)**:

- Phase 1: 3 min supine. Analyse 60–180 s.
- Phase 2: 3 min standing. Analyse the HR peak in the first 30 s after standing, then RMSSD and mean HR over 90–180 s after standing.
- Supine lnRMSSD feeds the main baseline if supine is the chosen posture. Standing values get their own separate baselines.
- Detect the stand-up automatically from the HR rise or from the H10 accelerometer (posture change). Otherwise use a tap.

### 1.7 Nocturnal HRV

- Commercial devices (Oura, Whoop, Polar Nightly Recharge, Garmin) use nocturnal HRV. Polar's ANS charge uses HR, RMSSD and breathing rate from **about the first 4 hours of sleep**, compared with the user's **previous 28 days** (Polar support/white paper). **[vendor]**
- **Advantages:** no compliance burden, no influence from the waking routine, many beats and therefore low random error.
- **Disadvantages:**
  - Nocturnal HRV depends on sleep stage (higher in N3, variable in REM), sleep timing, alcohol and a late meal or training. It averages over different states.
  - Data loss when the strap dries or shifts.
  - Comfort.
  - It reflects the night, and it does not test a standardised challenge.
- **Agreement:** Mishica et al. (2022, PLoS ONE 17:e0262333) compared nocturnal RMSSD/HR (ballistocardiography) and morning values (Polar) in young endurance athletes. Correlations were strong (for example, nocturnal vs morning HR r ≈ 0.80). They concluded that nocturnal measurements are useful for long-term monitoring. The HRV-guided study by Nuuttila et al. (2022, PMC9473708) used nocturnal HRV plus perceived recovery. **[moderate]**
- Nocturnal and morning values are **not interchangeable** in absolute terms. Each needs its own baseline.

**Recommended nocturnal metric (later):** RMSSD computed in 5-min windows (artefact-gated). Report the **mean (or median) of valid windows in the first 4 h after sleep onset**, or alternatively a fixed window such as 00:30–04:30 after lights-off. Also report the lowest 5-min HR (see 5). Polar and Whoop-like approaches use similar windows.

---

## 2. Metrics

Notation: RR_i are cleaned NN intervals in ms, N is the number of intervals, and ΔRR_i = RR_{i+1} − RR_i.

| Metric | Formula | Physiology | Recommendation |
|---|---|---|---|
| **RMSSD** | sqrt( (1/(N−1)) Σ ΔRR_i² ) | Vagal (beat-to-beat). The most reliable short-term index, and relatively insensitive to breathing rate. | **Headline.** Display it in ms. |
| **lnRMSSD** | ln(RMSSD) | Same. The log transform normalises the skewed distribution, which is needed for means, SD and CV. | **Use it for all statistics** (baseline, normal range, CV). Show it in the advanced view. Optionally offer a "score" such as 20·lnRMSSD (HRV4Training-like), but it adds no information. |
| **Mean HR / mean RR** | 60000 / mean(RR) | Overall autonomic and haemodynamic state. | **Show prominently**: this is the resting HR. |
| SDNN | SD of RR | Total variability. Depends on recording length and non-stationarity, so it is poorly comparable between 1–2-min and 5-min recordings. | Advanced. |
| pNN50 | % of \|ΔRR\| > 50 ms | Vagal. Highly correlated with RMSSD. Floor and ceiling effects at high or low HR. | Advanced (or omit). |
| SD1 / SD2 | SD1 = RMSSD/√2 (mathematically equivalent). SD2 = sqrt(2·SDNN² − SD1²). | SD1 is redundant with RMSSD. SD2 adds longer-term variability. | Advanced. The **Poincaré plot** is valuable for spotting artefacts visually. |
| HF power (0.15–0.40 Hz) | Spectral (Welch or Lomb-Scargle) | Vagal, but only if breathing is above 9/min. | Advanced, as ln(HF ms²). Needs at least ~2 min. |
| LF power (0.04–0.15 Hz) | Spectral | Mixed. Mostly baroreflex, **not** a sympathetic index. | Advanced at most. |
| LF/HF | ratio | Claimed "sympatho-vagal balance". | **Omit**, or show it in advanced only with an explicit disclaimer. |
| Respiratory rate | RSA peak or ACC-derived (see 2.6) | Context, and a nocturnal illness signal. | Later (advanced first). |
| DFA α1 | — | Exercise-related. Covered by another strand; not needed for resting. | Not in this strand. |

### 2.1 Why LF/HF is discredited

Billman (2013, Front Physiol 4:26, doi:10.3389/fphys.2013.00026) and others challenge every assumption behind LF/HF as "sympatho-vagal balance":

1. LF power is **not** a marker of cardiac sympathetic tone. It is largely driven by baroreflex and vagal activity.
2. HF is not purely vagal, and it depends on breathing rate and depth.
3. Sympathetic and vagal activity do not change reciprocally. They often co-activate.
4. Experiments contradict the model. Under double autonomic blockade, LF/HF often rises. Interventions that should raise sympathetic drive (exercise, ischaemia) can **lower** LF.

Laborde, Mosley & Thayer (2017, Front Psychol 8:213) recommend RMSSD and HF as vagal indices and advise caution with LF and LF/HF. **[strong]** The app must not label anything "stress balance" or "sympathetic activity" based on LF/HF.

### 2.2 What to display

- **Main card:** today's RMSSD (ms), resting HR (bpm), the 7-day trend arrows and a status relative to the normal range (see 4). Also show recording quality (good / acceptable / poor).
- **Advanced:** lnRMSSD, SDNN, pNN50, SD1/SD2, ln HF, LF (with a disclaimer), respiratory rate, Poincaré plot, tachogram with corrected beats highlighted, artefact % and the list of corrections.

### 2.3 Implementation notes

- Compute time-domain metrics on **NN intervals after correction**. For RMSSD, exclude the differences that involve an interpolated beat; Kubios computes on the corrected series, which is acceptable at low artefact %. Better still, compute RMSSD only over pairs where both beats are original. Store both values, and use the "original-pairs-only" RMSSD if it has at least 90 % of the pairs.
- For spectral analysis, resample the NN series at 4 Hz (cubic spline), detrend (smoothness priors or a linear detrend over a 2-min window), apply a Hann window and Welch's method. Alternatively use Lomb-Scargle on the uneven series. Band limits follow Task Force 1996: VLF < 0.04, LF 0.04–0.15, HF 0.15–0.40 Hz. The Task Force guidelines are **[strong]**.

### 2.4 Polar H10 RR resolution

The BLE Heart Rate Measurement characteristic sends RR in units of **1/1024 s** (≈0.977 ms resolution). Convert with `rr_ms = raw * 1000 / 1024`. Do **not** round to an integer ms before computing RMSSD. Keep doubles. The quantisation error (±0.5 ms) is negligible for RMSSD at rest. At HR below 60, some notifications carry **no** RR value, and some carry 2 values. Treat RR as a stream of beats, not one per second (phyphox Polar logger; Polar BLE SDK issue #343). **[strong (spec)]** The Polar SDK's `PolarHrData` exposes `rrsMs` (already converted, rounded to integer ms) **and** `rrAvailable`. Prefer the raw 1/1024 values if the SDK exposes them (`rrs` in 1/1024 units). Otherwise accept the ~1 ms rounding. **[unverified: exact SDK field names; check the current SDK]**

### 2.5 ECG option

The H10 can stream ECG at 130 Hz. 130 Hz gives a 7.7 ms sampling interval. That is coarser than the 1/1024-s RR from the strap's own detector, unless you interpolate R peaks with parabolic fitting. The strap's internal RR detection is already very good (Gilgen-Ammann et al. 2019). **Recommendation:** use the RR stream for all resting HRV. Use ECG only optionally, to verify ectopic beats visually (a "show ECG" advanced feature, later). This is ECG-like **wellness** data, not diagnosis.

### 2.6 Respiratory rate estimate

Options:

1. **RSA from RR (always available).** Resample the RR series at 4 Hz, band-pass 0.1–0.5 Hz, then take the peak of the Welch PSD (or count zero crossings) → breaths/min. Unreliable when RSA is weak (high HR, low HRV) or breathing is irregular. Nocturnally it is reasonably good, and Polar's Nightly Recharge derives breathing rate from RR. **[moderate]**
2. **H10 accelerometer (chest wall motion),** streamed at 25–200 Hz. Low-pass at 0.7 Hz, use the axis with maximal variance (or PCA), detect peaks → breaths/min. More direct than RSA. Schipper/Fonseca et al. (2024, Sensors, PMC11398147) derive both cardiac and respiratory features from a chest accelerometer for sleep staging. **[moderate]** The limitation is that ACC streaming is BLE-only on the H10, with no offline ACC recording **[unverified]**.
3. ECG-derived respiration (QRS amplitude modulation from 130 Hz ECG). Feasible, but it adds little over option 2.

**Recommendation:** later (advanced), using option 1 with quality gating. Display it only when the spectral peak is clear (peak power above 30 % of 0.1–0.5 Hz band power, a heuristic **[weak/practice]**). For nocturnal monitoring, a rise of more than ~1–2 breaths/min above the personal baseline has been used by commercial vendors as an illness signal. That is **[weak/practice]**, so show it as context only.

---

## 3. RR artefact detection and correction

### 3.1 Polar H10 RR accuracy

- **Gilgen-Ammann, Schweizer & Wyss (2019),** Eur J Appl Physiol 119:1525–1532, doi:10.1007/s00421-019-04142-5. Ten adults, rest to high intensity, against visual inspection of a Holter ECG. RR signal quality was **99.6 % for the H10** vs 94.6 % for the medilog Holter. At high intensity it was 99.4 % vs 89.8%, with r = 0.997. **[moderate–strong: small n but clean design]**
- Other validations generally confirm the H10 as near-ECG quality for RR at rest (see the reviews cited in the MDPI Sensors 2022 H10 literature). **[moderate]**
- Known practical quirks:
  - **Dry electrodes** in the first 1–3 min, especially in the morning with dry skin and in cold rooms, cause missed beats or noise. Hence the stabilisation period and the "wet the strap" prompt.
  - **Missed beats.** A detection failure produces one RR ≈ 2× normal, or 3×.
  - **Extra beats.** Noise splits a beat into two short RRs that sum to about one normal RR.
  - **Genuine ectopic beats** (PVC, PAC) produce a short-long pattern. They are physiological but invalidate RMSSD and must be corrected the same way as artefacts.
  - **Contact loss.** The BLE HR flags include "sensor contact" status. Log it.
  - **Missing RR in some notifications.** Handled by treating RR as a beat stream.
  - **BLE dropouts** create a time gap without RR. Detect gaps with phone timestamps. Do not stitch across a gap; instead split the recording into segments.
  - **Strap position/static** (synthetic shirts) cause noise spikes.

### 3.2 Recommended pipeline (on-device, O(N), Kotlin-friendly)

**Stage 0: plausibility (hard limits)**

- Drop any RR < 300 ms or > 2000 ms (30–200 bpm). For resting use, 1500–2000 ms covers bradycardic athletes down to 30–40 bpm.
- Track time gaps. If the sum of RR deviates from wall-clock elapsed time by more than 2 s, mark a segment boundary.

**Stage 1: beat classification. Lipponen & Tarvainen (2019), the "Kubios automatic correction" basis**

Reference: Lipponen JA, Tarvainen MP. A robust algorithm for heart rate variability time series artefact correction using novel beat classification. J Med Eng Technol. 2019;43(3):173–181. doi:10.1080/03091902.2019.1640306. Reported sensitivity 96.96 % and specificity 99.94 % for ectopic beats. Note the conflict of interest: the authors founded Kubios. Open implementations exist in NeuroKit2 (`signal_fixpeaks(method="kubios")`), systole (`correct_rr`) and the R package hrvester. Use them as reference implementations and for unit-test oracles. **[strong as a published, validated method]**

Algorithm (parameters as in the published paper and the NeuroKit2/systole implementations):

```
input: RR[1..N] (ms)
dRR[i] = RR[i] - RR[i-1]                                (dRR[1] = 0 or RR[1]-mean)
Th1[i] = alpha * QD(|dRR| over window of 91 beats centred at i)
         QD = quartile deviation = (Q3 - Q1)/2
         alpha = 5.2
dRRn[i] = dRR[i] / Th1[i]

medRR[i] = median(RR over 11 beats centred at i)
mRR[i]   = RR[i] - medRR[i]
mRR[i]   = 2*mRR[i] if mRR[i] < 0  (asymmetry in original)
Th2[i] = alpha * QD(|mRR| over 91 beats centred at i)
mRRn[i] = mRR[i] / Th2[i]

S11[i] = dRRn[i]
S12[i] = (dRRn[i] > 0) ? max(dRRn[i-1], dRRn[i+1]) : min(dRRn[i-1], dRRn[i+1])
S21[i] = dRRn[i]
S22[i] = (dRRn[i] >= 0) ? min(dRRn[i+1], dRRn[i+2]) : max(dRRn[i+1], dRRn[i+2])

c1 = 0.13, c2 = 0.17

ectopic if |dRRn[i]| > 1 and
    ((S11 > 1 and S12 < -c1*S11 - c2) or (S11 < -1 and S12 > -c1*S11 + c2))

if |dRRn[i]| > 1 or |mRRn[i]| > 3 (long/short candidate):
    if (S21 < -1 and S22 < -1) or (abs(mRRn[i]) > 3 and ...):  -> long/short
       missed beat  if | RR[i]/2 - medRR[i] | < Th2[i]
       extra beat   if | RR[i] + RR[i+1] - medRR[i] | < Th2[i]
       else         -> long (RR > medRR) or short
```

(This is a condensed paraphrase. The developer should port NeuroKit2's `_find_artifacts` / `_correct_artifacts` line-by-line and verify on their test data. Exact branch conditions differ slightly between implementations. **[unverified: line-level details]**)

Correction:

- **Missed beat:** split RR[i] into two equal halves (insert a beat).
- **Extra beat:** merge RR[i] + RR[i+1] into one interval.
- **Ectopic / long / short:** replace with interpolated values (cubic spline over neighbouring NN intervals, or simpler linear interpolation).

Edge handling: windows are truncated at the ends. For recordings under 91 beats (≈60–90 s at rest), use the full recording as the window.

**Simpler fallback (if time is short): moving-median percentage filter**

- Flag RR[i] if |RR[i] − median(RR[i−5..i+5])| > 20 % of that median. Malik et al. 1989 used a 20 % beat-to-beat rule; the local-median variant is more robust to step changes.
- Kubios' older "threshold-based" correction uses absolute thresholds relative to the local median. The presets are very low 450 ms, low 350 ms, medium 250 ms, strong 150 ms and very strong 50 ms. Thresholds are defined at 60 bpm and scaled by mean HR. "Medium/low" is typical for rest. **[unverified: Kubios user guide values from memory]**
- Berntson et al. (1990) proposed a distribution-based threshold: the maximal expected difference (MED) and minimal artefact difference (MAD), derived from interquartile ranges. That is historically important. Lipponen & Tarvainen is essentially its modern descendant. **[moderate]**

**Do not** simply delete flagged beats and concatenate the series for RMSSD. Deletion creates false ΔRR pairs. Either interpolate, or exclude the pairs that involve a flagged beat (preferred for RMSSD).

### 3.3 Quality gate

Report:

- `artefact_pct` = corrected beats / total beats × 100 in the analysis window.
- `max_consecutive_corrected`
- `gap_seconds`
- `analysis_duration_s` (valid)

Decision rules (recommended):

| Condition | Quality | Action |
|---|---|---|
| artefact_pct ≤ 2 %, no run > 2 beats, valid duration ≥ 110 s (for 120 s mode) | **Good** | Use it. |
| 2 % < artefact_pct ≤ 5 %, or a run of 3 beats | **Acceptable** | Use it, show a warning icon, and offer to remeasure. |
| artefact_pct > 5 %, or any run > 3 beats, or valid duration < 60 s | **Poor** | Do **not** add it to the baseline by default. Prompt to remeasure (wet the strap, stay still). The user can override; store a flag. |

Rationale: Kubios guidance and common practice treat about **5 % corrected beats** as the upper limit for reliable short-term HRV. RMSSD is the most artefact-sensitive metric. Even a single uncorrected missed beat in a 60-s recording can inflate RMSSD by tens of percent. Simulation studies (for example Giles & Draper 2018; Peltola 2012 review) show that time-domain errors grow quickly beyond a few percent of artefacts. **[moderate; exact % thresholds are convention, partly unverified]**

Detect a **persistent ectopic pattern** (for example bigeminy, or more than 10 ectopic beats per 2 min on several days). Show a neutral notice that irregular beats were detected frequently, and that if the user notices symptoms or this persists they may discuss it with a physician. Never present it as a diagnosis. **[weak/practice]**

### 3.4 Signal-quality UI

- Show a live tachogram during measurement with flagged beats in a different colour, plus a live "quality" chip.
- After measurement, show a quality badge (good / acceptable / poor) and the artefact count.
- The advanced view shows the Poincaré plot, where outliers are obvious, and the list of corrections.
- In the stabilisation minute, if artefacts are above 10 %, prompt immediately: "Check strap contact – moisten electrodes".

---

## 4. Interpretation and readiness logic

### 4.1 Evidence base

- **Weekly averages beat single days.** Plews et al. (2012, Eur J Appl Physiol, doi:10.1007/s00421-012-2354-4; 2013, Sports Med 43:773–781, doi:10.1007/s40279-013-0071-8) argued that the **7-day rolling mean of lnRMSSD** is the most useful signal. Single-day values are noisy: day-to-day CV of lnRMSSD is typically ~3–13 %, and of raw RMSSD much higher. **[strong]**
- **CV of lnRMSSD** (7-day rolling) reflects how much values fluctuate. In Plews et al. 2012 (n = 2 elite triathletes) the athlete who developed non-functional overreaching showed a **decreasing CV** together with a declining mean. That is hypothesis-generating only. **[weak, n=2]** CV also tends to rise acutely with hard training blocks or illness. Interpret it only alongside the mean.
- **HR-based monitoring in general:** Buchheit (2014, Front Physiol 5:73, "Monitoring training status with HR measures: do all roads lead to Rome?") is an essential review. The same HRV change can mean different things (positive adaptation vs fatigue), so context and other markers are required. "Parasympathetic hyperactivity" (higher HRV with lower HR) can occur in **functional overreaching** (Le Meur et al. 2013, MSSE) **[moderate; unverified citation detail]**. A high HRV is therefore not automatically "good".
- **Large free-living data:** Altini & Plews (2021, Sensors 21:7932, PMC8659706), with about 28 k HRV4Training users. Acute stressors shift RHR and HRV: sickness raised HR by about 6 % and lowered HRV by about 10 %. Alcohol, the menstrual cycle and training all had effects, and alcohol had a larger effect than training. A short morning measurement captures individual stress responses. **[moderate–strong for association; numbers from abstract/summary]**

### 4.2 Does HRV-guided training work?

| Study | Design | Result |
|---|---|---|
| Kiviniemi et al. 2007, Eur J Appl Physiol, doi:10.1007/s00421-007-0552-2 | RCT, 26 moderately fit men; HF-based daily decision (increase or no change → hard, decrease → easy) | Improved VO₂peak in the HRV group, but **no significant between-group difference** in VO₂peak change. |
| Kiviniemi et al. 2010 (women/men) | Similar | Mixed **[unverified detail]**. |
| Vesterinen et al. 2016, MSSE, PubMed 26909534 | 40 recreational runners; hard sessions only if the 7-day lnRMSSD was within the "normal range" (SWC from baseline) | Improved 3000-m performance in the HRV group, with no significant group × time interaction **[from memory; check]**. Authors conclude HRV can individualise timing of hard sessions. |
| Javaloyes et al. 2019, IJSPP, PubMed 29809080 | 17 well-trained cyclists, 8 weeks | HRV group improved peak power (+5.1 %), VT2 power (+13.9 %) and 40-min TT (+7.3 %). The traditional group did not change significantly. |
| Javaloyes et al. 2020, PubMed 31490431 | HRV-guided vs block periodisation, cyclists | HRV-guided at least as effective. |
| Nuuttila et al. 2022 (PMC9473708) | Nocturnal HRV + perceived recovery guiding runners | Similar or better adaptation with fewer hard sessions **[summary unverified]**. |
| **Meta-analyses** | | |
| Granero-Gallegos et al. 2020, IJERPH 17:7999, PMC7663087 | VO₂max | Small positive effect (ES ≈ 0.40) favouring HRV-guided, moderated by level and sex. |
| Manresa-Rocamora et al. 2021, IJERPH 18:10299, PMC8507742 | Vagal, aerobic fitness, performance | Small, **non-significant** SMDs favouring HRV-guided (performance SMD = 0.20, 95 % CI −0.09 to 0.48). |
| Düking et al. 2021, J Sci Med Sport (PubMed 34489178) **[authorship unverified]** | Endurance | Medium positive effect on submaximal physiological parameters. Small, non-significant effects on performance. **Fewer non-responders** with HRV-guided training. |

**Bottom line [moderate]:** HRV-guided training is **at least as good** as pre-planned training. It often achieves similar or better adaptations with fewer high-intensity sessions, and it may reduce non-response. The evidence that it produces clearly **superior** performance is weak: small samples, short studies, mostly endurance, mostly men, and the studies cannot be blinded. Nobody has shown it prevents overtraining or injury. It is a useful **decision support** tool, not an oracle.

### 4.3 Concrete algorithm proposal (MVP)

All statistics use `x_d = ln(RMSSD_d)` from the default morning protocol. Use one baseline per protocol and posture.

**Definitions**

- `valid_d`: today's recording has quality good or acceptable.
- `B7_d` = mean of `x` over the last 7 calendar days (including today) with valid recordings. Require **at least 4 valid values**, else the status is "insufficient data". (HRV4Training asks for 3–5 per week; Plews suggested that ≥ 3–5 random days per week approximate the weekly mean **[moderate]**.)
- `NR_d` (normal range) = mean ± k·SD of the **daily x values** over the previous **60 days** (excluding the last 7). Require ≥ 21 values in the window. Until then, use "calibrating" mode for the first 14–21 days.
  - The 60-day window follows Altini's HRV4Training "normal values" concept **[weak/practice; exact window not verified in primary literature]**.
  - The research version (Vesterinen 2016; Javaloyes 2019) used `mean ± 0.5 SD` of the 7-day rolling average over a 4-week baseline as the **smallest worthwhile change (SWC)** **[moderate; exact formula in papers unverified, check full text]**.
  - Recommended implementation: compute the band on the **7-day rolling mean series** over the previous 60 days, with `k = 0.5` for "SWC band" (research-like, more sensitive) and alternatively `k = 1.0` (fewer alerts). Make k a user setting with 0.5 as default, documented in the UI.
- `CV7_d` = SD(x over last 7) / mean(x over last 7) × 100 %. Show it as context, and flag only if it is outside its own 60-day mean ± 1 SD. Do not create an alert from it alone.
- **Acute deviation:** `z_d = (x_d − B7_{d−1}) / SD60`. Highlight a single-day drop if `z_d < −1.5` (heuristic; a large acute drop often reflects illness, alcohol, poor sleep or a hard session the day before) **[weak/practice]**.

**Resting HR** (from the same recording; see 5): `RHR7_d` = 7-day mean, with a normal range = 60-day mean ± 1 SD of the 7-day series (or a fixed SWC of ± 2–3 bpm when there is less data **[weak/practice]**). The direction is inverted: higher is worse.

**Wellness:** a daily questionnaire score W (see 7). Compare it with its own 28–60-day mean ± 1 SD.

**Per-marker status**

- HRV: `below` if B7 < lower NR. `within`. `above` if B7 > upper NR.
- RHR: `elevated` if RHR7 > upper NR. `within`. `low`.
- Wellness: `low` if today's W (or its 3-day mean) is below the lower range. `within`.
- Sleep: `short` if last night's duration < (personal 28-day mean − 1 h) or < 6 h. Also `irregular` (see 6).

**Recommendation logic** (rule table, fully transparent and explainable)

| HRV (7-day) | RHR (7-day) | Wellness/Sleep | Message |
|---|---|---|---|
| within | within | ok | "Markers within your normal range – train as planned." |
| below | within | ok | "HRV trend below your normal range. Consider prioritising low intensity today and monitor." |
| below | elevated | any | "HRV down and resting HR up – a pattern often seen with accumulated fatigue, illness, or poor sleep/alcohol. Consider an easy day or rest." |
| below or acute drop | any | illness flag or low wellness | "Signs of strain plus reported symptoms – rest/recovery recommended. If symptoms are systemic (fever etc.) avoid intense training." |
| above | low/within | ok | "HRV above normal – usually a sign of good recovery. (If accompanied by unusual fatigue/declining performance during heavy training, it can also accompany overreaching.)" |
| within | elevated | any | "Resting HR elevated – check sleep, hydration, heat, illness, alcohol." |
| insufficient data | — | — | "Not enough recent measurements (need 4 of last 7 days)." |

**Training-load integration:** Do not fold training load into a readiness score. Show HRV and RHR trend lines overlaid with daily training load (the load model comes from the other strands) and with weekly totals. Let the user see co-variation. Optionally use a "**decoupling**" view as a later feature: performance markers (for example HR at a fixed easy pace or power, or DFA α1, from the exercise strand) against the HRV trend, following Buchheit's suggestion to combine resting and exercise HR measures. **[moderate as concept]**

**Optional "HRV-guided plan" mode (later):** implement the Vesterinen/Javaloyes decision rule explicitly.

- If B7 is within the SWC band → the planned hard session goes ahead.
- If it is outside (below, or in some versions above) → replace the session with low intensity or rest.
- Javaloyes' protocol also considered whether the CV was increasing **[unverified details]**.

Make clear that it is an evidence-informed rule, not personalised medical advice.

### 4.4 What should explicitly NOT be claimed

- No "Readiness 0–100", "Body Battery" or "Recovery %" composite. There is no validated weighting of HRV, RHR, sleep and subjective inputs into one number, and false precision encourages over-reliance. Commercial composites (Whoop, Oura, Garmin, Polar ANS charge) are proprietary and not independently validated as predictors of performance or injury. **[strong as a statement that validation is absent]**
- Do not call HRV "stress level", "sympathetic activity" or "nervous system balance". Do not use LF/HF in any user-facing claim.
- Do not claim a single-day HRV drop "means you're overtrained". Overtraining syndrome cannot be diagnosed by HRV.
- Do not claim the app predicts or prevents injury or illness.
- Do not claim sleep stages, "deep sleep minutes" or "REM" from this hardware (see 6).
- Do not make medical or arrhythmia claims. Irregular beats are a notice, not a diagnosis (see 3.3).
- Do not compare the user's absolute HRV with population norms ("your HRV is low for your age") prominently. Population ranges are huge and largely genetic. At most, show a neutral, sourced reference in advanced.
- Be cautious with "higher is always better".

---

## 5. Resting heart rate

### 5.1 Definitions

| Definition | How | Pros/cons |
|---|---|---|
| **Morning RHR** (MVP) | Mean HR in the analysis window of the standardised morning recording (60–180 s). | Same conditions as HRV, standardised and free. Affected by the waking process and the measurement routine. |
| **Nocturnal lowest HR** (later) | Lowest **5-min rolling mean** of HR during the main sleep period (artefact-gated). | Robust, needs no compliance, and is popular (Oura uses lowest HR). Depends on sleep timing, alcohol and a late meal. Do not use lowest single-beat HR: it is noise. |
| Nocturnal mean HR (later) | Mean over the same window as nocturnal RMSSD (first 4 h of sleep). | Pairs with nocturnal HRV. |
| Lowest daytime | — | Not applicable without 24/7 wear. Omit. |

### 5.2 Interpretation

- RHR trend: 7-day rolling mean against the 60-day normal range (as for HRV), with the direction inverted.
- **Day-to-day noise** for morning HR is typically a CV of about 3–7 % in athletes (Buchheit 2014 cites higher noise for HR than lnRMSSD in relative terms, but lower sensitivity) **[moderate; exact CV unverified]**.
- An acute rise of about 5 bpm or more above baseline on one morning is a frequently used practical warning sign (illness onset, alcohol, heat, dehydration, poor sleep) **[weak/practice]**. Altini & Plews 2021 found about +6 % HR during sickness **[moderate]**.
- Long-term decrease of RHR alongside increasing training volume is consistent with aerobic adaptation (Buchheit 2014). Note, though, that RHR may change less in already well-trained athletes.
- Interpret RHR together with HRV. Lower HR with **higher** HRV is usually positive. Lower HR with **lower** HRV is possible saturation or a fatigue pattern in very fit athletes; context is needed.

---

## 6. Sleep tracking with this hardware

### 6.1 Which sleep variables matter for athletes

Walsh et al. (2021, BJSM 55:356–368, doi:10.1136/bjsports-2020-102025) is an expert consensus. It favours **individualised** need rather than a fixed 7–9 h. It names training, travel, competition and stress/anxiety as risk factors, and recommends screening and education. The evidence quality in athletes is limited by doubtful sleep-assessment tools. **[strong as consensus]** Further variables:

- **Duration (total sleep time / time in bed)** has the strongest evidence for performance, mood and illness/injury associations. Chronic restriction impairs performance and recovery **[strong]**.
- **Regularity.** The Sleep Regularity Index (Phillips et al. 2017, Sci Rep 7:3216) is the probability of being in the same state (asleep or awake) at time points 24 h apart, from −100 to 100. Irregular sleep is associated with circadian delay and poorer outcomes. A simpler alternative: the SD of sleep midpoint and of bedtime over 7–14 days **[moderate]**.
- **Timing (midpoint, chronotype)** is relevant for early training sessions and travel **[moderate]**.
- **Subjective quality.** Fatigue and sleep-quality items are among the most responsive monitoring measures (Saw et al. 2016) **[strong]**.
- Sleep onset latency, awakenings and naps: secondary.
- Sleep stages: low actionable value for an individual even when measured by PSG. Consumer staging accuracy is moderate at best.

### 6.2 Option (a): H10 overnight

**Feasibility**

- Battery: the H10 coin cell lasts about 400 h (Polar spec), so nightly use of 8 h costs about 2 % per night. Fine. **[vendor]**
- **Comfort:** a chest strap overnight is uncomfortable for many people, especially side sleepers. Pressure and band slippage occur. No good comfort studies exist. Expect compliance drop-off. **[weak]**
- **Signal:** electrodes dry overnight and contact varies with position. Expect segments of poor RR. Use 5-min windows, the quality gate (from 3.3) per window, and aggregate only valid windows.
- **Recording mode:**
  1. **BLE streaming all night.** Needs an Android foreground service with a persistent notification, the phone within range, battery-optimisation exemption and reconnect logic. ACC can be streamed too (for movement and respiration). Phone battery cost is moderate (BLE notifications at about 1 Hz) — charge overnight. GrapheneOS doesn't restrict this beyond standard Android **[unverified for GrapheneOS-specific behaviour]**.
  2. **H10 internal memory recording** via the Polar BLE SDK `PolarH10OfflineExerciseApi.startRecording(identifier, exerciseId, interval, sampleType)`. SampleType is HR or **RR**; for RR the interval is ignored. Only **one** recording can be stored, and the recording continues if BLE disconnects. Download and delete it in the morning. Requires the `FEATURE_POLAR_H10_EXERCISE_RECORDING` feature. This gives RR without the phone being connected, which is robust. **No accelerometer** in the internal recording **[unverified, but the API exposes only HR/RR]**. The storage capacity for RR over 8+ h is **[unverified]**: Polar states HR sessions up to 30+ h at 1 s, and RR is denser. Test empirically.
  3. **Hybrid:** start the internal RR recording at bedtime, and also stream if connected. Prefer the internal data for HRV, and use the stream for ACC if available.
- **What is valid:** nocturnal HR, lowest 5-min HR, nocturnal RMSSD (first 4 h) and RSA-based breathing rate are **reasonably valid** given good RR quality. They are trend markers with their own baselines. **[moderate]**
- **Sleep/wake and sleep onset from HR+ACC:** chest ACC gives body position and movement. Actigraphy-style sleep/wake algorithms (Cole-Kripke, Sadeh) were developed for wrist actigraphy. They have high sensitivity for sleep but **poor specificity for wake** (roughly 30–60 % wake detection in many validations) **[moderate; numbers vary]**. Combining them with HR (for example the drop of HR at sleep onset) helps, but no validated open-source chest-HR+ACC sleep/wake model is known to me. **[unverified that none exists]**
- **Sleep staging (4-class) from HRV (+ACC):**
  - Radha et al. (2019, Sci Rep) used an LSTM on HRV from ECG with 4 classes (Wake, N1/N2, N3, REM).
  - Fonseca/Radha et al. later reported κ ≈ 0.6–0.65 and accuracy ≈ 76–78 % (PPG+ACC, Sci Rep 2023; ECG→PPG transfer learning, npj Digit Med 2021).
  - Schipper, Fonseca et al. 2024 (Sensors 24:5717) reached **κ = 0.68, 80.8 % accuracy** using a **chest-worn accelerometer only** (cardiac and respiratory features from ACC), n = 323.
  - These are **proprietary or research models** trained on large PSG datasets (hundreds to thousands of nights). Reproducing them requires labelled PSG data the project doesn't have. Epoch-level κ of 0.6 still means many misclassified epochs, and "minutes of deep sleep" per night carries large individual error. **[moderate for the research; strong that it's not reproducible here]**

**Verdict:**

- Nocturnal HR/HRV via the H10: **Later**. It is valuable for users who tolerate the strap.
- Sleep/wake detection from H10 data: **Later/experimental**, labelled as an estimate.
- Sleep staging: **Omit**.

### 6.3 Option (b): phone-only methods

| Method | Validity | Verdict |
|---|---|---|
| **Manual sleep log** (bed time, estimated sleep-onset latency, wake time, out-of-bed time, awakenings, quality 1–5, nap) | Consensus sleep diary is the standard subjective instrument (Carney et al. 2012 Consensus Sleep Diary **[unverified citation details]**). Agrees reasonably with actigraphy for timing, and overestimates sleep in insomnia. | **MVP**. Keep it to ≤ 30 s: pre-fill from yesterday, quick sliders. |
| Phone usage heuristics (last screen-off before night, first screen-on / alarm dismissal in the morning, charger connected) | Gives plausible **time in bed bounds**, not sleep. Usage-stats permission is needed. On GrapheneOS, `PACKAGE_USAGE_STATS` is grantable via special access; screen on/off broadcasts need a running service. | **Later**, only as **pre-fill suggestions** for the manual log. |
| Phone accelerometer on mattress | Old "Sleep Cycle"-style apps. Validity against PSG is poor, especially for staging, and it is confounded by bed partners. | **Omit**. |
| Microphone/sound (snoring, movement) or sonar | Privacy-sensitive, battery-heavy, and validity is limited. Sleep as Android has sonar/sound features with little independent validation. | **Omit** (or a later optional snore log at most). |
| Alarm integration (smart alarm) | No evidence of benefit. | **Omit**. |

### 6.4 Option (c): import

- **Health Connect** (Android 14+, part of the platform as a mainline module) offers `SleepSessionRecord` with stages, plus HR and HRV RMSSD records. It is useful if the user ever adds a watch or ring, or uses another app such as Gadgetbridge or Sleep as Android that writes to Health Connect. It is available on GrapheneOS **[unverified; GrapheneOS ships the AOSP Health Connect module, but confirm]**. Read-only, local. **Later**.
- **CSV/JSON import** (generic sleep diary, Gadgetbridge export, other apps): **Later**.
- Imported stages should be shown as "as reported by <source>" without the app endorsing them.

### 6.5 Sleep metrics to compute (MVP from the manual log)

- `TIB` = out-of-bed − bedtime. `TST` = TIB − sleep-onset latency − wake-after-sleep-onset (estimated). `SE` = TST/TIB.
- `midpoint` = sleep onset + TST/2 (circular time).
- **Regularity (7 or 14 days):** the SD of bedtime, wake time and midpoint, using circular statistics around midnight. Optionally the SRI when a minute-level sleep/wake series exists (later, with H10 sleep/wake or imports). The GGIR R package `CalcSleepRegularityIndex` is a reference implementation.
- **Sleep debt** relative to a **user-set personal need** (Walsh 2021: individualised). Use the 7-day sum of (need − TST), shown as an informational trend, not a score.
- **Subjective quality** 1–5.

---

## 7. Other recovery markers and subjective measures

### 7.1 Evidence: subjective vs objective

- **Saw, Main & Gastin (2016),** BJSM 50:281–291, doi:10.1136/bjsports-2015-094758. Systematic review of 56 studies. Subjective self-reported measures responded to acute and chronic training load with **superior sensitivity and consistency** than common objective measures (blood markers, HR, HRV etc.). Subjective and objective measures generally **did not correlate**. Subjective well-being worsened with acute load increases and improved with load decreases. **[strong]**
- Implication: the daily questionnaire is not a "soft extra". It is arguably the most sensitive tool, and it is cheap. It complements HRV/RHR, which capture different (physiological) information. The title's "trump" overstates it: subjective measures are more **sensitive** to load, but they are open to response bias and social desirability. That matters less for a single private user.

### 7.2 Questionnaire design

- **Hooper & Mackinnon (1995):** sleep quality, fatigue, stress and muscle soreness (DOMS), each on a 1–7 Likert scale, summed into the "Hooper index" (lower = better in the original orientation) **[moderate; citation details from memory]**.
- **McLean et al. (2010),** IJSPP, rugby league: 5 items (fatigue, sleep quality, general muscle soreness, stress, mood) on 1–5 scales, summed (5–25) **[moderate]**. It is widely used, is short (≤ 20 s) and is sensitive to training load in team sports.
- Neither is validated as a psychometric instrument in the strict sense. Longer validated instruments (REST-Q-Sport, POMS, the Short Recovery and Stress Scale/SRSS) exist but are too long for daily use. The SRSS or Acute Recovery and Stress Scale (Kellmann/Kölling) could be an optional weekly check **[moderate]**.

**Recommendation (MVP):** a daily 5-item questionnaire after the morning measurement, McLean-style. Items: fatigue, sleep quality, muscle soreness, stress, mood. Use a 1–5 scale with consistent orientation (5 = best) and anchored labels. Add an optional "overall readiness to train" 1–5 or 0–10, and optional soreness body-map later. Store the item scores separately, so trends per item can be shown, plus the sum. Compare with the personal 28–60-day mean ± 1 SD. Do not compare with norms.

### 7.3 Context flags (quick toggles, MVP)

| Flag | Why | Evidence |
|---|---|---|
| **Illness symptoms** (none / upper-respiratory / systemic: fever, aches) | Strong effect on HR/HRV. Guides "neck check"-style advice (above-neck mild symptoms vs systemic symptoms) **[weak/practice for the rule]**. | Altini & Plews 2021 (+6 % HR, −10 % HRV during sickness) **[moderate]** |
| **Alcohol** (none / 1–2 / 3+ drinks) | Large, dose-dependent nocturnal and next-morning HRV reduction and HR increase | Altini & Plews 2021; numerous lab studies **[strong]** |
| **Travel / time-zone change** | Sleep and circadian disruption | Walsh 2021 **[strong]** |
| **Late or hard training yesterday** (auto from training log) | Next-morning HRV is acutely lower after high intensity | Buchheit 2014 **[strong]** |
| **Menstrual cycle phase** (optional, only if user enables it) | RHR higher and HRV lower in the luteal phase. The effect is individual. | Altini & Plews 2021; menstrual-cycle HRV reviews **[moderate]** |
| **Caffeine late**, **late meal**, **stressful day** | Context, user-defined tags | **[weak/practice]** |
| **Body weight** (morning, after voiding) | 7-day trend for energy balance. An acute drop > 1–2 % can signal dehydration (relevant in heat) | **[moderate]** |
| **Free-text note** | — | — |

Tags enable later **personal analytics**: mean lnRMSSD the day after a tag vs without, with confidence intervals and n. This is honest N-of-1 exploration, not causal proof (later feature).

### 7.4 What to omit

- Blood-marker-style inputs (CK, cortisol) and grip-strength or jump tests. Jump testing (CMJ) for neuromuscular fatigue belongs in the strength strand if at all.
- "Stress score" derived from daytime HRV: there is no 24/7 wear, and it lacks validity anyway.

---

## 8. Proposed MVP / Later / Omit summary for the spec

**MVP**

1. Guided morning HRV recording: 3 min (60 s stabilisation + 120 s analysis), free breathing, posture chosen once (supine default, seated option), a quick 2-min mode, onboarding checklist.
2. RR pipeline: 1/1024-s parsing, range filter, gap detection, Lipponen–Tarvainen classification and correction, quality gate (good ≤ 2 %, acceptable ≤ 5 %, poor > 5 %), live tachogram.
3. Metrics: RMSSD (headline), lnRMSSD (stats), mean HR = morning RHR, artefact %; advanced: SDNN, pNN50, SD1/SD2, Poincaré, lnHF, LF (with disclaimer); no LF/HF.
4. Readiness: 7-day lnRMSSD vs 60-day normal range (k = 0.5 SD default, configurable), RHR 7-day vs range, CV7 shown, wellness vs range. Transparent rule table and per-marker traffic lights. No composite score.
5. Daily 5-item wellness questionnaire plus context flags (illness, alcohol, travel, menstrual phase optional, body weight, notes).
6. Manual sleep log (bedtime, latency, wake, awakenings, quality) → TST, SE, midpoint, 7/14-day regularity (SD), sleep debt vs personal need.
7. Charts: lnRMSSD daily dots + 7-day line + normal band; RHR likewise; wellness items; sleep duration/timing; training load overlay (from other strands).

**Later**

- Orthostatic test protocol.
- Nocturnal H10 recording (internal RR recording via the Polar SDK, BLE stream hybrid). Nocturnal RMSSD (first 4 h, 5-min windows), lowest 5-min HR, RSA/ACC breathing rate.
- Experimental sleep/wake estimation from H10 ACC+HR. SRI computation.
- Respiratory rate estimate (advanced).
- HRV-guided training plan mode (Vesterinen/Javaloyes rule).
- Health Connect and CSV import. Phone-usage pre-fill for the sleep log.
- N-of-1 tag analytics. ECG viewer for ectopic-beat verification.

**Omit**

- LF/HF "balance", "stress score".
- Composite readiness or recovery score.
- Sleep staging (deep/REM minutes), mattress accelerometer and microphone sleep tracking, smart alarm.
- Population HRV norms as a headline.
- Any medical or arrhythmia diagnosis.

---

## 9. Open questions and items to verify before implementation

1. Exact Polar SDK API for raw 1/1024 RR values vs rounded ms (`PolarHrData` fields) in the current SDK version.
2. H10 internal memory capacity for **RR** recordings of 8–10 h. Confirm that ACC cannot be recorded offline on the H10.
3. Line-level port of Lipponen & Tarvainen. Cross-check against NeuroKit2/systole on recorded data with injected artefacts (missed, extra, ectopic) and unit-test against those libraries.
4. Exact SWC definitions in Vesterinen 2016 and Javaloyes 2019 (full texts available: jyx.jyu.fi for Vesterinen; dspace.umh.es for Javaloyes).
5. The 60-day normal-range window is Altini/HRV4Training practice. It was not verified in a peer-reviewed paper.
6. Kubios threshold presets (450/350/250/150/50 ms) are from memory of the Kubios user guide.
7. Health Connect availability and behaviour on GrapheneOS.
8. Authorship of the 2021 J Sci Med Sport meta-analysis (PubMed 34489178), believed to be Düking et al.

---

## Sources

Measurement standards and metrics

- Task Force of the ESC and NASPE (1996). Heart rate variability: standards of measurement, physiological interpretation and clinical use. *Circulation* 93:1043–1065. doi:10.1161/01.CIR.93.5.1043
- Laborde S, Mosley E, Thayer JF (2017). Heart rate variability and cardiac vagal tone in psychophysiological research – recommendations for experiment planning, data analysis, and data reporting. *Front Psychol* 8:213. doi:10.3389/fpsyg.2017.00213 – https://pmc.ncbi.nlm.nih.gov/articles/PMC5316555
- Billman GE (2013). The LF/HF ratio does not accurately measure cardiac sympatho-vagal balance. *Front Physiol* 4:26. doi:10.3389/fphys.2013.00026 – https://pmc.ncbi.nlm.nih.gov/articles/PMC3576706
- Shaffer F, Ginsberg JP (2017). An overview of heart rate variability metrics and norms. *Front Public Health* 5:258. doi:10.3389/fpubh.2017.00258 (background; not re-checked in this session)

Short-term protocol

- Esco MR, Flatt AA (2014). Ultra-short-term heart rate variability indexes at rest and post-exercise in athletes: evaluating the agreement with accepted recommendations. *J Sports Sci Med* 13:535–541. https://www.jssm.org/jssm-13-535.xml-Fulltext
- Stabilisation period before capturing an ultra-short vagal index can be shortened to 60 s in endurance athletes and to 90 s in university students (2018). https://pmc.ncbi.nlm.nih.gov/articles/PMC6175275
- Schmitt L, Regnard J, Desmarets M, et al. (2013). Fatigue shifts and scatters heart rate variability in elite endurance athletes. *PLoS ONE* 8:e71588. https://ideas.repec.org/a/plo/pone00/0071588.html
- Schmitt L, Regnard J, Millet GP (2015). Monitoring fatigue status with HRV measures in elite athletes: an avenue beyond RMSSD? *Front Physiol* 6:343. https://www.frontiersin.org/journals/physiology/articles/10.3389/fphys.2015.00343/pdf
- Polar Electro. Orthostatic test white paper. https://polar.com/img/static/whitepapers/pdf/polar-orthostatic-test-white-paper.pdf ; Polar Nightly Recharge white paper. https://polar.com/img/static/whitepapers/pdf/polar-nightly-recharge-white-paper.pdf ; Nightly Recharge support page: https://support.polar.com/nightly-recharge-recovery-measurement
- Mishica C, Kyröläinen H, Hynynen E, et al. (2022). Evaluation of nocturnal vs. morning measures of heart rate indices in young athletes. *PLoS ONE* 17:e0262333. https://pmc.ncbi.nlm.nih.gov/articles/PMC8730395

Monitoring and interpretation

- Plews DJ, Laursen PB, Kilding AE, Buchheit M (2012). Heart rate variability in elite triathletes, is variation in variability the key to effective training? A case comparison. *Eur J Appl Physiol* 112:3729–3741. doi:10.1007/s00421-012-2354-4
- Plews DJ, Laursen PB, Stanley J, Kilding AE, Buchheit M (2013). Training adaptation and heart rate variability in elite endurance athletes: opening the door to effective monitoring. *Sports Med* 43:773–781. doi:10.1007/s40279-013-0071-8
- Buchheit M (2014). Monitoring training status with HR measures: do all roads lead to Rome? *Front Physiol* 5:73. doi:10.3389/fphys.2014.00073
- Altini M, Plews D (2021). What is behind changes in resting heart rate and heart rate variability? A large-scale analysis of longitudinal measurements acquired in free-living. *Sensors* 21:7932. https://pmc.ncbi.nlm.nih.gov/articles/PMC8659706
- Altini M. HRV trends: going beyond daily scores (blog, practice). https://medium.com/@altini_marco/heart-rate-variability-hrv-trends-going-beyond-daily-scores-d32609c1eddd
- Le Meur Y, Pichon A, Schaal K, et al. (2013). Evidence of parasympathetic hyperactivity in functionally overreached athletes. *Med Sci Sports Exerc* 45:2061–2071. (from memory, not re-checked)

HRV-guided training

- Kiviniemi AM, Hautala AJ, Kinnunen H, Tulppo MP (2007). Endurance training guided individually by daily heart rate variability measurements. *Eur J Appl Physiol* 101:743–751. doi:10.1007/s00421-007-0552-2
- Vesterinen V, Nummela A, Heikura I, et al. (2016). Individual endurance training prescription with heart rate variability. *Med Sci Sports Exerc* 48:1347–1354. https://pubmed.ncbi.nlm.nih.gov/26909534/
- Javaloyes A, Sarabia JM, Lamberts RP, Moya-Ramon M (2019). Training prescription guided by heart-rate variability in cycling. *Int J Sports Physiol Perform* 14:23–32. https://pubmed.ncbi.nlm.nih.gov/29809080/
- Javaloyes A, et al. (2020). Training prescription guided by heart rate variability vs. block periodization in well-trained cyclists. *J Strength Cond Res*. https://pubmed.ncbi.nlm.nih.gov/31490431/
- Nuuttila OP, et al. (2022). Individualized endurance training based on recovery and training status in recreational runners. *Med Sci Sports Exerc*. https://pmc.ncbi.nlm.nih.gov/articles/PMC9473708 (summary not fully verified)
- Granero-Gallegos A, González-Quílez A, Plews D, Carrasco-Poyatos M (2020). HRV-based training for improving VO2max in endurance athletes: a systematic review with meta-analysis. *IJERPH* 17:7999. https://pmc.ncbi.nlm.nih.gov/articles/PMC7663087
- Manresa-Rocamora A, Sarabia JM, Javaloyes A, Flatt AA, Moya-Ramón M (2021). Heart rate variability-guided training for enhancing cardiac-vagal modulation, aerobic fitness, and endurance performance: a methodological systematic review with meta-analysis. *IJERPH* 18:10299. https://pmc.ncbi.nlm.nih.gov/articles/PMC8507742
- Meta-analysis on HRV-guided endurance training (2021), *J Sci Med Sport*, PubMed 34489178 (authorship believed Düking et al., unverified). https://pubmed.ncbi.nlm.nih.gov/34489178/

Artefacts and device accuracy

- Lipponen JA, Tarvainen MP (2019). A robust algorithm for heart rate variability time series artefact correction using novel beat classification. *J Med Eng Technol* 43:173–181. doi:10.1080/03091902.2019.1640306
- Reference implementations: systole RR correction https://embodied-computation-group.github.io/systole/auto_examples/Artefacts/plot_RRCorrection.html ; hrvester https://sims1253.github.io/hrvester/reference/classify_hrv_artefacts_lipponen.html ; MATLAB https://www.mathworks.com/matlabcentral/fileexchange/107779-hrv-artifact-correction ; NeuroKit2 `signal_fixpeaks` (method "kubios").
- Artifact correction in short-term HRV during strenuous physical exercise (2020). *Sensors* 20:6372. https://pmc.ncbi.nlm.nih.gov/articles/PMC7664660
- Berntson GG, Quigley KS, Jang JF, Boysen ST (1990). An approach to artifact identification: application to heart period data. *Psychophysiology* 27:586–598. (from memory)
- Malik M, Farrell T, Cripps T, Camm AJ (1989). Heart rate variability in relation to prognosis after myocardial infarction: selection of optimal processing techniques. *Eur Heart J* 10:1060–1074. (from memory; origin of the 20 % filter)
- Gilgen-Ammann R, Schweizer T, Wyss T (2019). RR interval signal quality of a heart rate monitor and an ECG Holter at rest and during exercise. *Eur J Appl Physiol* 119:1525–1532. doi:10.1007/s00421-019-04142-5 – https://pubmed.ncbi.nlm.nih.gov/31004219/
- Bluetooth SIG. Heart Rate Service v1.0 specification (RR in 1/1024 s). https://www.bluetooth.com/wp-content/uploads/Files/Specification/HTML/HRS_v1.0/out/en/index-en.html
- Polar BLE SDK (GitHub) and `PolarH10OfflineExerciseApi` docs. https://github.com/polarofficial/polar-ble-sdk ; https://polarofficial.github.io/polar-ble-sdk/polar-sdk-android/com/polar/sdk/api/PolarH10OfflineExerciseApi.html ; RR-format issue: https://github.com/polarofficial/polar-ble-sdk/issues/343
- Polar H10 white paper. https://polar.com/img/static/whitepapers/pdf/polar-h10-heart-rate-sensor-white-paper.pdf

Sleep

- Walsh NP, Halson SL, Sargent C, et al. (2021). Sleep and the athlete: narrative review and 2021 expert consensus recommendations. *Br J Sports Med* 55:356–368. doi:10.1136/bjsports-2020-102025 – https://researchonline.ljmu.ac.uk/id/eprint/16297/
- Phillips AJK, Clerx WM, O'Brien CS, et al. (2017). Irregular sleep/wake patterns are associated with poorer academic performance and delayed circadian and sleep/wake timing. *Sci Rep* 7:3216. https://dspace.mit.edu/entities/publication/a214837c-309b-488e-85a8-d103e4bf826e ; GGIR SRI implementation: https://rdrr.io/cran/GGIR/man/CalcSleepRegularityIndex.html
- Fischer D, Klerman EB, Phillips AJK (2021). Measuring sleep regularity: theoretical properties and practical usage of existing metrics. *Sleep*. https://pubmed.ncbi.nlm.nih.gov/33864369/
- Radha M, Fonseca P, Moreau A, et al. (2019). Sleep stage classification from heart-rate variability using long short-term memory neural networks. *Sci Rep* 9:14149. https://pmc.ncbi.nlm.nih.gov/articles/PMC6775145
- Radha M, Fonseca P, Moreau A, et al. (2021). A deep transfer learning approach for wearable sleep stage classification with photoplethysmography. *npj Digit Med* 4:135. https://www.nature.com/articles/s41746-021-00510-8.pdf
- Fonseca P, et al. (2023). Sleep stage classification using PPG and accelerometry. *Sci Rep*. https://link.springer.com/10.1038/s41598-023-36444-2
- Schipper F, van Sloun RJG, Grassi A, et al. / Fonseca P (2024). Overnight sleep staging using chest-worn accelerometry. *Sensors* 24:5717. https://pmc.ncbi.nlm.nih.gov/articles/PMC11398147
- Carney CE, et al. (2012). The Consensus Sleep Diary: standardizing prospective sleep self-monitoring. *Sleep* 35:287–302. (from memory)

Subjective measures

- Saw AE, Main LC, Gastin PB (2016). Monitoring the athlete training response: subjective self-reported measures trump commonly used objective measures: a systematic review. *Br J Sports Med* 50:281–291. doi:10.1136/bjsports-2015-094758 – https://pmc.ncbi.nlm.nih.gov/articles/PMC4789708
- Hooper SL, Mackinnon LT (1995). Monitoring overtraining in athletes: recommendations. *Sports Med* 20:321–327. (from memory)
- McLean BD, Coutts AJ, Kelly V, McGuigan MR, Cormack SJ (2010). Neuromuscular, endocrine, and perceptual fatigue responses during different length between-match microcycles in professional rugby league players. *Int J Sports Physiol Perform* 5:367–383. (from memory)
- Kellmann M, Kölling S, et al. Acute Recovery and Stress Scale / Short Recovery and Stress Scale. (from memory)

# 01 – Endurance Exercise Physiology and Threshold Diagnostics

Research strand for the first specification of a local-only Android fitness app (Pixel 8 Pro / GrapheneOS, Polar H10 with RR + HR + optional ECG 130 Hz + ACC, phone GPS). Single user, technically literate amateur athlete, no lab.

Status: research draft, 2026-12-08. Claims that could not be checked against a primary source during research are marked **[unverified]**. Evidence grades used below:

- **Strong**: replicated, peer-reviewed, validated against lab criterion with acceptable individual-level error.
- **Moderate**: peer-reviewed with group-level agreement but wide individual limits of agreement, or limited populations.
- **Weak / practitioner**: coaching heuristics, vendor white papers, single-lab evidence.

---

## 0. Executive summary

| Topic | Recommendation | Class |
|---|---|---|
| HRmax | Default from Tanaka (208 − 0.7·age), always overridable; best = highest *validated* observed HR (auto-detected from sessions) or a guided field test | MVP |
| HRmax field test | Guided running (hill/track) and cycling ramp-to-exhaustion protocols with PAR-Q+ gate and plateau/artefact validation | MVP |
| LT1/VT1 (aerobic threshold) | DFA α1 ramp test (HRVT1 at α1 = 0.75), labelled as an *estimate* with uncertainty; talk-test cross-check | MVP (with caveats) |
| LT2/VT2 (anaerobic threshold) | 30-min solo time trial (Friel LTHR = avg HR of last 20 min) as primary; DFA α1 = 0.5 as secondary display | MVP |
| Critical speed (running) | From 2–4 maximal efforts (e.g. 3 and 12 min, or race results) via linear distance–time model | Later (v1.x) |
| Conconi / HR deflection point | Omit as threshold method (poor reliability, absent in many athletes) | Omit |
| Respiratory rate from RR/ECG | Display only, experimental | Later / experimental |
| Zones | Default 5-zone threshold-anchored (LTHR-based) displayed also as 3 aggregated "Seiler" zones; %HRR and %HRmax as fallbacks | MVP |
| Training load | Banister TRIMP (primary), Edwards TRIMP, Lucia TRIMP once thresholds known; session-RPE × minutes always recorded | MVP |
| Fitness/fatigue | CTL/ATL/TSB (42/7-day EWMA) labelled as heuristic | MVP |
| Monotony/strain (Foster) | Cheap to compute, show weekly | MVP |
| ACWR | Omit as injury-risk indicator; at most a neutral "load ramp rate" | Omit |
| VO2max estimate | Submaximal HR–speed regression on flat steady runs, with explicit ±5–10 % uncertainty; Uth ratio as rough fallback | Later |
| Efficiency trend (pace-at-HR, aerobic decoupling) | Speed at fixed HR on GAP-corrected flat steady segments; Pa:HR decoupling | MVP (decoupling), Later (trend model) |
| HRR60 | Auto-detect after hard efforts; guided standardised version | MVP (simple), Later (standardised) |

---

## 1. Maximal heart rate (HRmax)

### 1.1 Prediction formulas and their error

| Formula | Equation | Derivation | Error |
|---|---|---|---|
| Fox / "220 − age" | 220 − age | Not derived from a proper regression; traced to Fox et al. 1971 summary of ~10 studies (Robergs & Landwehr 2002) | SEE ≈ 10–12 bpm; systematically underestimates HRmax in older adults |
| Tanaka et al. 2001 | 208 − 0.7·age | Meta-analysis of 351 studies, 18,712 subjects + lab cross-validation (n = 514) | SEE ≈ 10 bpm (secondary sources; original full text not checked) |
| Gellish et al. 2007 | 207 − 0.7·age | Longitudinal, repeated tests (n = 132, 908 tests) | Prediction interval ≈ ±5–8 bpm reported by authors **[unverified exact figure]**; showed minimal bias in an independent treadmill sample (n = 99) |
| Nes et al. 2013 (HUNT) | 211 − 0.64·age | 3,320 healthy adults, treadmill | SEE 10.8 bpm |

Key points:

- All formulas have an individual SEE of ~10 bpm, i.e. a 95 % range of roughly ±20 bpm. Any zone system built on a predicted HRmax can be off by a full zone for an individual.
- Tanaka, Gellish and Nes agree within ~3 bpm for ages 20–60; Fox diverges with age. Differences between modern formulas are much smaller than their individual error, so the choice among them is a minor issue. Use Tanaka as default (largest data base, sex-independent), show the ±10 bpm uncertainty, and push the user towards a measured value.
- HRmax is sport-specific: cycling HRmax is commonly 5–10 bpm lower than running HRmax in the same person (well-known from lab literature; exact magnitude varies). Store HRmax **per sport**.

### 1.2 Field test protocols

There is no single "validated field HRmax test" in the sense of a gold-standard protocol; the criterion is a maximal graded exercise test (GXT) in a lab. Field protocols aim to produce volitional exhaustion with a fast final ramp after a proper warm-up. Commonly recommended (coaching literature, ACSM-style GXT principles):

**Running – hill/track protocol (recommended for the app):**
1. Warm-up 15–20 min easy, including 3–4 strides.
2. 3 min at a hard but controlled effort (≈ 5 km race pace).
3. 2–3 min easy jog recovery.
4. Final: 2–3 min progressive run up a moderate hill (4–8 %) or on track, increasing pace every 30 s, last 30–60 s all-out sprint.
5. Cool-down ≥ 10 min.
Rationale: heart rate kinetics need ~2–3 min of near-maximal work to approach HRmax; a prior hard bout primes kinetics.

**Running – incremental track/treadmill (alternative, also yields thresholds):** increase speed by 0.5 km/h every 1 min from easy pace until exhaustion (8–12 min total ramp). This doubles as a DFA α1 ramp (see 2.1), so one test can give HRVT1, HRVT2 and a peak HR.

**Cycling – ramp to exhaustion (indoor trainer, ERG or by feel):** after a 10–15 min warm-up start at ~100 W (or RPE 3/10) and increase 20–25 W/min (or 1 RPE step per minute without a power meter) to volitional exhaustion; final 30 s seated all-out sprint. Expect ramp duration 8–15 min.

Notes for the app:
- Without a power meter, cycling ramps are guided by RPE and cadence/gear; the app can only guide via timers, audio cues and HR display.
- Peak HR from any single test is a lower bound for true HRmax. Race results (5 km–10 km finishes) frequently yield equal or higher HR.
- Recommend retesting no more often than every 6–12 months for HRmax (it changes slowly with age; it changes little with training).

### 1.3 Safety prerequisites and contraindications

The app must show a pre-test screening step before any maximal or near-maximal test (HRmax, ramp, 30-min TT, CS trials). Base on **PAR-Q+** (Warburton et al. 2011/updated yearly) and ACSM preparticipation screening (Riebe et al. 2015):

Ask / warn (do not test, consult a physician) if any of:
- Known cardiovascular, metabolic or renal disease, or symptoms suggestive of them (chest pain/pressure at rest or exertion, unexplained dyspnoea, dizziness or syncope, palpitations/irregular heartbeat, ankle oedema, intermittent claudication, known heart murmur).
- Family history of sudden cardiac death < 50 years or known inherited cardiac conditions.
- Uncontrolled hypertension (resting ≥ 160/100 mmHg is a common cut-off in screening guidance) **[unverified as a single authoritative cut-off]**.
- Acute illness, fever, or infection within the last ~2 weeks (myocarditis risk; especially after viral infection).
- Current injury, pregnancy, medications affecting HR (beta-blockers make HR-based tests invalid).
- Not habitually active, or > 35–40 years and unaccustomed to vigorous exercise: suggest medical clearance first.

Stop-test criteria to display during the test: chest pain, severe breathlessness out of proportion, dizziness/light-headedness, confusion, pallor, palpitations, sudden HR drop during increasing load, nausea.

Practical: test well-rested (no hard session in prior 48 h), not after alcohol, not in heat, hydrated, 2–3 h after a meal, preferably with someone present. The app must state clearly that it is not a medical device.

### 1.4 Detecting and validating a "true max" from data

Lab criteria for VO2max (plateau in VO2, RER ≥ 1.10, HR within 10 bpm of predicted, lactate ≥ 8 mmol/L) mostly cannot be used. HR-only proxies:

**Artefact rejection first** (from RR stream, not the BLE HR field):
1. Compute instantaneous HR from RR intervals.
2. Reject RR values outside 240–2000 ms (HR 30–250 bpm) — absolute physiological bounds.
3. Reject RR deviating > 20 % from a local median of the surrounding 5–11 beats (Malik-style relative criterion; tighten to 5–10 % at high HR).
4. Compute "peak HR" as the highest value of a **rolling 5-s mean** (or median of RR over the last 5–10 beats), not a single beat.
5. Reject peaks where the HR rise rate is non-physiological: > ~10 bpm/s step changes not preceded by matching load change **[heuristic]**.
6. Require artefact rate in the 60 s around the peak < 5 %.

**Plateau / "true max" plausibility heuristics** (score, not binary):
- HR increase over the final 60 s of the ramp ≤ 2–3 bpm while effort (speed/RPE) still rose → plateau (strong indication).
- Effort duration of the final maximal segment ≥ 2 min.
- Peak HR ≥ 95 % of age-predicted (Tanaka) or ≥ previous validated max − 3 bpm.
- User-reported RPE ≥ 9/10 (CR-10) / ≥ 19 (Borg 6–20) at end.
- Recovery behaviour: HR falls immediately after stop (no flat-line artefact).
- Result label: "validated max", "probable max (no plateau)", "submaximal / not accepted".

**Passive HRmax tracking:** after every session, compute rolling 5-s peak HR with the same artefact rules; if it exceeds the stored HRmax by ≥ 1 bpm and passes artefact checks, prompt the user ("New peak HR 192 in today's run — set as HRmax?") rather than auto-updating. Auto-updates from chest-strap glitches (static, dry electrodes at start of run, cadence lock) are a well-known failure in consumer apps.

---

## 2. Thresholds without a lab

Terminology (Meyer et al. 2005; Jamnick et al. 2020; Jones et al. 2019): two thresholds partition intensity into three domains.

- **LT1 / VT1 / aerobic threshold / GET**: first rise of lactate above baseline; moderate → heavy domain boundary. Typically 60–75 % VO2max, 75–85 % HRmax (very individual).
- **LT2 / VT2 / RCP / MLSS / critical power-speed**: highest sustainable steady state; heavy → severe domain boundary. Typically 85–92 % HRmax in trained athletes.
- MLSS, CP/CS, RCP and "LT2" are related but not identical; CP/CS typically lies slightly above MLSS (Jones et al. 2019).

### 2.1 DFA α1 from RR intervals (HRVT1, HRVT2)

**Principle.** Detrended fluctuation analysis, short-term scaling exponent α1 (box sizes 4–16 beats), quantifies fractal correlation of beat-to-beat intervals. At rest/low intensity α1 ≈ 1.0–1.5 (correlated); with rising intensity it decreases, crossing ≈ 0.75 near VT1 and ≈ 0.5 (uncorrelated, white noise) near VT2. It is dimensionless and HR-independent, which is why fixed thresholds were proposed (Gronwald et al. 2020; Rogers et al. 2021a,b).

**Evidence.**
- Rogers, Giles, Draper, Hoos & Gronwald 2021 (*Front Physiol* 11:596567): n = 15, treadmill ramp; HR at α1 = 0.75 agreed closely with HR at VT1 (Bland–Altman, ICC). Small, mostly male recreational sample.
- Rogers, Giles, Draper, Mourot & Gronwald 2021 (*J Funct Morphol Kinesiol* 6(2)) **[article number/DOI not checked]**: α1 = 0.5 vs VT2/RCP; moderate agreement.
- Sempere-Ruiz et al. 2024 (*Front Physiol* 15:1329360): untrained adults, cycling; 0.75 and 0.5 reliable/valid, best in power output terms.
- Tanner, Millet & Bourdillon 2024 (*Sports Med Open*, doi:10.1186/s40798-024-00768-8): systematic review & meta-analysis of HRVT1/HRVT2 validity. Pooled results suggest group-level agreement with wide individual limits of agreement **[pooled numbers not verified; full text not retrieved]**.
- Critical/negative: Mateo-March et al. 2023 (trained cyclists, 2-min stage test): unsatisfactory agreement between GET and α1 for VT1 and VT2 **[attribution inferred from search record]**; a 2024 Rogers, Fleitas-Paniagua & Murias study found the fixed 0.75 cut-off agreed inconsistently with GET and individually derived α1 cut-offs agreed better; a 2026 *Physiological Reports* study in trained male adults (4-min stepwise cycling) reported poor agreement of HRVT1 with LT1/VT1, with personalised variants still showing substantial mean bias.
- Fatigue/durability: α1 declines with prolonged exercise and fatigue at a given intensity; HRVT1 measured in a fatigued state shifts. Tests should be done fresh (van Rassel et al. 2023, *J Sports Sci*, chest-belt α1 VT1 study; caution "only in a non-fatigued state").

**Device suitability.** Rogers et al. 2021 (*Sensors* 21:821) used Polar **H7**: device bias −4 bpm in HRVT vs ECG; artefacts 1–3 % introduced small bias in α1, 6 % gave proportional bias up to 19 %, but HRVT (in bpm) stayed within 1 bpm after Kubios correction. Schaffarczyk et al. 2022 (*Sensors* 22:6536) validated the **Polar H10** against 12-lead ECG for HRV at rest and during incremental exercise: good agreement for α1-derived thresholds **[magnitudes not verified]**. The H10 is the de-facto reference consumer device for this use (FatMaxxer, Runalyze, AI Endurance, Kubios all recommend it).

**Overall validity:** Moderate. Group-mean agreement with VT1 typically within a few bpm; individual limits of agreement commonly ±10–15 bpm **[order of magnitude from multiple studies, not a pooled figure]**; HRVT2 is weaker than HRVT1. Some individuals never show a clean crossing or have α1 starting below 0.75 at low intensity. Treat as an *estimate* to be cross-checked.

**Implementation specification.**

*Signal path:*
1. RR stream from Polar H10 (1/1024 s resolution via standard HR service; or PMD SDK). Use RR, never BLE HR values.
2. Artefact detection per beat. Options:
   - Simple (FatMaxxer): flag beat if |RR_i − RR_{i−1}| / RR_{i−1} > threshold; threshold 5 % at HR > 90 bpm, 25 % at HR < 85 bpm (interpolate between). Flagged beats are **dropped** from the DFA series (FatMaxxer) rather than interpolated.
   - Better (Kubios-like, Lipponen & Tarvainen 2019 *J Med Eng Technol*): detect ectopic/missed/extra beats from dRR series with time-varying thresholds; correct by interpolation (cubic spline) or beat merging/splitting. Recommended for post-hoc analysis.
3. Detrending of the RR window: Kubios applies smoothness-priors detrending (λ = 500) before DFA; FatMaxxer added smoothness priors later. DFA itself detrends linearly per box, so pre-detrending matters less but should match the reference implementation for comparability. **Decision:** implement DFA as in Kubios (smoothness priors λ = 500, then DFA).
4. DFA α1:
   - Input: RR series x of N beats in the window.
   - y(k) = Σ_{i=1..k} (x_i − mean(x)) (integration).
   - For each box size n in 4…16 beats: split y into non-overlapping boxes of n, fit least-squares line in each, F(n) = sqrt(mean of squared residuals).
   - α1 = slope of log10 F(n) vs log10 n via least squares.
   - Edge case: last partial box ignored (or compute forward + backward and average, as in common implementations).
5. Window: **2 min** rolling window (≈ 240–360 beats at exercise HR); recompute every 5–20 s (FatMaxxer default 20 s; Kubios 5 s). Minimum beats per window: ≥ 200 **[heuristic used by practitioners; Gronwald recommends ≥ 2 min]**.
6. Quality gate per window: artefact rate < 3 % → valid; 3–5 % → flagged "low quality"; > 5 % → discarded. (Basis: Rogers 2021 Sensors: 1–3 % small bias, 6 % meaningful bias; practitioners use 3 %, e.g. intervals.icu forum, Altini.)

*Ramp protocol (key requirement: slow enough for α1 to equilibrate, without stage-induced HR transients):*
- **Cycling:** continuous ramp, 10 min warm-up at easy intensity, then ramp ≈ +10–20 W/min (or 3-min stages of +20–25 W ≈ 7–8 W/min equivalent) to exhaustion or to α1 < 0.5. Total ramp ≥ 15 min recommended; ramps faster than ~25 W/min shift HRVT to higher HR due to α1 lag **[parameter guidance from Rogers/Gronwald group discussions, not a single paper]**.
- **Running:** treadmill +0.5 km/h per min, or field "progressive run" with pace increments of ~10 s/km every 2–3 min on flat ground; ≥ 15–20 min ramp.
- Avoid stops, sharp turns, hills, drinking — each produces RR transients.
- Fresh state: no hard training in prior 48 h; consistent time of day.

*Threshold extraction:*
1. Pair each α1 window with mean HR (and pace/power) of the same window (use window centre time; mean HR over same 2 min).
2. Take the segment of the ramp where α1 is monotonically decreasing overall (exclude warm-up).
3. Fit linear regression α1 ~ HR (Rogers' approach) on windows between α1 ≈ 1.0 and ≈ 0.4 (or between ramp start and first α1 < 0.5); solve for HR at α1 = 0.75 (HRVT1) and 0.5 (HRVT2). Also store pace/speed (running) at the same time.
4. Report quality: R² of the fit, number of valid windows (≥ 6), artefact %, whether α1 started > 1.0 and crossed 0.75 cleanly.
5. Present as "HRVT1 ≈ 148 bpm (expected uncertainty ± ~10 bpm); confirm with talk test / feel".
6. Optional (later): individualised α1 cut-off is only possible with a lab reference; not feasible.

*Real-time use (FatMaxxer-style):* live α1 display during easy runs to cap Z2 ("stay above 0.75"). Note lag (~1–2 min) and fatigue-induced decline over long sessions; label as indicative.

**What FatMaxxer does** (Ian Peake, Apache-2.0, github.com/IanPeake/FatMaxxer): Polar H10 via BLE; 2-min rolling RR window; α1 every 20 s (configurable); artefact filter ±5 %/±25 %/Auto (5 % if HR > 90, 25 % if HR < 85); shows artefact %; draws reference lines at α1 = 0.75 and 0.5; logs rr.log (HRV Logger format), RR.csv (replay up to 60×), features.csv, artifacts.log; optional ECG snapshot around artefacts (developer mode); smoothness priors option added. A Watchletic comparison showed that on identical H10 data with identical artefact % two implementations gave different α1 (1.34 vs 1.67) — **implementation details (detrending, artefact handling, box fitting) matter**, so the app should document its algorithm and ideally validate against Kubios outputs on shared recordings.

**Class:** MVP as guided test + post-hoc analysis; live α1 display later.

### 2.2 Field time trials for LT2

**30-min solo time trial (Friel LTHR).** Run or ride 30 min as hard as sustainable alone (no race, no group); LTHR = mean HR of the **last 20 min**. Popularised by Friel (Training Bible; TrainingPeaks). Evidence: practitioner-based; a 30-min all-out effort approximates intensity slightly above MLSS for most amateurs; HR at that intensity is a reasonable LT2 proxy. Peer-reviewed validation of the exact Friel rule is thin **[no direct validation study found]**. Test–retest reliability of time-trial mean HR is generally good (typical error ~2–3 %) **[unverified magnitude]**. Strengths: robust, needs only HR, also yields threshold pace. Weaknesses: pacing skill, motivation, terrain/wind; must be flat route or repeatable loop.
- Implementation: guided warm-up (15 min incl. 3×1 min build), 30-min timer, at 10 min a cue "LTHR window starts". Store LTHR (sport-specific) and threshold pace = mean GAP over last 20 min (or full 30 min avg pace).
- **Class: MVP (primary LT2 method).**

**20-min test (Coggan FTP derivative).** FTP ≈ 0.95 × 20-min mean power (cycling); for HR, Friel's 20-min variant: LTHR ≈ 0.95 × mean HR of a 20-min solo TT **[practitioner rule]**. The 0.95 factor is population-level and inaccurate for individuals; the 30-min version needs no factor for HR. **Class: optional alternative** (later).

**Critical speed / critical power (CS/CP).** Hyperbolic speed–duration relationship; distance = CS·t + D′ (linear model). Two to four maximal efforts between ~2 and ~15 min (e.g. 3 min and 12 min, or 1,200 m and 3,600 m; or race results). CS is the most physiologically grounded field threshold (Jones et al. 2019, *Med Sci Sports Exerc* "Critical power: redefining the gold standard"; Poole et al. 2016). CS/CP typically lies slightly above MLSS. 3-min all-out test is an alternative but may overestimate CP (~25 W in a running-relevant comparison) and is pacing-sensitive.
- Implementation: least-squares on (t_i, d_i) pairs, report CS, D′, R², SEE of CS; require ≥ 2 efforts within ≤ 2–3 weeks; durations differing by ≥ 2× (e.g. 3 and 12 min); outlier and pacing checks; GPS on a track/flat with good accuracy. HR at CS can be derived from training data (steady efforts near CS pace).
- Also derive from best efforts in normal training (mean-maximal speed curve) — automatic, but needs maximal efforts to be valid.
- **Class: Later (v1.x)**; high value for runners.

### 2.3 Conconi test and heart-rate deflection point (HRDP)

Conconi et al. 1982: incremental run with speed increases each 200 m; HR–speed relation becomes non-linear (deflection) at the "anaerobic threshold". Criticism: Jones & Doust 1995 found deflection in both of two tests in only 6/15 trained runners; Jones & Doust 1997 found poor validity; Jeukendrup et al. 1997 attributed problems to the protocol (stage duration shrinking as speed rises); Bodner & Rhodes 2000 review (*Sports Med* 30:31–46): validity uncertain; deflection highly protocol-dependent and absent in a substantial fraction of individuals. HRDP may coincide with LT2 at group level in some protocols, but individual reliability is poor and detection is subjective.
- **Class: Omit as a threshold method.** At most, plot HR vs speed from any ramp test so the user can see the curve (no automatic "threshold").

### 2.4 Talk test

Last stage at which the user can comfortably recite a standard passage (e.g. ~30–40 words) ≈ VT1; "equivocal" stage ≈ between VT1 and VT2; cannot speak comfortably ≈ above VT1/near VT2. Reviews: Reed & Pipe 2014 (*Curr Opin Cardiol*, narrative); Vieira et al. 2022 (*Rev Cardiovasc Med*, systematic, cardiopulmonary patients): last positive stage correlates with VT1; Rodríguez-Marroyo et al. 2013 in well-trained cyclists. Moderate validity, zero equipment, good as a **cross-check** for HRVT1.
- Implementation: during the DFA α1 ramp (or a separate stepped run with 2-3 min stages) prompt at the end of each stage "Read the passage aloud — comfortable / not sure / not comfortable?" (tap buttons). Record HR at last "comfortable" stage. Note: speaking disturbs RR (breathing artefacts affect α1), so prompt only in the last 20 s of a stage and exclude those seconds from α1 windows, or run it as a separate test.
- **Class: MVP (as cross-check / fallback).**

### 2.5 HR drift / aerobic decoupling as a threshold indicator

Friel: Pa:HR decoupling = (pace:HR ratio of first half − second half) / first half. < 5 % over a 1–2 h steady effort at a given HR suggests that HR is at or below aerobic threshold and aerobic endurance is good; 5–10 % moderate; > 10 % likely above AeT. Uphill Athlete's "AeT drift test": 60 min treadmill or flat run at a constant HR near estimated AeT; if drift < 3.5–5 % the HR is at/below AeT. These are **practitioner heuristics without a validation study** (Friel himself states there is no hard research-based rule). Confounders: heat, dehydration, glycogen depletion, terrain, wind, pacing changes, warm-up.
- **Class: MVP as a session metric (decoupling), labelled heuristic; Later as a guided "AeT drift test".**

### 2.6 Respiratory rate from RR / ECG

ECG-derived respiration (EDR) and RR-based respiratory frequency (RSA band tracking) can identify ventilatory thresholds in principle (VT2 ≈ respiratory compensation, steep RF rise). Rogers, Schaffarczyk & Gronwald 2022 (*Sensors* 22:7156): Kubios RF from Polar H10 RR vs gas exchange during cycling ramp: r = 0.85, SEE 4.2 breaths/min, median bias ~1 breath/min, wide limits of agreement; Movesense ECG better (r = 0.95). Prigent et al. 2021 (*Sensors* 21:5651): treadmill running to exhaustion, H10 RR-derived breathing rate errors 5.5–7.6 %. No validation of H10-derived RF for **threshold detection** was found. Running cadence–breathing coupling and high HR (RSA amplitude collapses) make it harder.
- **Class: Later / experimental** — log ECG optionally to allow future EDR; show RF trend only as "experimental".

### 2.7 Summary: which threshold methods

| Method | Threshold | Validity | Equipment | Class |
|---|---|---|---|---|
| DFA α1 ramp (0.75) | VT1 | Moderate (group good, individual ±~10 bpm) | H10 | **MVP** |
| DFA α1 ramp (0.5) | VT2 | Weak–moderate | H10 | MVP (secondary display) |
| 30-min TT (LTHR) | LT2 | Moderate (practitioner, robust) | HR (+GPS) | **MVP** |
| 20-min TT ×0.95 | LT2 | Weak–moderate | HR/power | Later (optional) |
| Talk test | VT1 | Moderate | none | **MVP** (cross-check) |
| Critical speed (2–4 TTs) | ≈ heavy/severe boundary | Strong (physiologically) | GPS (track ideal) | Later |
| Aerobic decoupling / drift test | AeT | Weak (heuristic) | HR+GPS | MVP metric / Later test |
| Conconi / HRDP | LT2 | Weak, unreliable | HR+GPS | **Omit** |
| Respiratory rate (RR/ECG) | VT1/VT2 | Unvalidated for thresholds | H10 ECG | Experimental |
| %HRmax rules (e.g. LT2 = 90 % HRmax) | both | Weak (± wide) | none | Fallback only |

Recommended combined MVP workflow: (1) one ramp test → HRVT1, HRVT2, peak HR (+ optional talk-test prompts); (2) a 30-min TT 1–2 weeks later → LTHR; (3) app compares HRVT2 vs LTHR and shows both; zones anchored to LTHR (upper) and HRVT1/talk (lower) when available.

---

## 3. Zone models

### 3.1 Options

- **3-zone (physiological, Seiler & Kjerland 2006; Seiler 2010):** Z1 < VT1/LT1, Z2 between VT1 and VT2, Z3 > VT2. Best physiological grounding (intensity domains); used in training-intensity-distribution research (polarised/pyramidal). Requires two thresholds.
- **5-zone:** common in practice. Variants: %HRmax (e.g. 50–60/60–70/70–80/80–90/90–100 %, Edwards; Polar default), Friel %LTHR (Run: Z1 < 85 %, Z2 85–89 %, Z3 90–94 %, Z4 95–99 %, Z5a 100–102 %, Z5b 103–106 %, Z5c > 106 %; Bike: Z1 < 81 %, Z2 81–89 %, Z3 90–93 %, Z4 94–99 %, Z5a 100–102 %, Z5b 103–106 %, Z5c > 106 %) **[Friel percentages from TrainingPeaks articles; verify before implementing]**.
- **7-zone:** Coggan power zones (and Friel's 5a/b/c) — fine resolution mostly meaningful for power; for HR, upper zones are poorly separated because HR lags and saturates (HR cannot discriminate VO2max intervals from anaerobic efforts).
- **%HRR (Karvonen):** target = HRrest + p·(HRmax − HRrest). Better tracks %VO2R than %HRmax (Swain & Leutholtz 1997) but still anchors to HRmax, so carries HRmax error; requires reliable HRrest (morning RHR available from the recovery strand).
- **%HRmax:** simplest, worst individual accuracy (same %HRmax maps to very different lactate states across individuals; Hofmann/Tschakert critique of "fixed percentages").

Evidence: threshold-anchored zones are physiologically superior to %HRmax/%HRR because individual thresholds vary widely as a fraction of max (e.g. VT1 from ~65 % to > 85 % HRmax) (Meyer et al. 2005; Mann, Lamberts & Lambert 2013, *Sports Med* 43:613 "Methods of prescribing relative exercise intensity: physiological and practical considerations").

### 3.2 Recommendation

- **Default:** 5-zone **threshold-anchored** model defined by two anchors: LT1 (HRVT1 / talk) and LT2 (LTHR / HRVT2). Proposed boundaries:
  - Z1 Recovery: < LT1 − 10 bpm
  - Z2 Endurance: LT1 − 10 bpm … LT1
  - Z3 Tempo: LT1 … 95 % of LT2
  - Z4 Threshold: 95 % … 100 % of LT2
  - Z5 VO2/Anaerobic: > LT2
  (These boundaries are a **design choice**, not taken from a study; they guarantee that Z1+Z2 = below LT1, Z3+Z4 = between thresholds, Z5 = above LT2, so the 5-zone model always aggregates cleanly into the 3-zone model.)
  Always also display the **3-zone aggregation** (below LT1 / LT1–LT2 / above LT2) for intensity-distribution analysis.
- **Fallback hierarchy** when anchors are missing: (a) LTHR only → Friel %LTHR; (b) HRmax + HRrest → %HRR (Karvonen) with LT1 ≈ 70 % HRR, LT2 ≈ 85–88 % HRR **[typical ranges, highly individual]**; (c) HRmax only → %HRmax (5-zone 50/60/70/80/90). Always show which anchor is used and its source (measured/test/formula) and confidence.
- Let the user choose the model (3/5/7), the anchor method, and manually edit any boundary; zones are **per sport** and **versioned by date** (so historical sessions keep the zones valid at that time; recompute only on user request).

---

## 4. Training load and fitness metrics (HR + GPS only)

Notation: t in minutes, HRr = (HR − HRrest)/(HRmax − HRrest) (fractional heart rate reserve), computed per sample (1 Hz) and summed.

### 4.1 Banister TRIMP (Banister 1991; Morton, Fitz-Clarke & Banister 1990)

TRIMP = Σ Δt · HRr · 0.64 · e^(1.92·HRr) (men); women: 0.86 · e^(1.67·HRr). (Some implementations, e.g. GoldenCheetah, use 0.64 for both sexes and change only the exponent — the original 0.86 coefficient for women is from Morton et al. 1990 **[not re-verified from primary source]**.) Compute per second (Δt = 1/60 min) rather than from session mean HR (mean-HR TRIMP underestimates interval sessions).
- Validity: moderate; correlates with sRPE and lactate-based loads; exponential weighting based on a generic lactate curve, not individual. **MVP (primary HR load).**

### 4.2 Edwards TRIMP (Edwards 1993)

Σ (minutes in zone_i × i), zones 50–60, 60–70, 70–80, 80–90, 90–100 % HRmax → weights 1–5. Simple, arbitrary weights, step discontinuities. **MVP (cheap, secondary)**.

### 4.3 Lucia TRIMP (Lucia et al. 2003)

Σ (minutes in zone × weight) with Z1 < VT1 (×1), Z2 VT1–VT2 (×2), Z3 > VT2 (×3). Individualised (threshold-based) but coarse. **MVP once thresholds exist**; it maps directly onto the 3-zone model. (Individualised TRIMP, iTRIMP by Manzi et al. 2009, needs a lab lactate curve — omit.)

### 4.4 hrTSS

TrainingPeaks hrTSS: scales HR-based load so that 1 h at LTHR = 100 points. Practical implementation: hrTSS = TRIMP_session / TRIMP_(60 min at LTHR) × 100, using Banister TRIMP **[TrainingPeaks' exact proprietary formula not published; this is a common open approximation]**. Advantage: unit comparable with power TSS/rTSS conventions. **MVP as a display scaling of TRIMP** (the app should choose *one* primary load unit to avoid confusion; recommended: hrTSS-scaled TRIMP labelled "Load").

### 4.5 Session-RPE (Foster et al. 2001)

sRPE load = CR-10 RPE (asked ~30 min post-session) × duration (min). Well validated across sports, correlates with HR-based TRIMP (r ≈ 0.5–0.9), works for strength training too (useful for unifying with the strength strand). **MVP — always prompt.**

### 4.6 Monotony and strain (Foster 1998)

Weekly: Monotony = mean(daily load) / SD(daily load) over 7 days (rest days = 0); Strain = weekly total load × monotony. Foster associated monotony > 2.0 with illness/overreaching risk in a small sample — treat thresholds as heuristic. **MVP (cheap), mark heuristic.**

### 4.7 CTL / ATL / TSB (Banister impulse–response, simplified)

Banister's fitness–fatigue model: Performance(t) = p0 + k1·Σ w(s)e^(−(t−s)/τ1) − k2·Σ w(s)e^(−(t−s)/τ2). The popular Coggan/TrainingPeaks simplification uses exponentially weighted moving averages:
- CTL_t = CTL_{t−1} + (Load_t − CTL_{t−1}) · (1 − e^(−1/42)) (≈ /42)
- ATL_t = ATL_{t−1} + (Load_t − ATL_{t−1}) · (1 − e^(−1/7))
- TSB_t = CTL_{t−1} − ATL_{t−1} (use previous day's values = "form" going into today)
Validity: the full Banister model fits individual data retrospectively but has poor predictive power and unstable parameters (Hellard et al. 2006, *Med Sci Sports Exerc*; Busso 2003). Using fixed τ1 = 42, τ2 = 7 and k1 = k2 is a convention, not individual physiology. **MVP as descriptive trend ("fitness/fatigue/form") with explicit caveat; do not present predictions.** Needs ≥ 6 weeks of history to be meaningful (seed CTL with estimated average if importing history).

### 4.8 ACWR (Gabbett / Hulin et al.)

Acute (7-d) : chronic (28-d) load ratio, "sweet spot" 0.8–1.3, danger > 1.5. Criticism (Impellizzeri et al. 2020 *IJSPP* 15:907 "Conceptual issues and fundamental pitfalls"; Impellizzeri et al. 2020 *Sports Med* "Time to dismiss the ACWR and its underlying theory"; Lolli et al. 2019; Wang et al. 2020): mathematical coupling (acute is part of chronic), spurious correlation, arbitrary windows, no causal evidence, ratio of ratios, injury association reproducible with random chronic values. Evidence base comes from team sports. **Omit** as injury-risk metric. If anything, show neutral "weekly load change vs previous 4-week average (%)" without risk colours.

### 4.9 VO2max estimation from HR + speed

Methods:
1. **Submaximal HR–speed regression (Firstbeat-type):** during steady-state running segments, regress VO2 (estimated from speed via ACSM running equation VO2 = 3.5 + 0.2·v + 0.9·v·grade, v in m/min; or a running-economy constant) against HR; extrapolate to HRmax. Vendor validation reports ~5 % MAPE when HRmax is accurate; error rises to ~9 % if HRmax is 15 bpm too low (Firstbeat white paper, cited secondhand). Independent Garmin studies: MAPE 5–8 % (Düking et al. 2022: 5.7 %; Fēnix 6 2025: ~7 %; FR245 2025: 7.9 % with underestimation). Depends heavily on accurate HRmax, flat terrain, steady state, and assumes average running economy (biased for very economical/uneconomical runners).
2. **Uth heart-rate-ratio method (Uth et al. 2004, *Eur J Appl Physiol* 91:111):** VO2max ≈ 15.3 × HRmax/HRrest (ml/kg/min) (men; 14.5 women per Uth 2005). SEE ≈ 2.7 ml/kg/min in the derivation sample of trained men; worse in general populations and with predicted HRmax (±~8 %). Cheap but crude; ignores training-specific economy.
3. **From race/TT performance (Daniels VDOT, Daniels & Gilbert 1979):** VO2 cost of race speed / fraction sustained for the duration. Gives a "performance VO2max" (VDOT) that is often more useful for pacing than true VO2max. Requires a maximal effort.
4. **Cooper 12-min run:** VO2max = (distance_m − 504.9)/44.73; r ≈ 0.9 in original sample (Cooper 1968), less in others; requires maximal effort.

**Recommendation: Later.** If implemented: prefer VDOT from TT/race results (MVP-able cheaply because it's just a table/formula), and an HR–speed regression estimate restricted to flat (|grade| < 2 %), steady (CV of speed < 5 % over ≥ 5 min), 60–90 % HRR segments; show a rolling 4-week median and ±1 SD; label "estimate (±~5–10 %)". Keep Uth as a curiosity only.

### 4.10 Running efficiency / pace-at-HR trend

- **Efficiency Factor (EF, Friel/Coggan):** EF = mean normalised (grade-adjusted) speed / mean HR over a steady aerobic session (m/min per bpm). Trend upward = better aerobic fitness. Practitioner metric; plausible physiology (HR–VO2 relationship + speed–VO2), confounded by heat, fatigue, hydration, caffeine, terrain, cardiac drift.
- **Speed at fixed HR (e.g. pace at 140 bpm):** fit per session a linear HR–GAP relation on steady segments and evaluate at the reference HR; track over weeks with robust smoothing (e.g. median of last 5 qualifying sessions). Only use segments after ≥ 10 min warm-up, excluding the last 10 % if drift > 5 %.
- **Class:** EF — MVP; HR-normalised pace trend — Later. Record temperature (from user or external source if available) as covariate later.

### 4.11 Heart-rate recovery (HRR60)

HRR60 = HR at end of exercise − HR 60 s later. Clinical: HRR60 ≤ 12 bpm (upright active cool-down) associated with mortality (Cole et al. 1999, *NEJM* 341:1351). In athletes, HRR reflects parasympathetic reactivation; increases with fitness, may change with fatigue/overreaching (Daanen et al. 2012 *IJSPP* 7:251 review; Lamberts et al. 2010) but interpretation is ambiguous (fast HRR can occur in overreaching too). Highly protocol-dependent: exercise intensity, duration, posture (standing vs walking), environment.
- Implementation: standardised "HRR check": after a fixed effort (e.g. 3–5 min at ≥ 90 % LTHR or end of a known interval), user presses lap and stands still/walks slowly; HRR60 = HR(peak, 5-s mean at stop) − HR(5-s mean at 60 s). Also HRR30 and τ of mono-exponential fit (T30 or HR recovery time constant) later. Compare only like-with-like.
- **Class:** MVP for raw HRR60 after detected interval ends (with "protocol" tag); Later for standardised submaximal test (e.g. Lamberts Submaximal Cycle Test, LSCT).

### 4.12 Cardiac drift (session metric)

Drift = (mean HR second half − mean HR first half) / mean HR first half at constant (GAP) speed — or Pa:HR decoupling as in 2.5. Compute only for steady sessions ≥ 40 min; exclude warm-up first 10 min; require speed CV < 10 % and |grade| low or use GAP. **MVP** (shown with heuristic interpretation, no hard "good/bad").

### 4.13 Summary table

| Metric | Formula / inputs | Validity | Include |
|---|---|---|---|
| Banister TRIMP | Σ Δt·HRr·0.64e^(1.92HRr) (m), 0.86e^(1.67HRr) (f); HRrest, HRmax, 1 Hz HR | Moderate | MVP (primary) |
| Edwards TRIMP | Σ min_in_zone × (1–5), %HRmax | Moderate–weak | MVP (secondary) |
| Lucia TRIMP | Σ min × (1/2/3) by VT1/VT2 | Moderate | MVP when thresholds known |
| hrTSS | TRIMP / TRIMP(60 min@LTHR) × 100 | Same as TRIMP | MVP as scaling |
| sRPE | RPE(CR-10) × min | Strong for its purpose | MVP |
| Monotony / strain | mean/SD weekly; total × monotony | Weak–moderate | MVP (heuristic) |
| CTL/ATL/TSB | EWMA 42/7 d | Descriptive only | MVP (caveated) |
| ACWR | 7-d / 28-d | Discredited causally | Omit |
| VO2max (HR–speed) | regression to HRmax | ±5–10 % | Later |
| VDOT | race time → table | Good for pacing | Later (cheap) |
| Uth ratio | 15.3·HRmax/HRrest | Crude | Omit / curiosity |
| EF / pace-at-HR | GAP / HR on steady segments | Heuristic, useful trend | MVP (EF), Later (model) |
| HRR60 | HR_end − HR_+60 s | Moderate, protocol-dependent | MVP (raw), Later (standardised) |
| Decoupling / drift | first vs second half Pa:HR | Heuristic | MVP |

---

## 5. Data-quality requirements

### 5.1 Heart rate / RR

- Use RR intervals (H10 1/1024 s resolution) as the primary signal; derive HR at 1 Hz by time-based resampling (e.g. HR(t) = 60 000 / mean RR of beats in [t − 2.5 s, t + 2.5 s]). Keep raw RR forever (small: ~6 kB/h as 16-bit values).
- Artefact handling (see 1.4, 2.1): mark, do not silently delete; store an artefact mask. Session-level artefact % shown in the UI.
- Electrode contact problems at session start (dry strap) produce spuriously high/low HR in the first minutes: ignore first 60–120 s for peak-HR detection unless HR is plausible and RR stable.
- Cadence lock (optical sensors) does not apply to H10 but static/clothing interference does (high spurious HR in cold/dry conditions).
- BLE dropouts: gaps > 3 s are gaps; do not interpolate for TRIMP beyond 10 s; for longer gaps, exclude time from load (or impute with neighbouring mean and flag).
- HR lag: HR responds to load changes with a time constant of ~30–60 s; threshold extraction from ramps must use slow ramps or lag correction.

### 5.2 GPS speed/pace

- Raw Android GNSS (Fused or GPS provider at 1 Hz) has position noise of several metres; differentiating positions gives very noisy instantaneous pace. Prefer Doppler-derived speed (`Location.getSpeed()`, available from GNSS chipsets, typically more accurate than position differences) when `hasSpeed()` and speed accuracy is good; Pixel 8 Pro supports dual-frequency (L1/L5) GNSS, which improves accuracy **[device-level accuracy unverified]**.
- Smoothing: Kalman filter (constant-velocity model) on positions or exponential/rolling smoothing of speed; for display pace use a 10–30 s rolling window; for analysis (TT, CS, decoupling) use distance over the whole segment (cumulative distance/time), which is far more accurate than averaged instantaneous pace.
- Reject points with horizontal accuracy > 20 m, implausible speed (> 12 m/s running) or acceleration (> 5 m/s²).
- Autopause: speed < 0.5–1 m/s for > 3–5 s; exclude paused time from pace but **not** from HR-based load (HR still elevated).
- Distance on tracks/forests is underestimated (corner cutting) — for CS tests recommend a 400 m track with known distances (user enters laps) or measured routes.
- Accelerometer from H10 (or phone step counter) can provide cadence and stride-based speed fallback in poor GPS (later).

### 5.3 Elevation and grade-adjusted pace (GAP)

- Phone GPS altitude is noisy (±10–20 m); Pixel phones have a barometer — use barometric altitude (with GPS/DEM offset calibration) and smooth (e.g. 30 s / 50 m moving window) before computing grade. Or post-process against a DEM (requires offline elevation tiles; local-only constraint).
- Grade = Δaltitude / Δdistance over ≥ 50–100 m segments; clamp to ±40 %.
- GAP model: Minetti et al. 2002 (*J Appl Physiol* 93:1039) energy cost of running on slopes: Cr(i) = 155.4i⁵ − 30.4i⁴ − 43.3i³ + 46.3i² + 19.5i + 3.6 (J/kg/m, i = grade as fraction); GAP speed = v · Cr(i)/Cr(0). Minetti overestimates cost of steep downhills for real running; Strava's 2017 HR-based empirical model is an alternative (not published as formula) **[Strava model details unverified]**. Use Minetti with clamping of downhill benefit (e.g. limit to grades ≥ −10 %) as an open implementation.
- For cycling without power, speed is largely meaningless for load/efficiency (wind, drafting, gradient); rely on HR only.

### 5.4 Sampling

- HR/RR: every beat (RR) + 1 Hz HR; GPS: 1 Hz; barometer 1 Hz; ACC (H10) 25–200 Hz only if needed for cadence; ECG 130 Hz only during tests/explicit opt-in (battery, storage ~ 1 MB/h at 130 Hz × 3 bytes).
- Store all raw streams; all derived metrics must be recomputable (algorithm versions recorded) since algorithms will improve.

---

## 6. Main caveats for the spec

1. Every HR-anchored metric inherits HRmax/HRrest/threshold error; show provenance and confidence for anchors.
2. DFA α1 thresholds are promising but individually imprecise; present as estimates with cross-checks, never as lab equivalents. Implementation details change α1 values; document and test the algorithm against reference data (Kubios exports, FatMaxxer replays).
3. Load models (TRIMP, CTL/ATL/TSB, monotony) are descriptive; avoid predictive or injury-risk claims. Omit ACWR.
4. HR is affected by heat, dehydration, caffeine, illness, sleep, altitude — trends need robust statistics and context flags.
5. Maximal tests carry medical risk; mandatory screening and disclaimers.

---

## Sources

HRmax
- Tanaka H, Monahan KD, Seals DR (2001). Age-predicted maximal heart rate revisited. *J Am Coll Cardiol* 37(1):153–156. doi:10.1016/S0735-1097(00)01054-8. https://pubmed.ncbi.nlm.nih.gov/11153730/
- Gellish RL, Goslin BR, Olson RE, et al. (2007). Longitudinal modeling of the relationship between age and maximal heart rate. *Med Sci Sports Exerc* 39(5):822–829. https://pubmed.ncbi.nlm.nih.gov/17468581/
- Nes BM, Janszky I, Wisløff U, Støylen A, Karlsen T (2013). Age-predicted maximal heart rate in healthy subjects: The HUNT fitness study. *Scand J Med Sci Sports* 23(6):697–704. https://pubmed.ncbi.nlm.nih.gov/22376273/
- Robergs RA, Landwehr R (2002). The surprising history of the "HRmax = 220 − age" equation. *J Exerc Physiol Online* 5(2):1–10.
- Shookster D et al. (2020). Accuracy of commonly used age-predicted maximal heart rate equations. *Int J Exerc Sci* 13(7):1242–1250. https://pmc.ncbi.nlm.nih.gov/articles/PMC7523886
- Warburton DER et al. (2011). The Physical Activity Readiness Questionnaire for Everyone (PAR-Q+). *Health Fit J Can* 4(2):3–23. https://eparmedx.com/
- Riebe D et al. (2015). Updating ACSM's recommendations for exercise preparticipation health screening. *Med Sci Sports Exerc* 47(11):2473–2479.

DFA α1
- Gronwald T, Rogers B, Hoos O (2020). Fractal correlation properties of heart rate variability: a new biomarker for intensity distribution in endurance exercise and training prescription? *Front Physiol* 11:550572.
- Rogers B, Giles D, Draper N, Hoos O, Gronwald T (2021). A new detection method defining the aerobic threshold for endurance exercise and training prescription based on fractal correlation properties of heart rate variability. *Front Physiol* 11:596567. doi:10.3389/fphys.2020.596567. https://pmc.ncbi.nlm.nih.gov/articles/PMC7845545
- Rogers B, Giles D, Draper N, Mourot L, Gronwald T (2021). Influence of artefact correction and recording device type on the practical application of a non-linear HRV biomarker for aerobic threshold determination. *Sensors* 21(3):821. https://pmc.ncbi.nlm.nih.gov/articles/PMC7865269
- Rogers B, Giles D, Draper N, Mourot L, Gronwald T (2021). Detection of the anaerobic threshold in endurance sports: validation of a new method using correlation properties of heart rate variability. *J Funct Morphol Kinesiol* 6(2):38. **[volume/article number unverified]**
- Schaffarczyk M, Rogers B, Reer R, Gronwald T (2022). Validity of the Polar H10 sensor for heart rate variability analysis during resting state and incremental exercise in recreational men and women. *Sensors* 22(17):6536. https://www.mdpi.com/1424-8220/22/17/6536
- Sempere-Ruiz N et al. (2024). Reliability and validity of DFA α1 HRV thresholds in untrained adults (cycling). *Front Physiol* 15:1329360. https://www.frontiersin.org/articles/10.3389/fphys.2024.1329360/full
- Tanner V, Millet GP, Bourdillon N (2024). Validity of heart rate variability-derived thresholds: a systematic review and meta-analysis. *Sports Med Open* 10. doi:10.1186/s40798-024-00768-8
- Mateo-March M et al. (2023). Validity of DFA α1 for determining VT1/VT2 in well-trained cyclists. *Eur J Appl Physiol*. **[attribution/title unverified]** https://link.springer.com/content/pdf/10.1007/s00421-022-05050-x.pdf
- Rogers B, Fleitas-Paniagua PR, Murias JM (2024). Improving the agreement between the first heart-rate-variability threshold and the gas-exchange threshold. https://elmi.hbku.edu.qa/en/publications/improving-the-agreement-between-the-first-heart-rate-variability-/
- van Rassel CR et al. (2023/2025). Correlation properties of heart rate variability to assess the first ventilatory threshold and fatigue in runners. *J Sports Sci*. https://pubmed.ncbi.nlm.nih.gov/37916488/
- Agreement between HRV-derived and lactate/ventilatory thresholds during a 4-min stepwise incremental cycling test in male adults (2026). *Physiol Rep*. https://www.ncbi.nlm.nih.gov/pmc/articles/PMC12910119/
- Lipponen JA, Tarvainen MP (2019). A robust algorithm for heart rate variability time series artefact correction using novel beat classification. *J Med Eng Technol* 43(3):173–181.
- Peake I. FatMaxxer (Apache-2.0). https://github.com/IanPeake/FatMaxxer/
- Watchletic blog: Reproducing DFA alpha 1 on Apple Watch and Wear OS. https://www.watchletic.com/blog/reproducing-dfa-alpha-1-on-apple-watch-and-wear-os
- Altini M. HRV-based aerobic threshold estimation for endurance athletes: a practical guide. https://medium.com/@altini_marco/hrv-based-aerobic-threshold-estimation-for-endurance-athletes-a-practical-guide-8c1d744beae8

Field tests / thresholds
- Bodner ME, Rhodes EC (2000). A review of the concept of the heart rate deflection point. *Sports Med* 30(1):31–46. https://pubmed.ncbi.nlm.nih.gov/10907756/
- Jones AM, Doust JH (1995). Lack of reliability in Conconi's heart rate deflection point. *Int J Sports Med* 16(8):541–544. https://www.thieme-connect.de/products/ejournals/pdf/10.1055/s-2007-973051.pdf
- Jeukendrup AE, Hesselink MK, Kuipers H, Keizer HA (1997). The Conconi test. *Int J Sports Med* 18(5):393–396.
- Jones AM, Burnley M, Black MI, Poole DC, Vanhatalo A (2019). The maximal metabolic steady state: redefining the "gold standard". *Physiol Rep* 7(10):e14098. https://pmc.ncbi.nlm.nih.gov/articles/6533178/
- Poole DC, Burnley M, Vanhatalo A, Rossiter HB, Jones AM (2016). Critical power: an important fatigue threshold in exercise physiology. *Med Sci Sports Exerc* 48(11):2320–2334.
- Muniz-Pumares D et al. (2019). Methodological approaches and related challenges associated with the determination of critical power and W′. *J Sports Sci*. https://research.stmarys.ac.uk/2721/3/Muniz-Pumares-et-al-Methodological-Approaches.pdf
- Jamnick NA, Pettitt RW, Granata C, Pyne DB, Bishop DJ (2020). An examination and critique of current methods to determine exercise intensity. *Sports Med* 50:1729–1756.
- Meyer T, Lucia A, Earnest CP, Kindermann W (2005). A conceptual framework for performance diagnosis and training prescription from submaximal gas exchange parameters. *Int J Sports Med* 26 Suppl 1:S38–48.
- Reed JL, Pipe AL (2014). The talk test: a useful tool for prescribing and monitoring exercise intensity. *Curr Opin Cardiol* 29(5):475–480. https://pubmed.ncbi.nlm.nih.gov/25536539/
- Rodríguez-Marroyo JA et al. (2013). Relationship between the talk test and ventilatory thresholds in well-trained cyclists. *J Strength Cond Res* 27(7):1942–1949. https://pubmed.ncbi.nlm.nih.gov/23007491/
- Vieira et al. (2022). Application and measurement properties of the talk test in cardiopulmonary patients: a systematic review. *Rev Cardiovasc Med*. https://www.ncbi.nlm.nih.gov/pmc/articles/PMC11266803/
- Friel J. Aerobic endurance and decoupling. TrainingPeaks. https://www.trainingpeaks.com/learn/articles/aerobic-endurance-and-decoupling/
- Friel J. The Triathlete's/Cyclist's Training Bible (LTHR 30-min test, %LTHR zones).
- Rogers B, Schaffarczyk M, Gronwald T (2022). Estimation of respiratory frequency in women and men by Kubios HRV software using the Polar H10 or Movesense Medical ECG sensor during an exercise ramp. *Sensors* 22(19):7156. https://pmc.ncbi.nlm.nih.gov/articles/PMC9573071
- Prigent G et al. (2021). Indirect estimation of breathing rate from heart rate monitoring system during running. *Sensors* 21(16):5651. https://mdpi.com/1424-8220/21/16/5651

Zones
- Seiler KS, Kjerland GØ (2006). Quantifying training intensity distribution in elite endurance athletes. *Scand J Med Sci Sports* 16(1):49–56.
- Seiler S (2010). What is best practice for training intensity and duration distribution in endurance athletes? *IJSPP* 5(3):276–291.
- Mann T, Lamberts RP, Lambert MI (2013). Methods of prescribing relative exercise intensity: physiological and practical considerations. *Sports Med* 43(7):613–625.
- Swain DP, Leutholtz BC (1997). Heart rate reserve is equivalent to %VO2 reserve, not to %VO2max. *Med Sci Sports Exerc* 29(3):410–414.

Load and fitness metrics
- Banister EW (1991). Modeling elite athletic performance. In: *Physiological Testing of Elite Athletes*. Human Kinetics.
- Morton RH, Fitz-Clarke JR, Banister EW (1990). Modeling human performance in running. *J Appl Physiol* 69(3):1171–1177.
- Edwards S (1993). *The Heart Rate Monitor Book*. Polar Electro.
- Lucia A, Hoyos J, Santalla A, Earnest C, Chicharro JL (2003). Tour de France versus Vuelta a España: which is harder? *Med Sci Sports Exerc* 35(5):872–878.
- Manzi V et al. (2009). Dose-response relationship of autonomic nervous system responses to individualized training impulse in marathon runners. *Am J Physiol Heart Circ Physiol* 296:H1733–H1740.
- Foster C (1998). Monitoring training in athletes with reference to overtraining syndrome. *Med Sci Sports Exerc* 30(7):1164–1168.
- Foster C et al. (2001). A new approach to monitoring exercise training. *J Strength Cond Res* 15(1):109–115.
- Hellard P et al. (2006). Assessing the limitations of the Banister model in monitoring training. *J Sports Sci* 24(5):509–520.
- Busso T (2003). Variable dose-response relationship between exercise training and performance. *Med Sci Sports Exerc* 35(7):1188–1195.
- Impellizzeri FM, Tenan MS, Kempton T, Novak A, Coutts AJ (2020). Acute:chronic workload ratio: conceptual issues and fundamental pitfalls. *IJSPP* 15(6):907–913. https://opus.lib.uts.edu.au/handle/10453/141898
- Impellizzeri FM, Woodcock S, Coutts AJ, et al. (2021). What role do chronic workloads play in the acute to chronic workload ratio? Time to dismiss ACWR and its underlying theory. *Sports Med* 51:581–592. https://iris.univr.it/handle/11562/1139126
- Lolli L, Batterham AM, Hawkins R, et al. (2019). Mathematical coupling causes spurious correlation within the conventional acute-to-chronic workload ratio calculations. *Br J Sports Med* 53:921–922.
- Uth N, Sørensen H, Overgaard K, Pedersen PK (2004). Estimation of VO2max from the ratio between HRmax and HRrest – the Heart Rate Ratio Method. *Eur J Appl Physiol* 91(1):111–115. doi:10.1007/s00421-003-0988-y
- Düking P et al. (2022). Validity of smartwatch-derived VO2peak in running. *Int J Sports Med* doi:10.1055/a-1686-9068. https://www.thieme-connect.com/products/ejournals/html/10.1055/a-1686-9068
- Firstbeat Technologies. Automated fitness level (VO2max) estimation with heart rate and speed data (white paper). **[vendor source, not peer reviewed]**
- Daniels J, Gilbert J (1979). *Oxygen Power: Performance Tables for Distance Runners*.
- Cooper KH (1968). A means of assessing maximal oxygen intake. *JAMA* 203(3):201–204.
- Cole CR, Blackstone EH, Pashkow FJ, Snader CE, Lauer MS (1999). Heart-rate recovery immediately after exercise as a predictor of mortality. *N Engl J Med* 341(18):1351–1357.
- Daanen HAM, Lamberts RP, Kallen VL, Jin A, Van Meeteren NLU (2012). A systematic review on heart-rate recovery to monitor changes in training status in athletes. *IJSPP* 7(3):251–260.
- Lamberts RP, Swart J, Noakes TD, Lambert MI (2011). A novel submaximal cycle test to monitor fatigue and predict cycling performance. *Br J Sports Med* 45:797–804.

Data quality
- Minetti AE, Moia C, Roi GS, Susta D, Ferretti G (2002). Energy cost of walking and running at extreme uphill and downhill slopes. *J Appl Physiol* 93(3):1039–1046.
- ACSM's Guidelines for Exercise Testing and Prescription (metabolic equations for running).

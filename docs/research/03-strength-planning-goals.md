# 03 — Strength training, planning/periodisation, goals and exercise databases

Research strand 3 of 6 for the first specification. Scope: what to log in strength training, derived metrics, progression models, concurrent training, cross-domain goal/plan system, the "learning" layer, open exercise databases, body metrics.
Out of scope (other strands): endurance thresholds, HRV/sleep, BLE, tech stack, UI.

Status date: 2026-12-08. Evidence labels used throughout:

- **[strong]**: meta-analyses or several consistent RCTs.
- **[moderate]**: single RCTs, meta-analyses with large heterogeneity, or consistent observational data.
- **[consensus]**: expert consensus or position stands without strong trial data.
- **[weak]**: coach practice or anecdote, plausible but untested. Some of what gets called "bro-science" lands here.
- **[unverified]**: a claim I could not check against a primary source during this research. Check it before relying on it.

---

## 0. Executive summary

| Topic | Recommendation | Phase |
|---|---|---|
| Set logging | Each set stores exercise, load, reps, set type and optional RIR. A typed "measurement profile" per exercise covers bodyweight, assisted, timed, distance and machine-unit exercises. | MVP |
| e1RM | Default to Epley on *effective reps* (reps + RIR). Only compute it for effective reps ≤ 10–12, and treat a 1-rep set as w itself. Brzycki, Wathan and Mayhew are selectable. | MVP |
| Volume | Count weekly hard sets per muscle as fractional sets (primary 1.0, secondary 0.5). Show volume load as a secondary number only. | MVP |
| PRs | Weight PR, rep PR at a given weight, e1RM PR, best set volume, plus time and distance PRs for those exercise types. | MVP |
| Strength standards | Omit them, or label them as rough reference only. They have weak evidence and a population bias. | Later/omit |
| HR during lifting | Record it if the H10 is connected and show the HR trace, rest-period HR and session density. Do not show a kcal number by default. | Later |
| Progression | Templates, "last time" values and a suggested next load from a small rule set: linear, double progression, %TM tables (5/3/1-style) and RPE-target. | MVP (linear, double progression, RPE). Later (%TM, waves) |
| Periodisation | Phases (blocks) of N weeks with per-week modifiers, plus deload weeks that can be scheduled or triggered. | Later |
| Concurrent training | Show rule-based scheduling hints in the planner: ≥6 h between sessions, no hard intervals or long runs the day before heavy legs, strength first when strength is the priority. | Later (MVP: static tips) |
| Goals | Three goal types: outcome, performance and process. Each is a metric with a comparator, target, window and deadline. Use rolling-window compliance ("6 of 7") instead of streaks. | MVP (process + performance). Later (outcome + linked plans) |
| Learning | Exercise instructions from wger, your own glossary and metric explainers with evidence badges, and "why" links next to each suggestion. | MVP (glossary + instructions) |
| Exercise DB | Bundle **wger** data (CC BY-SA 3.0/4.0, CC0; 982 exercises, 638 with German text, 402 images) with an attribution screen, and add your own custom exercises. **Do not bundle free-exercise-db images** because they were scraped and the copyright is unclear. **Do not use ExerciseDB**, which is proprietary and forbids storage. | MVP |
| Body metrics | Body weight with an EWMA trend (α = 0.1/day, gap-aware), waist and other circumferences, optional US Navy %BF, waist-to-height ratio. | MVP (weight + waist), Later (rest) |

---

## 1. What to record per set / exercise / session

### 1.1 Evidence on the individual fields

- **Load × reps × sets** are the core variables. Everything derived (e1RM, volume, PRs) depends on them. [strong]
- **RPE/RIR.** Zourdos et al. (2016) introduced the RIR-based RPE scale (RPE 10 = 0 RIR, RPE 9 = 1 RIR, RPE 8 = 2 RIR, and so on, with half steps). It correlated strongly with average concentric velocity, and experienced lifters were more accurate than novices. Helms et al. (2016) described how to apply it in practice. Halperin et al. (2022) pooled 12 studies (n = 414) and found that people **under-predict reps to failure by ~0.95 reps on average**, with very high heterogeneity. Predictions get more accurate closer to failure (RIR 0–3) and in sets of ≤12 reps. Practical consequences [moderate]:
  - RIR is useful for autoregulation, but readings of RIR > 4 are noise. The UI should offer RIR 0–4+ (or RPE 6–10 in 0.5 steps) and accept "not recorded".
  - Accuracy improves with practice. The app can teach calibration by occasionally prompting an AMRAP on a last set and showing predicted vs actual reps. [weak, but cheap to do]
- **Proximity to failure and hypertrophy.** Robinson et al. (2024, Sports Med; preprint SportRxiv 2023) and Refalo et al. (2023) found that hypertrophy improves as sets get closer to failure, while strength gains are largely insensitive to it within the ranges tested. This is why RIR is worth logging but not worth forcing. [moderate]
- **Rest intervals.** Longer rests (≥2 min) tend to favour hypertrophy and strength over very short rests (Schoenfeld et al. 2016; Singer et al. 2024 Bayesian meta-analysis, weak preference for >60 s [unverified detail]). Log rest **automatically** from the timestamps between set completions, not manually. [moderate]
- **Tempo.** Hypertrophy is similar across repetition durations of 0.5–8 s (Schoenfeld, Ogborn & Krieger 2015). Tempo is therefore an optional exercise-level note, not a per-set field. [moderate]
- **Range of motion.** Full or lengthened-position ROM is generally equal or better for hypertrophy (Pallarés 2021; Wolf et al. 2023 lengthened partials [unverified exact citations]). Provide a free-text "ROM/setup note" per exercise, such as seat height or pin position, plus an optional per-set `partial` flag. [moderate]
- **Unilateral exercises.** Log per side only when sides differ. Default to "same for both sides". [practice]
- **Machines with arbitrary units.** Store the number as entered, with `unit = "machine_steps"` and the machine/gym id. Never convert it to kg, and keep it out of cross-exercise comparisons. [practice]

### 1.2 Set types

| Set type | Counts as hard set? | Notes |
|---|---|---|
| `warmup` | no | Excluded from volume, PR and e1RM by default |
| `working` (normal) | yes | |
| `top` / `backoff` | yes | Backoff loads are often defined as a % of the top set |
| `drop` | yes; each drop counts as ≈1 set (convention) | Group with the parent via `cluster_id` |
| `amrap` | yes | Also a good e1RM / calibration source |
| `failure` | yes | Equivalent to RIR = 0. Keep it as a flag, not a type, so it combines with AMRAP and drop sets |
| `myo_rep` / `rest_pause` / `cluster` | yes (activation set = 1; mini-sets count fractionally by convention, e.g. ~0.3 each [weak]) | Later |
| superset / giant set / circuit | N/A | This is a **grouping**, not a set type: `superset_group` on the exercise entries in a session |

### 1.3 Exercise measurement profiles

Rather than nullable everything, give each exercise **one measurement profile**. It drives the input UI and the metrics:

| Profile | Inputs per set | Effective load for metrics |
|---|---|---|
| `weight_reps` | load, reps | load |
| `bodyweight_reps` | reps (+ optional added load) | `bw_factor × bodyweight + added` |
| `assisted_bodyweight` | assistance load, reps | `bw_factor × bodyweight − assistance` |
| `weighted_bodyweight` | same as `bodyweight_reps` with an added-load field shown | |
| `reps_only` | reps | none (rep PRs only) |
| `time` (holds, planks) | duration | none (time PRs) |
| `weight_time` (loaded holds) | load, duration | |
| `distance_weight` (carries, sled) | load, distance (+ time) | load × distance |
| `distance_time` (rower, ski erg inside a strength session) | distance, time | pace |
| `machine_units` | arbitrary units, reps | own scale; no cross-exercise comparison |

`bw_factor` is a per-exercise constant. It is roughly 1.0 for pull-ups and dips and about 0.64–0.70 for push-ups. Push-up figures come from Suprak et al. 2011 / Ebben et al. 2011 (~64–69% BW depending on hand position) [moderate; verify the exact values]. For assisted machines the `bw_factor` is approximate, so treat e1RM for them as low confidence.

### 1.4 Proposed data model (strength part)

```text
Exercise(id, source[wger|custom], source_ref, name_i18n{}, profile, equipment,
         primary_muscles[], secondary_muscles[], is_unilateral, bw_factor?,
         default_increment_kg, default_rep_range?, instructions_i18n{}, media[],
         licence, licence_author, archived)
MuscleGroup(id, name_i18n, region)            -- ~16 groups, mappable from wger/FEDB
Session(id, start, end, type[strength|endurance|mobility|other], plan_item_id?,
        template_id?, bodyweight_kg?, notes, session_rpe?, hr_recording_id?)
SessionExercise(id, session_id, exercise_id, order, superset_group?, notes,
                progression_rule_snapshot?)
Set(id, session_exercise_id, order, set_type, side[both|left|right],
    load_kg?, added_kg?, assist_kg?, reps?, duration_s?, distance_m?, machine_units?,
    rir?, rpe? (store one, derive the other), to_failure:bool, partial:bool,
    cluster_id?, completed_at, rest_before_s (derived), planned_set_id?)
```

Design rules:
- Store **SI units** (kg, m, s) and convert only when displaying. Keep the user's plate increments per exercise.
- Store the RPE↔RIR value once as `rir`, a decimal so 0.5 steps are possible. Display RPE as `10 − rir`.
- Rest time is **derived** from `completed_at` timestamps and never typed.
- `planned_set_id` links actual to planned values, which makes plan-vs-actual compliance possible (§5).
- Session-RPE (Foster et al. 2001: CR-10 × duration in minutes = training load in AU) is the **one** load metric that is comparable across strength and endurance. Ask for it after every session (MVP) [strong for sRPE validity in endurance and team sports, moderate for RT].

Usability guardrail: the default logging row is **load · reps · ✓**. RIR, set type, side and notes are one tap deeper. Pre-fill the row from the plan or from last time.

---

## 2. Derived metrics

### 2.1 Estimated 1RM

Let `w` = load, `r` = reps performed, `RIR` = reps in reserve (0 if not recorded or failure), and **`r_eff = r + RIR`**.

| Name | Formula | Notes |
|---|---|---|
| Epley (1985) | `1RM = w · (1 + r/30)` | Same as Brzycki at r = 10. Slightly higher below 10 reps. At r = 1 it gives 1.033·w, so special-case r = 1 → w |
| Brzycki (1993) | `1RM = w · 36 / (37 − r)` | Breaks down as r → 37. Lower than Epley at low reps |
| Lombardi (1989) | `1RM = w · r^0.10` | |
| O'Conner (1989) | `1RM = w · (1 + 0.025·r)` | |
| Mayhew et al. (1992) | `1RM = 100·w / (52.2 + 41.9·e^(−0.055·r))` | Developed on bench press |
| Wathan (1994) | `1RM = 100·w / (48.8 + 53.8·e^(−0.075·r))` | |

Accuracy:
- LeSuer et al. (1997) tested 7 equations in 67 untrained students. All correlated at r > 0.95 with measured 1RM. Mayhew and Wathan predicted bench press best, and only Wathan predicted squat well. **All underestimated deadlift 1RM by ~9–14%.** Equations are exercise-specific. [moderate]
- Reynolds, Gordon & Robergs (2006) found prediction is reasonable from low-rep sets (≤10) and degrades at higher reps. They recommended 5RM-based prediction. [moderate]
- A 2026 arXiv preprint (Marzagão, not peer-reviewed) fitted a load-dependent equation to 303,494 near-failure sets from a consumer app: `1RM = w·(1 + (r−1)^0.85 / (−2.55 + 4.58·ln w))`. It claims 17–22% lower within-person inconsistency than classical formulas. Interesting for later, but not validated against measured 1RM. [weak/unverified]

**Recommendation (MVP):**
1. Default formula: **Epley on `r_eff`**, with `r_eff = 1 → w`. It is simple, widely used and agrees with the RTS/Tuchscherer-style RPE charts most lifters know. Offer Brzycki, Wathan and Mayhew in settings.
2. Compute e1RM only for sets with `r_eff ≤ 12`. Mark `r_eff` 11–12 as low confidence and ignore higher values for e1RM, though they still count for rep PRs. Exclude warm-ups. Exclude `machine_units`, and mark `assisted_bodyweight` as low confidence.
3. **Exercise e1RM for a session** = max over that session's eligible sets. **Current e1RM** = best session e1RM in the last N = 6 weeks, or an EWMA of session e1RMs. Show the trend, not single values.
4. Show e1RM with a ±5–10% band and the caption "estimate; exercise-specific error". Single-number e1RM displays invite over-interpretation.

RIR-adjusted e1RM: using `r_eff = r + RIR` is the standard RPE-chart logic (Helms et al. 2016; Tuchscherer's RTS chart). Halperin's systematic RIR under-prediction of ~1 rep suggests the app could add a calibration offset learned from AMRAP sets. That would be a later feature. [moderate logic, weak calibration]

Inverse (used to suggest loads): `%1RM(r_eff) = 1 / (1 + r_eff/30)` under Epley, so `load = e1RM · %1RM(reps + targetRIR)`. Round to the exercise's plate increment.

### 2.2 Volume metrics

- **Hard sets per muscle per week** (primary volume metric). A hard set is a non-warm-up set with RIR ≤ 4, or with RIR not recorded (assume it counts). Attribute sets with the **fractional method**: primary muscle = 1.0, each secondary muscle = 0.5.
  - Evidence: Schoenfeld, Ogborn & Krieger (2017) found a graded dose-response for hypertrophy (<5, 5–9, ≥10 sets/week; ≥10 best). Baz-Valle et al. (2022) proposed 12–20 sets/week per muscle as a pragmatic range for trained young men, with no difference between moderate and high volume for quads and biceps. Ralston et al. (2017) found a small strength benefit from more weekly sets. Pelland, Remmert, Robinson, Hinson & Zourdos (2026, *Sports Med* 56:481–505; DOI 10.1007/s40279-025-02344-w) ran Bayesian meta-regressions. Hypertrophy rose with weekly volume with diminishing returns. Strength showed **more strongly diminishing returns** with volume, and frequency had identifiable effects mainly on strength. The fractional method fit hypertrophy best. Preprint figures: per-session hypertrophy benefit plateaus around **~11 fractional sets**, strength around **~2 direct sets** per session, and no detectable superiority beyond **~31 fractional sets/week**. These numbers come from the preprint and press coverage. [strong for "more volume → more growth, diminishing"; **unverified** for the exact thresholds in the published version]
  - **App guidance:** show weekly fractional sets per muscle against a neutral band. Suggested defaults: 0–4 "maintenance/minimal", 5–9 "low", 10–20 "typical productive range", >20 "high: check recovery". Avoid red/green judgement. These are population averages, and individual response varies widely.
- **Volume load** = Σ (effective load × reps) over hard sets, per exercise or session. It is easy to compute but mixes exercises badly. Show it per exercise as a trend only. [weak as a hypertrophy proxy; fine as a within-exercise workload proxy]
- **Relative intensity** = `effective load / current e1RM`, shown per set and per exercise. Use **average relative intensity** and **NL ≥ 70% 1RM** (reps above 70%, Prilepin-style accounting) in powerlifting-style views [weak; later].
- **Frequency per muscle** = number of sessions per week with ≥1 hard set for that muscle. Hypertrophy seems frequency-independent once volume is equated (Schoenfeld et al. 2019 meta-analysis). Strength benefits somewhat from frequency (Pelland 2026). [moderate]
- **Session density** = work time / total session time, or hard sets per hour. Later.

### 2.3 PR types (MVP)

Per exercise:
- Heaviest load (any reps)
- **Rep PR at load**: most reps at ≥ a given load, displayed as an "RM table" (1RM…12RM achieved)
- Best e1RM (eligible sets only)
- Best single-set volume (load × reps)
- Best session volume for the exercise
- For time profiles: longest duration (or at a load). For distance profiles: longest distance at a load and fastest pace.

PR detection runs on set save. Store PR events in a table `PersonalRecord(exercise_id, type, value, set_id, date)` so history survives edits, and recompute when sets are edited. Note that e1RM PRs inflate when a formula's high-rep bias meets high-rep sets. That is another reason for the `r_eff ≤ 12` cut-off.

### 2.4 Strength standards and ratios

Commercial tables (ExRx, StrengthLevel, Symmetric Strength) are built from self-reported or competition data with heavy selection bias. Bodyweight-scaled ratios, e.g. "squat 1.5×BW = intermediate", have **no validated relation to health or performance outcomes** for a recreational lifter. Allometric scaling (load / BW^0.67) or the IPF GL formula is more defensible for comparisons across body masses. [weak]
**Recommendation:** omit tiered labels such as "novice" or "elite". Allow user-defined goals like "squat ≥ 1.5 × bodyweight" (§5), computed as `current e1RM / trend bodyweight`.

### 2.5 Heart rate in strength training (critical view)

What an H10 measures well: beat-to-beat RR intervals and HR during lifting. A chest strap is the reference-grade wearable here.
What HR can and cannot tell you in resistance training:

| Use | Verdict |
|---|---|
| **Energy expenditure (kcal)** from HR | **Not valid.** HR-based EE models are calibrated on steady-state aerobic exercise. In resistance training HR rises from pressor and Valsalva responses, not just from oxygen demand. Multi-device studies find HR acceptable but **EE poor** for resistance exercise (e.g. Apple Watch/Polar/Fitbit validation 2022, PubMed 34957939). Reis et al. 2019 achieved <10% error only with a study-specific regression in trained men doing low-intensity exercise. → Do not show kcal, or show it only as an explicitly rough figure. |
| **Intensity / effort of a set** | Poor. HR lags behind the set and depends on muscle mass, rest and rep duration. RIR and velocity are better. |
| **Rest-period recovery** ("start the next set when HR < X") | Popular but **unvalidated** for performance. Phosphocreatine resynthesis and local fatigue do not track HR. Possibly useful as a *descriptive* metric (HR drop during the first 60 s of rest) for conditioning or circuit sessions. [weak] |
| **Session HR trace / time in zones** | Useful for circuits, conditioning finishers and CrossFit-style sessions, which behave more like intervals. [moderate] |
| **HRV during lifting** | Not meaningful (non-stationary, Valsalva artefacts). Recovery HRV belongs to the HRV strand. |
| **Session load** | Use session-RPE (Foster) instead. HR-based TRIMP underestimates resistance training load. [moderate] |

**Recommendation:** "Later" phase. If the H10 is connected during a strength session, record the RR/HR stream and show the trace with set markers, plus average and max HR per session. Show the HR drop at 60 s per rest period as an experimental metric. Hide kcal for strength sessions.

---

## 3. Progression and programming models

### 3.1 Evidence base

- **Periodised vs non-periodised** (volume-equated): Moesgaard et al. (2022, *Sports Med* 52:1647–1666, 35 studies) found a small advantage of periodisation for 1RM (ES ≈ 0.31) and **no difference for hypertrophy**. Undulating beat linear for 1RM only in trained lifters. Williams et al. (2017) reached a similar conclusion. → Periodisation matters a bit for maximal strength. For hypertrophy, volume and effort matter far more than the pattern. [strong-moderate]
- **RPE-based (autoregulated) vs %1RM**: Helms et al. (2018, *Front Physiol*) reported similar or slightly better strength with RPE-based loading. A 2021 meta-analysis of autoregulation (Zhang et al. 2021 [unverified details]) found small advantages for autoregulated loading on 1RM. [moderate]
- **Deloads**: Bell et al. (2023, Delphi with 21–34 coaches) gave a consensus definition (a period of reduced training stress to mitigate fatigue and enhance preparedness) and typical practice of every 4–8 weeks, about 1 week, with **volume reduced** and intensity roughly maintained. Bell et al. (2024, *Sports Med Open* "A practical approach to deloading") turned this into recommendations. Coleman et al. (2024, *PeerJ* 12:e16777) found that a **full week off** at mid-programme slightly *impaired* lower-body strength and did not affect hypertrophy. → Deloads are a reasonable practice but evidence-poor. Prefer volume reduction over complete cessation. Offer them as optional, either scheduled or triggered by stagnation. [consensus/weak]
- **Minimum effective dose**: Androulakis-Korakakis et al. (2021, *Front Sports Act Living*): powerlifters gained 1RM strength on ~3–6 sets/week of 1–5 reps at >80% 1RM and RPE 7.5–9.5. Spiering et al. (2021, *JSCR* 35:1449–1458): strength and hypertrophy are maintained with ~1 session/week (≥1 set per exercise, high effort) **if intensity is maintained**, and endurance is maintained with ~2 sessions/week with volume cut by 33–66%, again if intensity is maintained. → This supports a **"minimum week" template** for busy or ill periods. [moderate]

### 3.2 Model catalogue the planner should support

All models share one structure: a **prescription** (what to do today) plus a **progression rule** (how the next prescription changes given today's outcome).

| Model | Prescription | Rule | Parameters |
|---|---|---|---|
| **Linear (LP)** | fixed sets × reps @ load | all sets completed → `load += inc`. Fail → repeat. `n_fail` consecutive failures → `load ×= (1 − deload_pct)` | inc (2.5 kg upper / 5 kg lower; 1–1.25 kg for isolation), n_fail = 2–3, deload_pct = 10% |
| **Double progression** | sets × [lo–hi] reps @ load (± target RIR) | all sets reach `hi` (at RIR ≥ target) → `load += inc`, reps reset to `lo`. Otherwise add reps | lo/hi (e.g. 8–12), inc |
| **RPE-target / autoregulated** | sets × reps @ RPE x | `load_next = e1RM_recent · %1RM(reps + RIR_target)`, using Epley inverse and rounding. Optional: back-off sets at −x% or until RPE y | reps, target RIR, back-off % |
| **%TM waves (5/3/1-style)** | per-week % of training max | TM = 0.9 × e1RM. Weeks: 65/75/85% ×5/5/5+, 70/80/90% ×3/3/3+, 75/85/95% ×5/3/1+, deload 40/50/60% ×5. After the cycle `TM += 2.5 kg` (upper) / `5 kg` (lower). Reset TM to 90% if the AMRAP is below the target | week table, TM factor, increments |
| **Undulating (DUP)** | per-day rep/intensity targets (e.g. heavy 4–6 / medium 8–10 / light 12–15) | each day progresses by its own LP or double-progression rule | per-day prescriptions |
| **Block** | phases (accumulation → intensification → realisation) of 3–6 weeks with different rep ranges and volume | phase transition by calendar | phase list |
| **Deload** | `volume ×= 0.5–0.6` (fewer sets), load ≈ 90% or unchanged, RIR ≥ 3 | scheduled every N weeks, or suggested after stagnation (no e1RM gain in 3 sessions and RPE drift up) | N (4–8), volume factor |

The 5/3/1 parameters are from Wendler's *5/3/1* (2009/2011 2nd ed.). It is a book, so this is [practice], not science. Do not ship the brand name or the copyrighted program text. A generic "%TM wave" template with user-editable tables avoids copyright and trademark issues [legal note, not legal advice].

### 3.3 How existing apps encode templates (design reference)

- **Strong / Hevy / FitNotes** (closed source): routine = ordered list of exercises with planned sets. "Previous" values are shown inline. No real progression engine. Users like it because it is simple.
- **Liftosaur** (open source): programs are written in a text DSL ("Liftoscript") with per-exercise progression scripts (`progress: lp(5lb)`, `dp(...)`, custom state variables). It is very flexible but has a learning curve. [repo licence not verified]
- **Boostcamp, JuggernautAI, RP Hypertrophy** (closed): program = weeks × days × exercises with per-week %/RPE tables. RP adjusts weekly sets from post-session feedback on soreness and pump (proprietary heuristics, [weak]).
- **wger**: routines with days, slots and per-set config. Newer versions (2.3+) support progression rules per slot (e.g. "+2.5 kg every week") [unverified detail].

**Proposed encoding (declarative, no DSL for MVP):**

```text
Program(id, name, goal_ids[], weeks?, repeat:bool, phases[])
Phase(id, name, weeks, week_modifiers[] e.g. {week:4, volume:0.5, intensity:0.9, label:"deload"})
Template(id, name, day_label, items[])                       -- a "routine"/workout
TemplateItem(id, exercise_id | exercise_slot{muscle, equipment}, order, superset_group?,
             sets[] of PlannedSetSpec{type, reps|rep_range|duration, load_spec, target_rir?},
             progression_rule_id?)
load_spec = fixed_kg | pct_of_tm(p) | rpe_target(rir) | last_time | bodyweight
ProgressionRule(id, kind[linear|double|rpe|pct_wave|none], params JSON, state JSON)
   -- state holds current load, TM, failure counter; it is updated after each session
ScheduledWorkout(date, template_id | endurance_session_spec, plan_id, status)
```

Store a `rule_snapshot` on each `SessionExercise` so history stays interpretable when rules change.

### 3.4 Sane MVP

1. **Templates** (routines) with planned sets.
2. **"Last time"**: show the previous session's sets for each exercise inline, which is the most-used feature in every logger.
3. **Suggested next load** from three rules: linear, double progression and RPE-target. Show the reason ("All sets hit 12 reps at RIR ≥ 1 → +2.5 kg").
4. Manual override always wins. Log whether the suggestion was accepted (useful for learning and tuning).
5. Later: phases, deload weeks, %TM waves, a stagnation detector, exercise substitution slots.

---

## 4. Concurrent training (strength + endurance)

Evidence:
- **Hickson (1980)**: in a 10-week combined programme, strength gains plateaued and then dropped in weeks 7–10 compared with strength-only training. This is the classic "interference effect". The protocol was extreme (6 strength days plus 6 endurance days per week). [historic]
- **Wilson et al. (2012, *JSCR* 26:2293–2307)**: 21 studies, 422 ES. Concurrent training reduced hypertrophy, strength and especially **power**. **Running, but not cycling**, caused significant decrements. Interference grew with endurance **frequency and duration**. [moderate]
- **Schumann et al. (2022, *Sports Med* 52:601–612; online 2021)**: updated meta-analysis. Concurrent training **did not blunt maximal strength or whole-muscle hypertrophy**. **Explosive strength was reduced**, especially when both were done in the **same session**. The finding held regardless of modality, frequency, training status and age. [strong]
- **Lundberg, Feuerbacher, Sünkeler & Schumann (2022, *Sports Med* 52:2391–2403)**: a small negative effect on **type I fibre** hypertrophy when the aerobic mode was running. [moderate]
- **Murlasits et al. (2018, *J Sports Sci*)**: within one session, doing resistance training **first** gave better lower-body dynamic strength. [moderate]
- Spacing: commonly recommended gap is ≥6 h, ideally 24 h, between hard endurance work and important strength work (Robineau et al. 2016 0 h vs 6 h vs 24 h [unverified detail]; consensus in reviews). [moderate/consensus]

**Planner rules to surface as hints, not hard blocks:**
1. If strength (especially power or lower-body max strength) is the priority, schedule **lower-body strength ≥6 h (ideally ≥24 h) away from hard or long runs**. Cycling interferes less than running.
2. Same-session combinations: **strength before endurance** when strength is the priority, and the reverse when endurance is.
3. Avoid **HIIT or long runs the day before heavy lower-body sessions**, and avoid heavy legs the day before key endurance sessions.
4. Easy Zone 1–2 aerobic work interferes little and can go almost anywhere.
5. For a recreational lifter, concurrent training does not cost maximal strength or hypertrophy overall (Schumann 2022). **The UI should not frighten the user** about combining modalities.
6. Count total weekly load in a common currency (session-RPE AU) and warn on spikes. Load-spike thresholds such as ACWR >1.5 are **controversial** (Impellizzeri et al. 2020 critique) [weak]. Show trends, not "injury risk" predictions.

---

## 5. Planning and goal system across domains

### 5.1 Goal taxonomy

| Type | Example | Measurable form |
|---|---|---|
| **Outcome** (result, partly outside your control) | Body weight 78 kg by June. Finish a 10 km race in < 50:00 | metric + comparator + target + deadline |
| **Performance** (own performance standard) | Squat e1RM ≥ 1.5 × BW. 10 km time trial < 50:00 | derived metric (e1RM/BW, best 10 km effort) + target |
| **Process** (behaviours under your control) | 3 strength sessions/week. Sleep ≥ 7.5 h on 6/7 nights. 80% of running time in Z1–2 | count/ratio over a rolling window + threshold |

Evidence: Locke & Latham (2002): specific, difficult goals beat "do your best" given commitment and feedback. In exercise settings, process goals combined with outcome goals and self-monitoring perform better than outcome goals alone (Kingston & Hardy 1997; Williamson et al. 2022 meta-analysis on goal types in sport [unverified]). For novices or low-fitness people, **open goals** ("see how far you can walk") sometimes match or beat specific goals on enjoyment and performance (Swann et al. 2020–2021 [unverified exact refs]). → Default to process goals. Make outcome goals optional and always attach a process goal to them. [moderate]

**Goal data model**

```text
Goal(id, title, domain[strength|endurance|recovery|body|general], kind[outcome|performance|process],
     metric_ref (e.g. "e1rm:exercise=squat/bodyweight", "sessions:type=strength",
                 "sleep_duration", "run_best_effort:10000m", "bodyweight_trend"),
     aggregation[latest|max|min|count|sum|mean|share], comparator[>=,<=,=],
     target_value, unit, window{rolling_days|calendar_week|n_of_m{n,m}},
     start_date, deadline?, recurrence?, parent_goal_id?, linked_program_id?,
     status[active|achieved|paused|abandoned], why_note)
GoalEvaluation(goal_id, date, value, met:bool)   -- materialised daily
```

Examples encoded:
- Sleep ≥7.5 h on 6/7 nights → metric `sleep_duration`, comparator `>=`, target 7.5 h, window `n_of_m{6,7}` evaluated on a rolling basis.
- Run 10 km < 50 min → `run_best_effort:10000m`, aggregation `min`, comparator `<=`, target 3000 s, deadline.
- Squat 1.5×BW → `e1rm(squat)/trend_bodyweight`, `>=`, 1.5. Show the current value and a projection from the last 8–12 weeks' slope, labelled clearly as an extrapolation.
- 3 sessions/week → `count(sessions where type=strength)`, calendar week, `>= 3`.

### 5.2 Macro / meso / micro planning

- **Macrocycle** = season or goal horizon (e.g. 16 weeks to a 10 km race). It maps to `Plan(goal_ids, start, end)`.
- **Mesocycle** = 3–6-week block with a theme. It maps to a `Phase` (shared by strength programs and endurance blocks).
- **Microcycle** = week. It maps to the weekly calendar of `ScheduledWorkout`s.

Make the **week view the primary planning surface**: drag templates or endurance sessions onto days, and show concurrent-training hints (§4) and the weekly per-muscle and zone summaries.

**Plan-vs-actual compliance metrics:**
- Session compliance = completed scheduled sessions / scheduled sessions (week, phase).
- Prescription compliance per session: sets done / planned, load within ±5% of planned, rep and RIR deviations; for endurance, duration and time-in-zone vs planned (computed by the endurance strand).
- Unplanned sessions are counted separately (not "non-compliance").
- Show compliance as a neutral fact ("4 of 5 planned sessions"), never as a grade.

### 5.3 Endurance plan structures (only what the planner must represent)

- **Training intensity distribution (TID)** in a 3-zone model (Z1 below LT1/VT1, Z2 between thresholds, Z3 above LT2/VT2): **polarised** (~75–80% Z1, little Z2, 15–20% Z3), **pyramidal** (Z1 > Z2 > Z3), **threshold** (much Z2). Seiler (2010) describes elite practice.
- Evidence: Stöggl & Sperlich (2014) found polarised superior over 9 weeks in well-trained athletes. Rosenblat et al. (2025, *Sports Med* 55:655–673, individual participant data network meta-analysis) found **no overall difference** between polarised and pyramidal for VO2max or time-trial performance. Polarised may suit competitive athletes and pyramidal recreational athletes. → The planner should support **a target TID per phase** (by time-in-zone *or* Seiler's session-goal method) without prescribing one model as superior. [moderate]
- Zone definitions, thresholds and load metrics come from strand 1 (endurance).

### 5.4 Behaviour-change techniques (BCTs)

Framework: **BCT Taxonomy v1** (Michie et al. 2013, 93 techniques in 16 clusters). Evidence on physical activity and healthy eating interventions (Michie et al. 2009 meta-regression, 122 studies): interventions combining **self-monitoring** with at least one other control-theory technique (goal setting, feedback, review of goals) were significantly more effective. [strong for self-monitoring and goal-setting as a package; effect sizes modest]

BCTs to implement (taxonomy codes):
- 1.1 Goal setting (behaviour), 1.3 Goal setting (outcome), 1.4 Action planning (the weekly plan), 1.5 Review behaviour goals (weekly review screen), 1.2 Problem solving ("what got in the way?" on missed sessions, optional).
- 2.2 Feedback on behaviour, 2.3 Self-monitoring of behaviour (the log), 2.4 Self-monitoring of outcomes (e1RM, weight trend), 2.7 Feedback on outcomes.
- 8.7 Graded tasks (progressions), 5.1 Information about health consequences (learning layer, sparingly).
- 10.x Rewards: use with caution, see below.

**Counterproductive or risky:**
- **Streaks.** Broken long streaks are demotivating in lab studies (Silverman & Barasch 2023 [unverified citation details]). Run-streak research (PLOS ONE, Stirling group) reports that people strongly attached to their streak continued despite injury or illness. Streaks also conflict with rest days, deloads and illness, which are themselves good training practice. → Use **rolling windows** ("6 of last 7 nights", "3 sessions/week, 10 of last 12 weeks") and "weeks with goal met" counts that survive a miss.
- **Points, badges, leaderboards.** Competition-based gamification increased stress in a preregistered fitness-app experiment (Lancaster eprint 236648 [preprint]). Leaderboards don't apply to a single-user app anyway. Extrinsic rewards may undermine intrinsic motivation for already-motivated users (self-determination theory; Deci, Koestner & Ryan 1999 meta-analysis on tangible rewards). [moderate]
- **Daily nagging notifications** without opt-in. Make them weekly-review-only by default.
- **Weight-loss or body-composition framing by default.** Body metrics should be opt-in (eating-disorder risk considerations).
- **Over-precision** such as "readiness 73/100" from noisy data. Show uncertainty.

Positive design pattern: a **weekly review** (BCT 1.5 + 2.2 + 1.4). Show last week's plan vs actual, goal status and one evidence-based insight, then plan next week.

---

## 6. "Learning" layer

Purpose: help the user understand *why* the plan does what it does, and interpret metrics correctly.

Content types:
1. **Exercise instructions** (setup, execution, common faults) plus images. Source: wger (CC BY-SA), optionally improved and contributed back upstream.
2. **Metric explainers**, contextual "ⓘ" on every derived number: what it is, formula, typical error, evidence level, and what not to conclude (e.g. "e1RM ±5–10%; deadlift tends to be underestimated").
3. **Glossary**: RIR/RPE, hard set, volume load, e1RM, TM, deload, mesocycle, double progression, TID, sRPE, interference effect, AMRAP, etc. (~60–100 entries).
4. **"Why this suggestion?"** next to every progression suggestion and planner hint, linking to the glossary and a source.
5. **Evidence badges** on explainers: *Strong / Moderate / Consensus / Weak* (the same scheme as this report), with 1–3 citations each (DOI links work offline as text).
6. Later: short "principles" articles (progressive overload, specificity, fatigue management, concurrent training), each ≤ 400 words with sources.

Sourcing and licences:
- **Self-written content**: license it **CC BY-SA 4.0** (or CC BY 4.0) in a `content/` directory with translations (EN + DE). This is the most reliable route, since quality and licence are both controlled.
- **Wikipedia/Wikimedia Commons**: text is CC BY-SA 4.0 and compatible with a CC BY-SA content folder. Commons images have per-file licences (CC BY, CC BY-SA, PD), so record per-file author and licence.
- **wger**: exercise descriptions are CC BY-SA 3.0/4.0/CC0 per entry, with author attribution in `license_author`.
- **Do not copy** ExRx, bodybuilding.com, Stronger by Science, RP, T-Nation or textbook text. They are copyrighted. Paraphrase findings and cite primary papers (facts and formulas are not copyrightable).
- **Abstracts**: link with DOI. Do not reproduce journal abstracts in full; many publishers do not allow it, except for open-access CC BY papers.

---

## 7. Open exercise databases

### 7.1 Comparison (verified on 2026-12-08)

| | **wger** | **free-exercise-db** (yuhonas) | **ExerciseDB** (AscendAPI / RapidAPI) |
|---|---|---|---|
| Code licence | AGPL-3.0-or-later | Unlicense | proprietary API |
| **Data licence** | **Per entry**: 824 × CC BY-SA 4.0, 132 × CC BY-SA 3.0, 26 × CC0 (live API count of 982 exercises). `license_author` field per entry. Docs: initial data "additionally CC-BY-SA 3.0" | Unlicense (public domain dedication) claimed for JSON. **Provenance problem**: data is a restructure of `wrkout/exercises.json`, whose CONTRIBUTING file states the images were *"scraped off the internet… I do not own the copyright"*. Reverse image search points to bodybuilding.com. The maintainer says he has "no idea where the images are from… usage at your own risk". Instruction texts look like bodybuilding.com's too [my assessment] | Terms: content is "exclusive property of AscendAPI", subscriber licence is revocable and time-limited, and there is a storage prohibition |
| # exercises | 982 (API `exerciseinfo` count) | 880 (`dist/exercises.json`) | ~1,300–11,000 depending on tier |
| Images | 402 images on 290 exercises; per-image licence (308 × BY-SA 4.0, 88 × BY-SA 3.0, 6 × CC0) and an `is_ai_generated` flag; also muscle SVGs | 1,746 JPGs (2 per exercise), **copyright unclear** | GIF animations, proprietary |
| Muscle mapping | 822/982 have primary/secondary muscles (16 anatomical muscles with front/back SVG highlight images) | primary/secondary for all, 17 muscle groups; also force, level, mechanic, equipment, category | yes |
| Languages | community translations via Weblate. **German: 638 exercises**, English 982, plus others | English only (issue #9 asks for translations) | EN (some ML translation tiers) |
| Quality | Mixed: crowd-sourced, some duplicates and thin descriptions, actively curated; some entries lack muscles or images | Consistent schema and decent instructions; little cardio | Good media, unusable legally |
| Bundling in GPL/Apache app | **Yes**, with attribution and share-alike for the *data* | JSON: legally *probably* fine but provenance-tainted. **Images: no** | **No** (offline storage forbidden) |

### 7.2 Licence compatibility notes (not legal advice)
- **CC BY-SA 4.0 → GPLv3** is one-way compatible (Creative Commons declared this in 2015). A GPLv3 app can bundle BY-SA 4.0 data. CC BY-SA 3.0 material: BY-SA 3.0 allows adaptations to be licensed under later versions, so a modified dataset can be released as BY-SA 4.0. Unmodified 3.0 items keep 3.0 terms.
- **Apache-2.0 app**: bundling a CC BY-SA database as a **separate, clearly-licensed data asset** (e.g. `assets/exercises/` + `LICENSE-DATA` + attribution screen) is generally considered aggregation. Share-alike applies to the data and its adaptations, not to the app code. Any **modifications to the dataset** must be released under CC BY-SA.
- Attribution must include the per-entry `license_author` (or "wger contributors" plus a link where empty) and the licence link. Generate an in-app "Exercise data credits" screen from the stored fields.
- Do **not** bundle AGPL wger *code* or static assets of unclear licence. The muscle SVGs live in the AGPL repo; their licence is not separately stated [unverified]. Draw your own muscle map SVG or check its licence first.

### 7.3 Recommendation
1. **Bundle a wger snapshot** (exercises, translations EN/DE, muscles, equipment, CC-licensed images, licence fields), pruned to entries with at least a name and category. Include a one-off import script in the repo that calls `https://wger.de/api/v2/exerciseinfo/` and `/exerciseimage/` at **build time**, not at runtime (local-only app). Store `source = wger`, `source_ref = uuid`, `licence`, `licence_author`.
2. **Curate** a "core 150" list (the main barbell, dumbbell, machine, bodyweight and kettlebell movements) with verified muscle mapping, German names and `bw_factor`/increment defaults. Contribute fixes upstream to wger.
3. **Custom exercises** are first-class: same schema, `source = custom`, user-chosen profile, muscles (primary/secondary picker), equipment, notes, optional photo taken locally. Support **variants** (`parent_exercise_id`, e.g. "Squat – high bar, belt") so history can be filtered by variant or merged.
4. Optionally use free-exercise-db only as a **reference for metadata** (force/mechanic/level). Do not bundle its images, and don't copy its texts verbatim given the provenance doubts.
5. Other sources: **Everkinetic** (open exercise illustrations, reportedly CC BY-SA; licence and size **unverified**). **Wikimedia Commons** exercise illustrations, licensed per file.

---

## 8. Body metrics

| Metric | Value | Recommendation |
|---|---|---|
| **Body weight** | Needed for bodyweight-exercise load, relative strength goals and energy-balance context | MVP: manual entry, optionally import via Health Connect (other strand). Show the trend, not the raw value |
| **Waist circumference** | Strong predictor of cardiometabolic risk. Waist-to-height ratio < 0.5 is a simple boundary (Ashwell, Gunn & Gibson 2012 meta-analysis) | MVP. Protocol text: measure at the midpoint between lowest rib and iliac crest (WHO) or at the navel. Same site, morning, after exhale |
| Other circumferences (neck, hip, chest, upper arm, thigh, calf) | Useful for hypertrophy tracking (arm and thigh) and the Navy formula | Later; user-selectable list |
| **Body fat %**: US Navy (Hodgdon & Beckett 1984) | SEE ≈ 3–4 %BF. Reasonable for trends, not for absolute values | Later. Men: `%BF = 86.010·log10(waist − neck) − 70.041·log10(height) + 36.76`. Women: `%BF = 163.205·log10(waist + hip − neck) − 97.684·log10(height) − 78.387` (inches) |
| BIA scale %BF | Large individual error and hydration-dependent | Allow manual entry labelled "device estimate"; trend only |
| Skinfolds (Jackson-Pollock) | Needs calipers and skill | Omit / later |
| Progress photos | Useful, but privacy-sensitive | Later; local-only, excluded from backups unless the user opts in |
| Resting HR / HRV | Recovery strand | Not here |

### 8.1 Trend smoothing

**Hacker's Diet (Walker)** exponential moving average:

```text
trend_0 = first weight
trend_t = trend_{t-1} + α · (w_t − trend_{t-1}),   α = 0.1 per daily reading
```

Gap-aware version for irregular weigh-ins (Δd = days since last reading):
`α_eff = 1 − (1 − α)^Δd` (equivalent to a time constant of ~9.5 days for α = 0.1).
Optionally add a ~10-day half-life alternative: `α = 1 − 0.5^(Δd/10)`.

- **Rate of change**: least-squares slope of the trend (or raw values) over the last 14–28 days, shown as kg/week. Libra (the Android app) and Hacker's Diet both use a smoothed trend plus a slope. Energy-balance conversions (~7,700 kcal/kg) are **rough** and should be labelled as such [weak].
- **Outlier handling**: flag readings > 3 kg away from the trend (likely typos or unit errors). Keep them, but ask for confirmation.
- Show raw points faded and the trend line bold. Never show daily deltas as "progress".
- Apply the same EWMA to waist (α = 0.25 per weekly reading) and to e1RM per exercise (per-session α ≈ 0.3) to reduce noise.

---

## 9. Consolidated data-model outline

```text
-- Catalogue
Exercise, ExerciseVariant(parent_id), MuscleGroup, Equipment, ExerciseMedia(licence, author)
-- Logging
Session(type, start/end, session_rpe, bodyweight_kg, hr_recording_id?, plan_item_id?)
SessionExercise(order, superset_group, rule_snapshot)
Set(set_type, side, load/added/assist, reps, duration, distance, units, rir, to_failure, partial,
    cluster_id, completed_at, planned_set_id?)
PersonalRecord(exercise_id, pr_type, value, set_id, achieved_at)
-- Planning
Plan(goal_ids, start, end) -> Phase(weeks, week_modifiers, tid_target?) -> ScheduledWorkout(date, ref)
Template -> TemplateItem -> PlannedSetSpec(load_spec, reps/rep_range, target_rir)
ProgressionRule(kind, params, state)
-- Goals
Goal(kind, metric_ref, aggregation, comparator, target, window, deadline, parent_goal_id)
GoalEvaluation(date, value, met)
-- Body
BodyMeasurement(type, value, unit, measured_at, source[manual|health_connect|device])
-- Derived/cached (recomputable)
ExerciseDaily(e1rm, best_set, volume_load), MuscleWeek(fractional_sets, frequency)
```

All derived tables can be rebuilt from raw logs. Version the formula choice (e.g. `e1rm_formula = epley_v1`) so changing it triggers a recompute.

---

## 10. Claims not verified in this research (check before relying on them)

- Exact thresholds in the **published** Pelland et al. 2026 paper (~11 fractional sets/session, ~2 direct sets for strength, ~31 sets/week). These figures come from the preprint and press coverage.
- Singer et al. 2024 rest-interval meta-analysis details. Pallarés 2021 / Wolf 2023 ROM citations. Zhang et al. 2021 autoregulation meta-analysis. Robineau 2016 spacing details. Williamson 2022 and Swann goal-type papers. Silverman & Barasch 2023 streak paper.
- Exact `bw_factor` values for push-ups (Suprak/Ebben).
- Licence of the wger muscle SVGs and of the Everkinetic illustrations. Liftosaur's licence. wger 2.3+ progression feature details.
- The bodybuilding.com origin of free-exercise-db texts is my inference from similarity and a reverse-image-search report in a GitHub issue. It is not legally established.
- DOIs marked below with † come from my reference knowledge and were not re-resolved in this session.

---

## Sources

Strength science and metrics
- Zourdos MC et al. (2016). Novel resistance training-specific RPE scale measuring repetitions in reserve. *JSCR* 30(1):267–275. https://doi.org/10.1519/JSC.0000000000001049 †
- Helms ER, Cronin J, Storey A, Zourdos MC (2016). Application of the RIR-based RPE scale for resistance training. *Strength Cond J* 38(4):42–49. https://doi.org/10.1519/SSC.0000000000000218
- Halperin I et al. (2022). Accuracy in predicting repetitions to task failure in resistance exercise: scoping review and exploratory meta-analysis. *Sports Med* 52:377–390. https://pubmed.ncbi.nlm.nih.gov/34542869/
- Robinson ZP, Pelland JC, Remmert JF et al. (2024). Exploring the dose–response relationship between estimated RT proximity to failure, strength gain, and muscle hypertrophy. *Sports Med* 54(9). Preprint: https://doi.org/10.51224/SRXIV.295 ; https://rke.abertay.ac.uk/en/publications/exploring-the-dose-response-relationship-between-estimated-resist/
- Refalo MC et al. (2023). Influence of RT proximity-to-failure on skeletal muscle hypertrophy: a systematic review with meta-analysis. *Sports Med* 53:649–665. https://doi.org/10.1007/s40279-022-01784-y †
- Schoenfeld BJ, Ogborn D, Krieger JW (2017). Dose-response relationship between weekly RT volume and increases in muscle mass. *J Sports Sci* 35(11):1073–1082. https://doi.org/10.1080/02640414.2016.1210197 †
- Ralston GW et al. (2017). The effect of weekly set volume on strength gain: a meta-analysis. *Sports Med* 47:2585–2601. https://pubmed.ncbi.nlm.nih.gov/28755103/
- Baz-Valle E et al. (2022). A systematic review of the effects of different RT volumes on muscle hypertrophy. *J Hum Kinet* 81:199–210. https://pmc.ncbi.nlm.nih.gov/articles/PMC8884877/
- Pelland JC, Remmert JF, Robinson ZP, Hinson SR, Zourdos MC (2026). The resistance training dose response: meta-regressions exploring the effects of weekly volume and frequency on muscle hypertrophy and strength gains. *Sports Med* 56:481–505. https://doi.org/10.1007/s40279-025-02344-w (preprints: https://sportrxiv.org/index.php/server/preprint/view/460 , /537)
- Swinton PA, Schoenfeld BJ, Murphy A (2024). Dose–response modelling of resistance exercise across outcome domains. *Sports Med* 54:1579–1594. https://pmc.ncbi.nlm.nih.gov/articles/PMC11239729
- Schoenfeld BJ, Ogborn DI, Krieger JW (2015). Effect of repetition duration during RT on muscle hypertrophy: meta-analysis. *Sports Med* 45:577–585. †
- Schoenfeld BJ, Grgic J, Krieger J (2019). How many times per week should a muscle be trained to maximize hypertrophy? *J Sports Sci* 37(11):1286–1295. †
- LeSuer DA, McCormick JH, Mayhew JL, Wasserstein RL, Arnold MD (1997). Accuracy of prediction equations for estimating 1-RM in bench press, squat and deadlift. *JSCR* 11(4):211–213. https://www.unm.edu/~rrobergs/478PredictionAccuracy.pdf
- Reynolds JM, Gordon TJ, Robergs RA (2006). Prediction of 1RM strength from multiple RM testing and anthropometry. *JSCR* 20(3):584–592. https://www.unm.edu/~rrobergs/478RMStrengthPrediction.pdf
- Epley B (1985) *Poundage Chart*; Brzycki M (1993) *JOPERD* 64(1):88–90; Lombardi VP (1989) *Beginning Weight Training*; Mayhew JL et al. (1992) *J Appl Sport Sci Res* 6:200–206; Wathan D (1994) in *Essentials of Strength Training and Conditioning*. Overview: https://en.wikipedia.org/wiki/One-repetition_maximum
- Marzagão T (2026). A weight-dependent 1RM prediction equation optimized on 303,494 near-failure sets. arXiv:2603.17495 (preprint). https://arxiv.org/abs/2603.17495
- Foster C et al. (2001). A new approach to monitoring exercise training. *JSCR* 15(1):109–115. †

Heart rate / energy expenditure
- Reis VM et al. (2019). Are wearable HR measurements accurate to estimate aerobic energy cost during low-intensity resistance exercise? *PLOS ONE*. https://www.ncbi.nlm.nih.gov/pmc/articles/PMC6705857/
- Validity of Apple Watch 6, Polar Vantage V, Fitbit Sense for HR and EE (2022). https://pubmed.ncbi.nlm.nih.gov/34957939/
- Smartwatch HR/EE across endurance and resistance modalities (2026). *Sensors* 26(8):2526. https://www.mdpi.com/1424-8220/26/8/2526

Programming, periodisation, deloads
- Moesgaard L et al. (2022). Effects of periodization on strength and muscle hypertrophy in volume-equated RT programs. *Sports Med* 52:1647–1666. https://pubmed.ncbi.nlm.nih.gov/35044672/
- Williams TD et al. (2017). Comparison of periodized and non-periodized RT on maximal strength: meta-analysis. *Sports Med* 47:2083–2100. †
- Helms ER et al. (2018). RPE vs. percentage 1RM loading in periodized programs matched for sets and repetitions. *Front Physiol* 9:247. †
- Bell L et al. (2023). Integrating deloading into strength and physique sports training programmes: an international Delphi consensus. *Sports Med Open* 9:87. https://shura.shu.ac.uk/32417/1/s40798-023-00633-0.pdf
- Bell L et al. (2024). A practical approach to deloading. https://shura.shu.ac.uk/35313/
- Coleman M et al. (2024). Gaining more from doing less? Effects of a one-week deload period during supervised RT. *PeerJ* 12:e16777. https://peerj.com/articles/16777
- Androulakis-Korakakis P et al. (2021). The minimum effective training dose required for 1RM strength in powerlifters. *Front Sports Act Living* 3:713655. https://www.frontiersin.org/journals/sports-and-active-living/articles/10.3389/fspor.2021.713655/
- Spiering BA et al. (2021). Maintaining physical performance: the minimal dose of exercise needed to preserve endurance and strength over time. *JSCR* 35(5):1449–1458. https://doi.org/10.1519/JSC.0000000000003964
- Wendler J (2011). *5/3/1, 2nd ed.* (practice source, not science)

Concurrent training
- Hickson RC (1980). Interference of strength development by simultaneously training for strength and endurance. *Eur J Appl Physiol* 45:255–263. https://doi.org/10.1007/BF00421333 †
- Wilson JM et al. (2012). Concurrent training: a meta-analysis examining interference of aerobic and resistance exercises. *JSCR* 26(8):2293–2307. https://doi.org/10.1519/JSC.0b013e31823a3e2d †
- Schumann M et al. (2022). Compatibility of concurrent aerobic and strength training for skeletal muscle size and function: updated systematic review and meta-analysis. *Sports Med* 52:601–612. https://doi.org/10.1007/s40279-021-01587-7 ; https://pubmed.ncbi.nlm.nih.gov/34757594/
- Lundberg TR, Feuerbacher JF, Sünkeler M, Schumann M (2022). The effects of concurrent aerobic and strength training on muscle fiber hypertrophy. *Sports Med* 52:2391–2403. (catalogue record: https://katalog.lib.cas.cz/KNAV/EdsRecord/edsair,edsair.doi...........daf959dfd1e6397b07fea06b3c756b76)
- Murlasits Z, Kneffel Z, Thalib L (2018). The physiological effects of concurrent strength and endurance training sequence: systematic review and meta-analysis. *J Sports Sci* 36(11):1212–1219. †
- Impellizzeri FM et al. (2020). Acute:chronic workload ratio: conceptual issues and fundamental pitfalls. *IJSPP* 15(6):907–913. †

Endurance TID
- Seiler S (2010). What is best practice for training intensity and duration distribution in endurance athletes? *IJSPP* 5(3):276–291. https://doi.org/10.1123/ijspp.5.3.276 †
- Stöggl T, Sperlich B (2014). Polarized training has greater impact on key endurance variables than threshold, high intensity, or high volume training. *Front Physiol* 5:33. https://doi.org/10.3389/fphys.2014.00033
- Rosenblat MA et al. (2025). Which training intensity distribution intervention will produce the greatest improvements in VO2max and TT performance? IPD network meta-analysis. *Sports Med* 55:655–673. https://link.springer.com/content/pdf/10.1007/s40279-024-02034-z.pdf

Goals and behaviour change
- Locke EA, Latham GP (2002). Building a practically useful theory of goal setting and task motivation. *Am Psychol* 57(9):705–717. †
- Michie S et al. (2009). Effective techniques in healthy eating and physical activity interventions: a meta-regression. *Health Psychol* 28(6):690–701. https://doi.org/10.1037/a0016136 †
- Michie S et al. (2013). The behavior change technique taxonomy (v1) of 93 hierarchically clustered techniques. *Ann Behav Med* 46(1):81–95. https://doi.org/10.1007/s12160-013-9486-6 †
- Deci EL, Koestner R, Ryan RM (1999). A meta-analytic review of experiments examining the effects of extrinsic rewards on intrinsic motivation. *Psychol Bull* 125(6):627–668. †
- Run-streak attachment and negative consequences (PLOS ONE, University of Stirling). https://www.stir.ac.uk/research/hub/file/2261489
- Competition-based gamification in a fitness app, preregistered experiment (Lancaster eprint). https://eprints.lancs.ac.uk/236648/1/manuscript.pdf

Exercise databases and licences
- wger docs (licence statement): https://wger.readthedocs.io/en/latest/ ; repo: https://github.com/wger-project/wger ; API (queried 2026-12-08): https://wger.de/api/v2/exerciseinfo/ , https://wger.de/api/v2/exerciseimage/ , https://wger.de/api/v2/license/
- free-exercise-db: https://github.com/yuhonas/free-exercise-db ; image-licence issues: https://github.com/yuhonas/free-exercise-db/issues/2 , https://github.com/wrkout/exercises.json/issues/305
- ExerciseDB API Terms of Use: https://exercisedb.notion.site/ExerciseDB-API-Terms-of-Use-226983b728ca8090bf7be79564e4b356
- Creative Commons, BY-SA 4.0 ↔ GPLv3 one-way compatibility: https://creativecommons.org/share-your-work/licensing-considerations/compatible-licenses/ †

Body metrics
- Walker J. *The Hacker's Diet* (trend smoothing). https://www.fourmilab.ch/hackdiet/ †
- Hodgdon JA, Beckett MB (1984). Prediction of percent body fat for U.S. Navy men and women from body circumferences and height. NHRC Reports 84-11/84-29. †
- Ashwell M, Gunn P, Gibson S (2012). Waist-to-height ratio is a better screening tool than waist circumference and BMI for adult cardiometabolic risk factors: systematic review and meta-analysis. *Obes Rev* 13(3):275–286. †
- WHO (2008/2011). Waist circumference and waist–hip ratio: report of a WHO expert consultation. †

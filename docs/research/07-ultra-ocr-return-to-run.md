# 07 – Goal-specific research: return-to-run after injury → 60 km ultra-OCR in ~10 months

Status: research input for the first app specification. Date: 2026-12-08.
Scope: what is *specific* to the app's reference use case (strength-trained amateur, running restarts from zero after an unspecified injury, 60 km obstacle course race in ~10 months). General endurance diagnostics, load metrics (TRIMP/CTL/ATL, DFA-α1, zone models), HRV/sleep/readiness, generic strength science, BLE, stack and UI are covered in other reports and only referenced here.

Evidence labels used throughout:

- **[E-strong]** consistent findings from RCTs, meta-analyses or consensus statements
- **[E-mod]** prospective cohorts, single good trials, systematic reviews with weak primary data
- **[Conv]** coaching or clinical convention; plausible, widely used, not properly tested
- **[Unverified]** I could not confirm it against a primary source during this research. Treat it as a hypothesis.

> **Medical boundary (applies to the whole document).** The app is a training log and planner. It must not diagnose injuries, decide whether a tissue has healed, or clear the user to run. It can (a) record a diagnosis and constraints that a clinician gave, (b) enforce those constraints and conservative generic progressions the user chose, (c) track symptoms with validated-style scales, and (d) show red-flag prompts that say "stop and see a clinician". Wording should be: "general training information, not medical advice; follow your physiotherapist/doctor where they differ."

---

## 1. Feasibility and honest risk assessment

### 1.1 What the goal actually requires

A 60 km ultra-OCR is closer to a **mountain/trail ultramarathon with 100+ strength-endurance interruptions** than to a road race (see §4). Typical finish times for amateurs are **8–14 h**. Organisers advertise Spartan Ultra (50 km) finishes at 7–10 h. Strong Viking's Ultra Viking (60 km, 135+ obstacles) has a **10 h limit with intermediate cut-offs**. That limit is tight for a runner who started from zero 10 months earlier. **What matters most is durability over 8–12 h and the cut-off, not VO2max.**

### 1.2 Feasibility verdict (judgement, not evidence)

There are no studies on "zero → 60 km OCR after injury". The verdict below combines return-to-run (RTR) protocol durations, running-injury epidemiology and ultra coaching practice. **[Conv / judgement]**

| Scenario | Rough feasibility of *finishing* (not racing) in ~10 months |
|---|---|
| Minor soft-tissue problem or low-risk BSI/tendinopathy; pain-free continuous running reached in ≤ 8–10 weeks; no further major setback | **Realistic.** Aim for a finish with generous cut-offs and a run/hike strategy. |
| RTR takes 3–4 months (e.g. high-risk BSI, post-surgical, recurrent tendinopathy) | **Marginal.** About 5–6 months remain for base + specific work. Choose a race without a hard 10 h cut-off, or switch to a fallback. |
| Second injury/setback of ≥ 6 weeks after month 4, or post-ACL-reconstruction under ~9–12 months | **Unrealistic for 60 km.** Switch to a fallback goal. |

The main risk is **musculoskeletal tissue capacity, not the aerobic engine**. A strength-trained person's cardiovascular fitness can be maintained or built with cross-training. Bone, tendon and the running-specific muscle–tendon units adapt more slowly, and previous injury is the most consistently reported risk factor for a new running injury (Saragiotto 2014; van der Worp 2015; van Poppel 2021) **[E-mod]**. About a third of runners report an injury in observational GPS cohorts (Garmin-RUNSAFE: 35 % over 18 months; Frandsen 2025) **[E-mod]**. Even with good management, the plan should assume **at least one interruption of 1–3 weeks**.

### 1.3 Milestones and go/no-go gates

These gates are pragmatic **[Conv]**. The app should model them as **evaluable criteria on the goal**, not as fixed dates. Month numbers assume a 43-week runway (T = race week).

| Gate | Latest sensible timing | Criteria (all must hold) | If missed |
|---|---|---|---|
| G0 Clearance | wk 0–2 | Clinician OK to start graded running (or user confirms self-managed minor issue); injury info captured (§2.6) | Stay in rehab + cross-training; no running plan |
| G1 Running restored | ≤ T-30 wk (month ~3) | 30 min continuous easy running, ≥ 3×/wk for 2 consecutive weeks; pain ≤ allowed level (§2.3) and no next-morning worsening; hop/calf benchmarks met (§2.4) | Move race to fallback list; shift "primary goal" decision to G2 |
| G2 Base established | ≤ T-22 wk (month ~5) | Weekly running ≥ 3 h (≈ 30–35 km) for 3 of 4 weeks; long run ≥ 90 min; hike ≥ 3 h with ≥ 800 m gain; no pain flags in 3 weeks | Switch primary goal to fallback (e.g. 21 km or marathon OCR), keep 60 km as "stretch" |
| G3 Specific readiness | ≤ T-10 wk (month ~7.5) | Completed tune-up (13–21 km OCR or equivalent long obstacle day); 4–5 h time-on-feet day with ≥ 1500 m gain without breakdown; grip/carry benchmarks at target (§6) | Downgrade to 42 km / Beast-type event or a team/relay format |
| G4 Final confirmation | T-4 wk | Longest day (5–6 h) or back-to-back done; no active injury; illness-free last 2 weeks | Start the race with a pre-planned "drop at half" rule, or DNS |

### 1.4 Fallback goals the goal system must support

- **Downgrade in distance:** 60 km → 42 km (Iron Viking marathon OCR, Spartan Beast/Ultra-half) → 21 km (Spartan Beast / Super) → 13 km.
- **Downgrade in format:** race → team/relay variant → "finish within cut-off" → "start and complete the first stage" (Ultra Viking is staged).
- **Shift in time:** same 60 km goal, next season (12–18 months). This is often the best fallback after a BSI or surgery.
- **Process goals:** "run 3×/wk pain-free for 12 weeks", "dead hang 90 s", "1000 vertical m in < 1:45 h". These keep motivation when the outcome goal moves.

Data-model consequence: a goal can have **linked alternative goals** with their own target dates, and the app proposes a switch when a gate fails. The user makes the decision; the app never switches automatically.

---

## 2. Return-to-running after injury

### 2.1 General principles

1. **Criteria-based beats time-based progression.** Reviews of RTR keep finding that protocols are mostly time-based and poorly validated. After ACL reconstruction, the median time to first permitted run in 201 studies was 12 weeks (range 5–39), and fewer than 1 in 5 studies used strength or performance criteria. The authors recommend combining time-based and performance-based criteria (Rambaud 2018, BJSM) **[E-mod]**. For hamstring strain, progression is largely pain-based, and objective criteria are recommended but not standardised (Hickey 2017). The London hamstring Delphi (2023) agreed on criteria-based, symptom- and capacity-led progression, but did not agree on strength benchmarks **[E-mod / consensus]**. For tibial BSI, a 2024 scoping review found no established criteria for when to resume running and recommends an individualised graduated walk-run start, guided by symptoms (Sports Med 2024, doi 10.1007/s40279-024-02051-y) **[E-mod]**.
2. **Walk-run progressions** on non-consecutive days are the common starting point across injury types. Volume is progressed before intensity, and consecutive-day running comes last (Warden et al. 2016 graded program, reproduced in BJSM blog; Warden, Edwards & Willy 2021 JOSPT for low-risk tibial/metatarsal BSI) **[Conv, supported by expert frameworks]**.
3. **Symptom monitoring** is what drives progress or regression (§2.3).
4. **Keep loading the injured tissue during and after RTR.** This means heavy slow resistance for tendons, eccentric/high-speed loading for muscle strains, and jump training for bone. Warden 2021 recommends continuing optimal loading, including jump training and/or gait retraining, after return **[Conv/E-mod]**.

### 2.2 Generic walk-run ladder (template; clinician may override)

The structure follows the Warden 2016-style staged program: 3 sessions/week on non-consecutive days, and each stage repeated until it is completed symptom-free **[Conv]**. Example:

| Stage | Session (total ≈ 20–30 min) | Advance when |
|---|---|---|
| 0 | Brisk walk 30–45 min pain-free (prerequisite) | 3 sessions pain-free, no next-day symptoms |
| 1 | 5 × (1 min run / 2 min walk) | 2–3 sessions meet pain rules |
| 2 | 6 × (2 min run / 1 min walk) | same |
| 3 | 5 × (4 min run / 1 min walk) | same |
| 4 | 3 × (8 min run / 1 min walk) | same |
| 5 | 20 min continuous | same |
| 6 | 30 min continuous, 3×/wk | 2 weeks → G1 |
| 7 | Add a 4th day (first consecutive-day pair), then strides, then hills | per §3 rules |

Rules: easy effort only (RPE ≤ 3–4/10 or HR in the lowest aerobic zone); flat, predictable surface first (track/firm trail/treadmill); no downhill running or speed until stage 6+. Pain that breaks the rules means **repeat the stage, or go back one stage** if symptoms persist into the next morning.

### 2.3 Pain-monitoring models

- **Silbernagel / Thomeé pain-monitoring model (tendinopathy)**. Commonly operationalised as: pain during activity is allowed up to **5/10 NRS** (with 0–2 "safe" and 2–5 "acceptable"). Pain after activity must have settled by the **next morning**. Morning pain and stiffness must **not increase week to week**. (Silbernagel et al. 2007 AJSM; Silbernagel & Crossley 2015 JOSPT; the model is used in the 2020 JOSPT clinical commentary, PMC7249277.) **[E-mod]** *The exact 5/10 threshold comes from the 2007 trial. I confirmed only secondary descriptions, so check the primary paper before shipping thresholds as defaults.*
- **Bone stress injury.** Progression should be **pain-free or close to it**. Warden 2021 starts RTR after 5 consecutive pain-free days of daily activities, and any symptom during or after a run means regression **[Conv/E-mod]**. Many clinicians allow 0–2/10 at most. Localised bony pain is a stop signal.
- **Muscle strain.** Progression stays within **pain-free** limits (Hickey 2017) **[E-mod]**.
- **Post-surgical/joint.** Clinician-set limits apply. Effusion/swelling after a run (e.g. a knee "stroke test" grade) is often used as the regression trigger in ACL protocols **[Conv]**.

**App implementation:** after every run, a 3-question check-in: pain during (0–10), pain 1 h after (0–10), and next-morning pain/stiffness (0–10) at the injury site, plus a location tag. A per-injury **pain-rule profile** (thresholds plus the "next morning" and "week-on-week" rules) is set by the user or clinician and defaults to the conservative class profile.

### 2.4 Readiness criteria and field tests (for "ready to start" and "ready to progress")

These are proposed defaults labelled **[Conv]**. The thresholds are not validated cut-offs.

| Test | Typical criterion | Notes |
|---|---|---|
| Pain-free walking | 30–45 min brisk, no next-day symptoms | universal prerequisite |
| Single-leg heel raises (to fatigue, metronome) | ≥ 20–25 reps and ≥ 90 % of the other side | calf–soleus capacity is key for running and especially for Achilles/BSI. Normative ~25 reps (Hébert-Losier 2009, **[Unverified]** exact norm) |
| Single-leg hop in place | 10–30 painless hops | common BSI and tendon screen |
| Single-leg squat / step-down | controlled, no pain, symmetric | knee/hip injuries |
| Hop tests (single, triple, crossover, 6 m timed) | Limb symmetry index ≥ 90 % | standard after ACL/knee surgery; mostly a return-to-sport test, and RTR often uses ~70–80 % **[Conv]** |
| Strength (e.g. isometric knee extension, handheld dynamometer if available) | ≥ 70–80 % LSI for RTR | the app can only record values the user enters |
| Effusion/swelling | none or trace | post-surgical knee |

### 2.5 Differences by injury class (what the app needs to know)

| Class | Typical RTR shape | Pain rule | Important specifics | App behaviour |
|---|---|---|---|---|
| **Bone stress injury (BSI)**, low-risk sites (posteromedial tibia, 2nd–4th metatarsal, fibula) | Walk-run after 5 pain-free days of daily activity; RTR often 6–12 weeks in total | pain-free | Check for low energy availability/REDs. Bone responds to short, intermittent loading. Recurrence is common | Default to the conservative ladder; mandatory REDs questions; no consecutive days until late |
| **BSI, high-risk sites** (femoral neck, anterior tibial cortex, navicular, 5th metatarsal base, sesamoids, talus, pubic ramus) | Often non-weight-bearing period, clinician-guided; RTR months | clinician-defined | Risk of complete fracture | **No app-generated running plan without an entered clinician clearance + constraints** |
| **Tendinopathy** (Achilles, patellar, proximal hamstring) | Can often keep running within pain rules; load management + heavy slow resistance | Silbernagel ≤ 5/10, settles by next morning | Avoid sudden hill/speed/plyo spikes; tendons are slow to adapt | Allow running from day 1 if within rules; flag hills, speed and jumps |
| **Muscle strain** (calf, hamstring) | Pain-free progression; high-speed running reintroduced last; calf strains recur during long, slow runs | pain-free | Re-injury in first 2 months is common | Cap speed work; progress long runs cautiously |
| **Joint/ligament** (ankle sprain, knee) | Depends on stability/effusion; ankle: balance + strength; trail surfaces later | low pain, no swelling | Uneven terrain and OCR landings are a specific risk | Uneven-terrain gating, landing/jump progression |
| **Post-surgical** (ACL-R, meniscus, Achilles repair, fracture fixation) | Surgeon/physio protocol; RTR median ~12 wk post ACL-R but criteria-based; RTS commonly ≥ 9 months for ACL-R | protocol-defined | Running ≠ readiness for jumping/cutting/obstacle landings | **Clinician-set constraints mandatory**; app only enforces them |
| **Unknown / undiagnosed** | Treat as the most conservative relevant class | pain-free | Persistent, worsening or night pain → see a clinician | App recommends assessment before running |

### 2.6 Information the app should ask for (injury intake)

1. Diagnosis (free text plus class picklist), who made it (self / physio / doctor), imaging confirmation (yes/no/unknown), grade if known.
2. Body site and side. Date of onset or surgery.
3. Current symptoms: pain at rest, at night, walking, stairs, hopping (0–10).
4. Clinician constraints, entered verbatim and as structured fields (max run minutes per session/week, allowed surfaces, no hills, no jumping, re-assessment date). Each has a **source** and a **valid-until** date.
5. History: same or similar injury before (count, last date), other running injuries in the last 12 months.
6. Risk screening for BSI/REDs (non-diagnostic): recent unintended weight loss, restrictive eating, menstrual disturbance if applicable, previous BSI, known low bone density. A positive answer prompts a recommendation to see a sports physician or dietitian and switches on the conservative profile. The IOC REDs CAT2 is for clinicians only (Mountjoy 2023; Stellingwerff 2023), so the app must not "score" REDs.
7. Baseline capacities from §2.4.

### 2.7 App vs clinician: where the line is

App **may**: store constraints, enforce limits, offer generic published progressions labelled as general information, log symptoms, show trends, and prompt the user to consult.
App **must not**: name a diagnosis, interpret symptoms as "healed", decide clearance, change clinician constraints automatically, or give treatment advice (medication, imaging, etc.).

**Red-flag prompts** (stop running and see a clinician): pain at rest or at night; focal bone tenderness; pain that worsens during a run or makes the user limp; swelling, locking or giving-way; numbness or tingling; symptoms after a fall. Cardiac signs (chest pain, unusual breathlessness, fainting, palpitations) mean **stop and seek medical care immediately**.

---

## 3. Running load progression and injury prevention

### 3.1 What the evidence supports

| Topic | Finding | Strength |
|---|---|---|
| **Previous injury** | Most consistent risk factor (previous injury in the last 12 months; Saragiotto 2014; van der Worp 2015; van Poppel 2021 for long-distance runners). Previous injury was also a risk factor in Malisoux 2015 | [E-mod] |
| **"10 % rule"** | Graded 13-week program following the 10 % rule vs standard 8-week program: injuries 20.8 % vs 20.3 %, no difference (Buist 2008 AJSM, GRONORUN, novices training for 4-mile race) | [E-mod]; rule **not supported as a protective threshold** |
| **Weekly progression in novices** | Increases > 30 % over 2 weeks were associated with *distance-related* injuries (e.g. patellofemoral pain, ITBS, plantar fasciitis, Achilles, medial tibial stress, gluteus medius strain), not with all injuries (Nielsen 2014 JOSPT, n = 874) | [E-mod] |
| **Single-session spikes** | Garmin-RUNSAFE (5205 runners, 588 071 sessions, 18 months). Running a session longer than the **longest run of the previous 30 days by > 10 %** was associated with a higher rate of overuse injury, and risk increased with spike size. Weekly ACWR and week-to-week change were weaker predictors (Frandsen et al. 2025, BJSM 59:1203–1210) | [E-mod] – strongest current support for a guardrail |
| **ACWR** | Methodologically flawed. Ratio coupling and statistical artefacts, with no established causal link; "time to dismiss" (Impellizzeri 2020 IJSPP; 2021 Sports Med) | Do **not** use as a hard warning |
| **Strength training** | Strength training reduced sports injuries to < 1/3 (RR ≈ 0.32; Lauersen 2014 BJSM) and RR 0.34 with a dose effect (Lauersen 2018 BJSM). Mostly team sports, few trials. The "overuse halved" figure is for exercise programmes in general, not strength training | [E-mod–strong] for sport in general; extrapolated to running |
| **Strength training for running performance** | Running economy improved 2–8 % vs running-only controls in 20 of 24 studies (Blagrove 2018 Sports Med). Heavy loads (≥ 80 % 1RM) are most effective for economy (Sports Med 2024 meta) | [E-mod–strong] |
| **Concurrent training** | No interference with whole-muscle hypertrophy or maximal strength. Explosive strength is blunted, especially in same-session training; separate by ≥ 3 h (Schumann 2022 Sports Med, 43 studies) | [E-strong] |
| **Cadence** | Increasing step rate by 5–10 % reduces hip and knee loading (Heiderscheit 2011 MSSE, biomechanical) | [E-mod] for load change; **injury reduction not proven** |
| **Shoe rotation** | Using > 1 pair in parallel: HR 0.61 for injury (Malisoux 2015 SJMSS, cohort) | [E-mod/weak] observational |
| **Surfaces** | No consistent evidence that a surface type prevents injury. The practical rule is that a *sudden change* in surface or gradient is a new load | [Conv] |
| **Energy availability (REDs)** | Low energy availability is linked to BSI and impaired adaptation (IOC REDs consensus, Mountjoy 2023) | [E-strong] consensus |
| **Sleep** | Short sleep is associated with injury in adolescent athletes (e.g. Milewski 2014, < 8 h) **[Unverified for adults/runners]** | [weak] |
| **Load–capacity framework** | Injury happens when the load on a structure exceeds its capacity. Both sides change over time (Bertelsen 2017 SJMSS) | conceptual |

### 3.2 Guardrails to implement (thresholds are defaults the user can edit)

The UI should present these as **warnings with explanations**, not hard blocks. Clinician constraints are the exception: they are hard limits until their valid-until date.

| # | Rule | Default threshold | Level | Basis |
|---|---|---|---|---|
| R1 | **Single-session spike**: planned or actual run distance (and duration for trail) vs longest run in the last 30 days | warn > +10 %; strong warn > +30 % | high priority | Frandsen 2025 [E-mod] |
| R2 | **Two-week progression**: running distance/time in the last 14 d vs the previous 14 d | warn > +30 % (during RTR > +20 %) | medium | Nielsen 2014 [E-mod] |
| R3 | **Weekly progression** guide during build | suggest ≤ 10–20 %/wk with a recovery week every 3–4 wks | info | [Conv]; Buist shows 10 % is not magic |
| R4 | **Intensity gating**: no intervals/tempo until ≥ 4 weeks of consistent continuous running; strides first, then hills, then threshold | block in plan generator | medium | [Conv] |
| R5 | **Downhill/vertical spike**: weekly descent metres vs 4-week max | warn > +20–30 % | medium | [Conv]; eccentric quad load (repeated-bout effect) |
| R6 | **Pain rules** per injury profile (§2.3) | profile-specific | high | Silbernagel/Warden |
| R7 | **Consecutive days**: first consecutive-day running only after stage 6 | block in RTR | medium | Warden-style [Conv] |
| R8 | **New-stimulus stacking**: no more than one new stimulus per week (new surface, shoes, hills, speed, plyos, load carries) | warn if ≥ 2 | low–medium | [Conv] |
| R9 | **Total impact load**: running + hiking + jumping obstacles counted together for "impact minutes" | info | [Conv] |
| R10 | **Previous-injury modifier**: if the injury history is positive, apply stricter defaults (R1 warns above +5 %, R2 above +20 %) | — | [Conv], motivated by risk factor data |
| R11 | **REDs/energy flags**: weight drop > ~2–3 %/month during heavy training, or positive screening answers | prompt clinician/dietitian | high | Mountjoy 2023 |
| R12 | **Illness return**: no intensity after fever until symptom-free; resume at reduced volume | info/block | medium | [Conv] |
| R13 | ACWR | display only, if at all; never alert | — | Impellizzeri |

**Rules that are weak or popular myths:** the fixed "10 % rule" as protection (Buist 2008), ACWR "sweet spot 0.8–1.3", 180 spm as a universal cadence target, "soft surfaces prevent injury", pronation-based shoe prescription, and "stretching prevents running injuries". None of these is a reliable injury-prevention rule.

### 3.3 Volume, frequency and intensity distribution

- Frequency before duration: going from 3→4→5 days at short durations spreads the load **[Conv]**.
- Intensity distribution for ultra preparation: mostly low intensity (≈ 80–90 % of time in the lowest zones), with 1 quality session/week in build (hills or threshold). Zone models are covered in report 01.
- For trail/OCR, **use time-on-feet and vertical metres** as primary volume units, with distance secondary.

---

## 4. Demands of ultra-distance OCR

### 4.1 Relevant formats (Europe/DACH)

| Event | Distance / obstacles | Limits | Notes |
|---|---|---|---|
| **Spartan Ultra** | ~50 km, ~60 obstacles; often 2 laps | Cut-offs event-specific. Examples: Japan 8 h for both laps (Open); Romania Elite < 10 h, Age Group < 13 h, Open no cut-off. Advertised average finish 7–10 h | Kaprun (AT), 12 Sep 2026: first Ultra in the DACH region, ~3000 m elevation at the foot of the Kitzsteinhorn. Halfway drop bin common. Failed obstacle = 30 burpees (Open) or penalty loop; Elite/AG rules changed 2023 |
| **Strong Viking Ultra Viking** | 60 km, 135+ obstacles, 4 stages | **10 h** + stage cut-offs | Mostly NL/BE/DE flat-to-hilly venues; water obstacles. Iron Viking: 42 km, 100+ obstacles, 7.5 h (older listing) |
| **Getting Tough – The Race** (Rudolstadt, DE) | ~24 km, 150+ obstacles | — | Early December; ~5 °C water. Useful **cold tune-up**, not a 60 km |
| **Tough Mudder** (Infinity / Toughest / 24 h formats) | laps of ~8 km for 8–24 h | time-based | Lap format; useful as a durability rehearsal **[Unverified current EU calendar]** |
| Other DE events (Braveheart Battle, XLETIX, Muddy) | ≤ ~30 km | — | **[Unverified]** distances; possible tune-ups |

Event details vary and must be entered per race. The plan template needs these parameters: distance, elevation, obstacle count, cut-offs, water/air temperature, penalty system and lap structure.

### 4.2 Physiological and practical demands

Peer-reviewed data on ultra-OCR are **almost absent**. The available evidence:
- A 24 h extreme OCR case study found unreliable HR from water obstacles, average intensity ~3.4 METs, and lap times driven by obstacle success rather than fatigue (IJERPH 2019, 16(16):2879) **[weak, n = 1]**.
- In Spartan 5 km and 13 km races (n = 68), pre-race **handgrip strength correlated with performance**, and lower-limb stability declined after the race, which the authors linked to higher injury risk (Applied Sciences 2024, 14(20):9604) **[E-mod, short races]**.

Everything below is derived from course formats plus ultra-trail physiology **[Conv]**:

- **Duration** of 8–14 h at mostly low intensity, with spikes at obstacles and climbs. This needs aerobic durability, fat oxidation and gut tolerance (typically 60–90 g carbohydrate/h practised in training; general sports nutrition guidance).
- **Elevation**: up to ~3000 m+ (alpine Spartan). Uphill power-hiking efficiency is important, and **eccentric quad damage on descents** is a major cause of late-race decline. The repeated-bout effect means prior downhill exposure protects, so descents must be trained progressively.
- **Grip/hanging**: rigs, monkey bars, multi-rigs and rope climbs. Grip fatigue accumulates over 60–135 obstacles, and failure costs 30 burpees or penalty loops, so 10–30 failures can add a lot of time and energy. Grip *endurance* while fatigued matters more than max grip.
- **Carries**: buckets, sandbags, Atlas stones, sled pulls and hoists. These need trunk and upper-back endurance and are often on climbs.
- **Climbs and walls**: 2–3 m walls, inverted walls, rope climbs. Relative pulling strength and technique matter.
- **Crawls**: barbed-wire crawls, often long and uphill. These need hip/shoulder mobility and tolerance for repeated get-ups.
- **Cold water / wet**: immersion, swims and wet clothing for hours. Hypothermia risk in shoulder seasons, and cold also reduces grip. Train cold exposure and kit selection.
- **Landings** from walls and jumps on fatigued legs and uneven ground: ankle/knee injury risk, which is relevant after a lower-limb injury.
- **Skill**: spear throw, rig techniques and burpee efficiency. Skill is cheap to train and saves a lot of time.

### 4.3 Resulting ability profile (priority for the reference use case)

1. Aerobic base and **durability** (8–14 h). **Highest priority**
2. Uphill hiking and vertical capacity, plus eccentric descent resilience
3. Grip endurance and relative pulling strength (hangs, rigs, rope)
4. Loaded carry capacity (bucket/sandbag on hills)
5. Musculoskeletal robustness of the previously injured area and lower legs (calf/soleus, foot, Achilles, knee)
6. Obstacle skill and burpee economy
7. Cold/wet tolerance, nutrition and logistics
8. Max strength: maintain. A strength-trained athlete already has it and must not lose it, but it is not the limiter.
9. VO2max/threshold: useful but secondary for a finish-oriented goal

---

## 5. Periodisation for ~10 months (template, must be individualised)

### 5.1 Phase model

Durations are **ranges**, and the phases are **criteria-gated**. When a phase overruns, later phases are compressed: base is protected, and specific work is shortened.

| Phase | Typical duration | Objectives | Entry | Exit |
|---|---|---|---|---|
| P0 Assessment | 1–2 wk | Injury intake, baselines (§2.6, §6, §7), race choice | — | G0 |
| P1 Return-to-run | 4–12 wk (injury-dependent) | Walk-run ladder; rebuild tissue capacity; cross-training for aerobic fitness; strength maintained, rehab added | G0 | G1 |
| P2 Base 1 | 6–10 wk | 3→4 runs/wk, easy; long run 45→90 min; hiking with 300→800 m; strides then short hill sprints; grip/carry block starts | G1 | Run ~3 h/wk, long run 90 min, no pain flags 3 wk |
| P3 Base 2 / Build | 6–10 wk | 4–5 runs/wk; long run 2→2.5 h on trail; 1 quality session (hill reps or threshold); vertical 1000→2000 m/wk; descents trained; OCR strength; tune-up short OCR | P2 exit | G2 + 13–21 km OCR or long obstacle day done |
| P4 Specific | 8–10 wk | Long days 4→6 h with obstacles/carries; back-to-back weekends; race-terrain/vertical rehearsal; nutrition, kit and cold practice; strength → maintenance | G2 | G3/G4 |
| P5 Taper | 2 wk (up to 3) | Volume −41–60 %, intensity and frequency kept (Bosquet 2007; endurance meta 2023) | G4 | race |
| Race | — | — | — | — |
| P6 Recovery | 2–4 wk | Easy movement, no hard running ~2 wk; re-assess | race | user-defined |

**Recovery weeks**: every 3rd or 4th week, reduce volume ~30–40 % and keep some intensity **[Conv]**. During P1 the ladder itself paces progression, so no recovery weeks are scheduled.

### 5.2 Weekly structure examples (template)

**P1 (RTR), 6–8 sessions:**
Mon strength A (upper + posterior chain, rehab) · Tue walk-run · Wed cross-training Z2 45–60 min (bike/elliptical/rower) · Thu walk-run + calf/foot rehab · Fri strength B · Sat walk-run or long hike (flat to rolling) · Sun cross-training 60–90 min Z2.

**P3 (build):**
Mon strength (lower heavy, low volume) + easy 30 min · Tue hill reps (e.g. 6–10 × 2–3 min uphill) · Wed easy run + grip/upper · Thu easy run or cross-training · Fri strength (full-body/OCR: carries, pull-ups, hangs) · Sat long trail run 2–2.5 h · Sun hike 2–3 h with gain, or rest.

**P4 (specific), "big weekends":**
Sat 4–6 h trail run/hike with obstacle stations (hang, carry, crawl, burpees) and race nutrition · Sun 2–3 h easy run/hike on tired legs (back-to-back). Midweek: 1 quality session, 1–2 easy runs, 1–2 short heavy strength sessions, skill/grip work.

### 5.3 Long-run / time-on-feet progression (ranges, [Conv])

| Phase | Long run | Long day (run+hike) | Weekly running (time) | Weekly vertical |
|---|---|---|---|---|
| P1 end | 30 min | 60–90 min walk/hike | 1.5 h | — |
| P2 | 45→90 min | 2–3 h | 2.5–4 h | 300–1000 m |
| P3 | 1.5→2.5 h | 3–4 h | 4–6 h | 1000–2000 m |
| P4 | 2.5→3.5 h | 4–6 h, B2B 3+2 h | 5–8 h | 1500–3000 m (alpine race: more) |

Each long-run step still has to pass **R1** (+10 % over the 30-day longest). This naturally limits progression to roughly one long-run increase every 1–2 weeks. Long days should progress by **time**, with obstacle stations and carries counted as load.

### 5.4 Cross-training while running is capped

- Transfer: the aerobic adaptations from cycling, elliptical and rowing partly transfer to running. Cross-training effects never exceed sport-specific training (Tanaka 1994 Sports Med review) **[E-mod]**. A recent meta-analysis of 7 RCTs found no significant difference between run-only and cycle-only groups in running VO2max or performance over ≥ 4 weeks. The evidence is small and old (2026 review, details via secondary source **[Unverified]**). Cycling cross-training may worsen running economy (1995 study) **[E-weak]**. Deep-water running maintained aerobic fitness in trained runners for ~4–6 weeks (Eyestone 1993) **[Unverified, from memory]**.
- **Practical ranking for this goal** **[Conv]**: (1) **incline treadmill/stair walking** (very specific to OCR uphill hiking, low impact, can be progressed with a weight vest later), (2) elliptical (most running-like and low impact), (3) cycling (high volume possible, good for aerobic base), (4) rowing/ski-erg (also trains back and grip endurance).
- Key point: cross-training builds the **engine** but not **tissue tolerance to impact**. Running minutes stay capped by R1–R7, and aerobic volume is filled with cross-training. The app should therefore show "aerobic minutes" and "impact minutes" as separate budgets.

### 5.5 Integrating strength training

- Concurrent training does not compromise hypertrophy or max strength. Explosive strength is blunted in same-session training, so sessions should be **≥ 3 h apart** (Schumann 2022) **[E-strong]**. Fibre-level hypertrophy may be slightly reduced (Lundberg 2022) **[E-mod]**.
- Scheduling **[Conv]**: stack hard days ("hard lower-body strength + quality run on the same day, strength second or ≥ 6 h later"), keep easy days easy, and avoid heavy lower-body work ≤ 48 h before the long run.
- Strength phases:
  - **P1–P2: build/maintain.** Lower body 2×/wk, heavy where rehab allows. Add calf/soleus, tibialis, foot and hip work. Begin grip and hanging.
  - **P3: shift to OCR strength.** Pull-ups (weighted and high-rep), hangs, loaded carries, sled, step-ups/lunges, and **eccentric quad work** (slow step-downs, downhill walking, Nordic-style for hamstrings). Plyometrics are progressed gradually if the injury allows; they are relevant to bone and tendon and to running economy.
  - **P4: maintenance.** 1–2×/wk heavy, low-volume work (e.g. 2–3 × 3–5 at ~85 %) keeps strength; grip and carry endurance are done as conditioning; plyometric volume is low.
  - **Taper:** 1 short heavy session in week 1, minimal in week 2 **[Conv]**.

### 5.6 Taper, tune-up events

- Taper: 2 weeks, progressive volume reduction 41–60 %, intensity and frequency maintained (Bosquet 2007 MSSE, ES 0.59–0.72). A 2023 endurance-specific meta-analysis found similar results (≤ 21 days) **[E-strong]**. For an 8–14 h event, some coaches taper 2–3 weeks **[Conv]**.
- Tune-ups **[Conv]**: a short OCR (5–13 km) in P2/P3 for skill and grip; a 21 km OCR or a long self-made obstacle day 8–12 weeks out; **no full marathon-length OCR within ~6 weeks of the race** for an injury-prone athlete. A December cold race (Getting Tough) is a cold-water rehearsal if it fits the timeline.

### 5.7 Sketch of a 43-week plan (TEMPLATE, must be individualised)

```
wk  1– 2  P0  assessment, baselines, race choice
wk  3–10  P1  walk-run ladder (3×/wk) + 3–5 h/wk cross-training + strength 2–3×/wk (may finish wk 6 or extend to wk 14)
wk 11–18  P2  base 1  (recovery wk 14, 18)          — G1 must be met at entry, G2 at ≈ wk 21
wk 19–27  P3  base 2/build (recovery wk 22, 26)     — tune-up short OCR ≈ wk 24
wk 28–39  P4  specific (recovery wk 31, 35)         — 21 km OCR/long obstacle day ≈ wk 31–33; G3 at wk 33; longest day wk 37–38
wk 40–41  P5  taper                                  — G4 at wk 39
wk 42     race
wk 43–46  P6  recovery
```

---

## 6. Ability/capacity model (taxonomy for tagging and tracking)

Each session can carry 1–3 ability tags with a weight. Benchmarks are field tests repeated every 4–8 weeks. The thresholds marked "target" are **[Conv]** suggestions for an ultra-OCR finisher. They are not validated norms.

| Ability | Definition | Field indicators / benchmark tests (data source) |
|---|---|---|
| **Aerobic base** (endurance) | low-intensity sustainable capacity | Pace or grade-adjusted pace at fixed HR (e.g. 70 % HRR) on a standard flat route (H10 + GPS); weekly aerobic minutes |
| **Threshold** | sustainable hard effort | 30-min time trial avg HR/pace (covered by report 01); RPE-anchored |
| **VO2max** | aerobic ceiling | see §7 |
| **Durability / fatigue resistance** | maintaining output late in long efforts | Pa:HR decoupling in the 2nd vs 1st half of long runs (< 5 % as an "aerobically ready" convention, Friel **[Conv]**); pace or vertical rate at fixed HR in the last hour vs the first; HR drift; time-to-slowdown on long days (Maunder 2021; Jones 2024 "fourth dimension") |
| **Uphill / vertical capacity** | climbing power, hiking | Vertical metres/hour (VAM) on a standard climb at fixed HR or RPE; 1000 m-gain test time |
| **Descent resilience** (eccentric) | tolerance of downhill load | Descent metres/week tolerated without DOMS > 3/10 at 48 h; downhill pace at fixed HR; single-leg step-down reps |
| **Max strength** | 1RM-level force | Estimated 1RM squat/deadlift/pull-up (from logged sets; report on strength) |
| **Relative pulling strength** | climbing walls/ropes | Max strict pull-ups; weighted pull-up 3RM (% BW); rope climb (time/no legs) |
| **Grip strength & endurance** | rigs, hanging, carries | Dead hang time (target ≥ 90–120 s); hang time after a run interval (fatigued); hand dynamometer if available; towel hang |
| **Loaded carry capacity** | buckets/sandbags | Farmer's carry distance/time at ~50 % BW per hand total; sandbag/bucket carry 200 m with 20–30 kg on an incline |
| **Strength endurance** | repeated efforts | Burpees in 5 min; max push-ups; "OCR circuit" time |
| **Power / plyometrics / reactivity** | elastic and landing capacity | Countermovement jump (phone app/video **[Unverified accuracy]**); single-leg hop distance LSI; 10/5 repeated hop |
| **Tissue robustness** (injury-related) | capacity of the injured region | Single-leg heel raises (reps, LSI); single-leg hop count pain-free; site-specific rehab test |
| **Mobility** | range for crawls, climbs | Ankle knee-to-wall (cm); overhead reach / hip flexion screens |
| **Obstacle skill** | technique | Success rate per obstacle type on a self-logged checklist (rig, monkey bars, rope, spear, walls); burpee pace |
| **Environmental tolerance** | cold/heat/wet | Logged cold-water exposures (temp, minutes), long sessions in wet kit; subjective tolerance |
| **Fuelling / GI tolerance** | carbs per hour | g CHO/h achieved in long sessions without GI symptoms (target 60–90) |

---

## 7. VO2max tracking without a lab

### 7.1 Methods available with HR (H10) + GPS

| Method | Inputs | Error (SEE / agreement) | Suits stage |
|---|---|---|---|
| **Uth–Sørensen ratio** VO2max ≈ 15.3 × HRmax/HRrest | morning resting HR (H10), measured HRmax | SEE ≈ 4.7 ml·kg⁻¹·min⁻¹ (~8 %) with age-predicted HRmax in the original sample of trained men (Uth 2004 EJAP). Population factor varies (14.6 ± 2.6 in another trained group). Large individual error; resting HR is influenced by fatigue | P0+, passive. Weak as a single value, fine as a context indicator |
| **Rockport 1-mile walk** (Kline 1987) | walk time, end HR, age, sex, weight | r = 0.92, SEE 0.355 L·min⁻¹ in cross-validation (≈ 5 ml·kg⁻¹·min⁻¹ **[Unverified conversion]**); population-dependent | **P0–P1: ideal while not running**. Fit people may walk too slowly relative to their capacity, so expect underestimation **[Conv]** |
| **Åstrand–Ryhming cycle test** | steady-state HR at a known power (gym ergometer) | SEE typically ~10–15 % **[Unverified exact]** | P0–P1 if a calibrated ergometer is available |
| **Submaximal HR–speed regression** (Firstbeat-style) | HR and speed from many easy/steady runs on flat ground, plus HRmax | Firstbeat reports MAPE ~5 % under good conditions (vendor). Independent Garmin validations: MAPE ~5.7–7.9 % in small studies (2025 studies, n = 19–35) | P2+, continuous and passive. Needs flat GPS sections; invalid on trail, in heat, after illness, with fatigue |
| **Cooper 12-min run** | distance in 12 min | Meta-analysis: validity r_p ≈ 0.78 (Mayorga-Vega 2016); underestimates low and overestimates high values | P3+ only, once cleared for maximal running |
| **1.5-mile / 2.4 km run** | time | r_p ≈ 0.79 (Mayorga-Vega 2016) | P3+ |
| **Daniels VDOT from race results** | 5 km–HM race time | Performance-based; does not separate VO2max from economy | P3+ (time trials, races). Trail/OCR times are not valid inputs |

### 7.2 Recommendation by stage

- **P0–P1:** Rockport walk test (or Åstrand if an ergometer exists) at baseline and every 4–6 weeks. Uth ratio as background context. **No maximal tests**, since maximal HR testing involves near-maximal running.
- **P2:** begin the passive HR–speed estimate from qualifying flat easy runs, and show it only once ≥ N qualifying runs exist (e.g. ≥ 5 in 28 days).
- **P3+:** optional Cooper or 2.4 km TT when intensity is allowed (R4 passed). Use a 5–10 km race for VDOT if the user races on roads or track.
- **P4:** de-emphasise VO2max and track durability and vertical indicators instead.

### 7.3 Presenting the trend honestly

- Show a **band, not a point**: estimate ± SEE (e.g. "47 ± 5"). Use a smoothed 28-day trend line with confidence shading and label the method on every point. Do not mix methods in one line without marking them.
- Use **one decimal at most**, and say "estimated".
- Suppress estimates when data quality fails: GPS on trail or with heavy elevation, temperature extremes, HR artefacts, illness flag, or fewer than N qualifying samples.
- Emphasise **change** ("+2–3 over 3 months, likely real if > SEE") rather than absolute values.

### 7.4 More meaningful markers for ultra-OCR

- **Pace/VAM at fixed HR** (efficiency proxy, a running-economy and threshold composite).
- **Aerobic decoupling** and HR drift on long sessions (durability).
- **Late-session output vs early output** at the same HR (Maunder 2021; Jones 2024 resilience). A recent 2025 *Experimental Physiology* review defines durability as resilience to the deterioration of physiological variables during prolonged exercise.
- **Fractional utilisation proxy**: threshold HR or pace as a percentage of HRmax or vVO2max estimates (report 01).
- **Obstacle and grip fatigue indices**: dead hang after a 30-min run vs fresh.

---

## 8. Plan data-model implications

### 8.1 Entities

```
Goal
  id, title, type (event | capacity | process), priority (A/B/C)
  target_date, event_spec {distance_km, elevation_m, obstacle_count, cutoffs[], laps, water_temp, penalty_type}
  success_criteria[]  (e.g. finish < cut-off; dead hang ≥ 120 s)
  gates[] {name, latest_date | relative_to_target, criteria[] (evaluable predicates), on_fail_action: suggest_alternative}
  alternatives[] -> Goal (fallbacks), status (active | stretch | dropped | achieved)

Plan  (instance, versioned)
  goal_id, template_id+version, parameters (race_date, available_days, max_session_time, current_long_run, injury_profile_id)
  phases[] -> Phase
  constraints[] -> Constraint
  revisions[] (who/what changed, reason: user_edit | missed | illness | setback | gate_fail)

Phase
  kind (assessment | return_to_run | base | build | specific | peak | taper | race | recovery | custom)
  objectives[] (free text + ability emphasis weights)
  duration_range_weeks {min, nominal, max}
  entry_criteria[], exit_criteria[]   (predicates over metrics/benchmarks/pain logs)
  weekly_pattern (template week), progression_rules[]

Week
  index, type (load | recovery | taper | race | transition)
  targets {run_time, run_distance, aerobic_minutes, impact_minutes, vertical_up, vertical_down, strength_sessions, long_run, long_day}

PlannedSession
  date (or day slot), sport (run | hike | bike | elliptical | row | strength | obstacle_skill | mobility | rest | test)
  ability_tags[] {ability, weight}
  intent (easy | long | quality | recovery | test | rehab)
  structure: Step tree (FIT-like)
     Step {duration_type: time|distance|open|hr_below|hr_above|lap_button|reps,
           target_type: hr_zone|hr_range|pace|grade_pace|rpe|power|none,
           target_low, target_high, intensity_class, notes}
     Repeat {count, steps[]}
  strength block: exercises[] {exercise_id, sets, reps|time|distance, load (abs|%1RM|%BW|RPE/RIR), rest, tempo}
  test protocol ref (for benchmark sessions)
  flexibility: priority (key | normal | optional), movable_window_days

Constraint
  source (clinician | user | system_default), text, valid_from, valid_until, hard|soft
  type: max_run_min_session | max_run_min_week | no_consecutive_days | surface_allowed | no_hills | no_downhill
        | no_intensity | no_plyo | pain_rule_profile | weight_bearing_limit | custom_predicate

InjuryProfile
  class, site, side, onset/surgery date, diagnosed_by, imaging, history_count
  pain_rule {during_max, after_1h_max, next_morning_rule, week_trend_rule}
  rtr_ladder ref, current_stage, red_flags acknowledged

SymptomLog
  date, session_id?, site, pain_during, pain_after, next_morning, swelling, notes

ActualSession  (import from recorded HR/GPS + manual)
  links to PlannedSession (0..1), compliance metrics (duration/distance/zone time vs target), RPE, symptoms

Benchmark / TestResult
  ability, protocol id + version, value, unit, conditions, uncertainty (SEE)
```

### 8.2 Engine behaviour

- **Template instantiation**: templates are parameterised. Phase durations are scheduled backwards from the target date, and P1 is a variable-length criteria loop. Instantiating a template gives a **copy** (plan instance) that keeps a reference to the template version. The user can edit sessions, weeks or phase rules in the copy without changing the template. "Save as template" creates a new template version.
- **Guardrail evaluation** runs on both the plan (before it is generated or edited) and actual data (after import): R1–R13 and constraints. The result is a warning or block with an explanation and citation.
- **Re-planning rules [Conv]**:
  - Missed easy session: drop it, don't make it up. Missed key session: move it within the window if that does not break the recovery or spike rules, otherwise drop it.
  - 1 week missed: repeat the previous week at ~80–90 %.
  - Illness ≤ 1 week: resume at reduced volume with no intensity for a few days. Illness or interruption ≥ 2 weeks: step back 1 or more weeks per 1–2 weeks missed and recompute R1 from **actual** 30-day history. Because R1 uses actual data, re-planning is automatically conservative after any break.
  - Pain-rule breach: auto-regress the RTR stage or reduce run volume, and ask about red flags.
  - Gate fail: propose (a) extending the phase and compressing the later phases within their min durations, or (b) switching to an alternative goal. The user chooses.
- **Plan vs actual**: weekly compliance (time, impact minutes, vertical, strength), ability-tag totals per phase vs objectives, and benchmark trend vs gate thresholds.
- **Export**: structured workouts are modelled like Garmin **FIT workout** steps (duration type + target type + repeats), so a later export or watch-free display is straightforward.

### 8.3 How established tools structure plans (for orientation)

These descriptions come from product knowledge and documentation as I know it, and are **[Unverified in detail]** for current versions.

- **TrainingPeaks**: Annual Training Plan with Friel-style periods (Prep, Base 1–3, Build 1–2, Peak, Race, Transition) and A/B/C races. Training plans are templates applied by start or end date. Structured workouts are built from warm-up/active/recovery/cool-down steps with repeats, with targets as % of threshold HR/pace/power. Metrics are CTL/ATL/TSB.
- **intervals.icu**: calendar plus "plans" and workout library folders applied to dates. A plain-text workout syntax (e.g. `- 10m Z2 HR`, `3x` blocks). Fitness/fatigue charts. Strong plan-vs-actual compliance colouring.
- **Final Surge**: coach-built plans with a workout builder, applied to dates, with a calendar and structured workout export to devices.
- **Runna**: generates personalised pace-based plans from goal, race date and current ability. Plans adapt to missed workouts and changed availability. Strength add-ons exist.
- **Garmin Coach / adaptive plans**: race-date-driven plans (coach personas). Daily suggested workouts adapt to recent load, HRV status and sleep. Workouts are FIT structured steps.

Lessons for this app: (1) phases plus A/B/C goals (TrainingPeaks), (2) a text-based workout syntax for fast editing (intervals.icu), (3) adaptive re-planning from actual data (Runna/Garmin). What none of them do well, and what this app needs, is **criteria-gated phases, clinician constraints, pain-rule logic, mixed strength + endurance + obstacle-skill sessions, and fallback goals**.

---

## 9. Unverified or weakly supported claims (summary)

- Exact Silbernagel thresholds (≤ 5/10 during, settles by next morning) were confirmed only from secondary descriptions.
- Rockport SEE in ml·kg⁻¹·min⁻¹ (≈ 5) and Åstrand SEE (~10–15 %) are from memory; the confirmed figure is SEE 0.355 L/min.
- Eyestone 1993 deep-water running results are from memory. The 2026 cycling-vs-running meta-analysis was seen only via a secondary summary, including the "up to 50 % replaceable" figure.
- Heel-raise norm (~25 reps) and hop/LSI thresholds for RTR are conventions, not validated cut-offs.
- Milewski 2014 sleep finding is from memory and concerns adolescents.
- Current event details (Tough Mudder EU formats, smaller German OCRs, Spartan cut-offs and penalty rules for a given 2027 event) must be checked in the specific Athlete Guide.
- All phase durations, long-run ladders, vertical targets, deload frequency and benchmark targets are coaching convention.
- Feasibility percentages/categories are judgement. There is no direct evidence for "zero to 60 km OCR after injury".
- Competitor tool structures are described from general product knowledge.

---

## Sources

Return-to-run / injury
- Warden SJ, Edwards WB, Willy RW (2021). Optimal load for managing low-risk tibial and metatarsal bone stress injuries in runners. *JOSPT*. PubMed 33962529 – https://pubmed.ncbi.nlm.nih.gov/33962529/
- Graded return-to-run program for BSI, adapted from Warden et al. 2016 (BJSM blog table) – https://blogs.bmj.com/bjsm/files/2019/05/Table-D-Graded-Return-to-Run-Program-for-Bone-Stress-Injury-adapted-from-Warden-et-al-2016.pdf
- Return to running after tibial BSI: scoping review (2024). *Sports Med*. doi:10.1007/s40279-024-02051-y – https://link.springer.com/article/10.1007/s40279-024-02051-y
- Rambaud AJM, Ardern CL, Thoreux P, Regnaux JP, Edouard P (2018). Criteria for return to running after ACL reconstruction: a scoping review. *BJSM* 52:1437–1444. doi:10.1136/bjsports-2017-098602 – https://pubmed.ncbi.nlm.nih.gov/29720478/
- Hickey JT et al. (2017). Criteria for progressing rehabilitation and determining return-to-play clearance following hamstring strain injury: a systematic review. *Sports Med*. doi:10.1007/s40279-016-0667-x – https://mural.maynoothuniversity.ie/id/eprint/19701/1/s40279-016-0667-x.pdf
- London International Hamstring Consensus & Delphi, part 3 (2023). *BJSM*. PubMed 36650032 – https://pubmed.ncbi.nlm.nih.gov/36650032/
- Silbernagel KG et al. (2007). Continued sports activity, using a pain-monitoring model, during rehabilitation in patients with Achilles tendinopathy. *Am J Sports Med* 35:897–906. Clinical commentary (JOSPT 2020): https://pmc.ncbi.nlm.nih.gov/articles/PMC7249277
- Mountjoy M et al. (2023). IOC consensus statement on REDs. *BJSM* 57:1073–1097 – https://pubmed.ncbi.nlm.nih.gov/37752011/ ; Stellingwerff T et al. (2023) REDs CAT2. *BJSM* 57:1109–1121.

Load, risk factors, prevention
- Frandsen JSB, Hulme A, Parner ET, et al. (2025). How much running is too much? Identifying high-risk running sessions in a 5200-person cohort study. *BJSM* 59:1203–1210 – https://pmc.ncbi.nlm.nih.gov/articles/PMC12421110 ; authors' blog: https://blogs.bmj.com/bjsm/?p=11751
- Buist I et al. (2008). No effect of a graded training program on the number of running-related injuries in novice runners: RCT. *Am J Sports Med* 36:33–39. doi:10.1177/0363546507307505 – https://research.rug.nl/en/publications/no-effect-of-a-graded-training-program-on-the-number-of-running-r/
- Nielsen RO et al. (2014). Excessive progression in weekly running distance and risk of running-related injuries: an association which varies according to type of injury. *JOSPT*. doi:10.2519/jospt.2014.5164 – https://vbn.aau.dk/da/publications/excessive-progression-in-weekly-running-distance-and-risk-of-runn
- Impellizzeri FM et al. (2020). Acute:chronic workload ratio: conceptual issues and fundamental pitfalls. *IJSPP*; Impellizzeri et al. (2021) Time to dismiss the ACWR. *Sports Med*. Editorial overview: https://pmc.ncbi.nlm.nih.gov/articles/PMC8138569
- Saragiotto BT et al. (2014). What are the main risk factors for running-related injuries? *Sports Med* – https://pubmed.ncbi.nlm.nih.gov/24809248/
- van der Worp MP et al. (2015). Injuries in runners; a systematic review on risk factors and sex differences. *PLoS One* – https://pmc.ncbi.nlm.nih.gov/articles/PMC4338213
- van Poppel D et al. (2021). Risk factors for overuse injuries in short- and long-distance running: systematic review. *J Sport Health Sci* – https://pmc.ncbi.nlm.nih.gov/articles/PMC7856562/
- Lauersen JB, Bertelsen DM, Andersen LB (2014). The effectiveness of exercise interventions to prevent sports injuries. *BJSM* – https://pubmed.ncbi.nlm.nih.gov/24100287/
- Lauersen JB, Andersen TE, Andersen LB (2018). Strength training as superior, dose-dependent and safe prevention of acute and overuse sports injuries. *BJSM* 52:1557 – https://pubmed.ncbi.nlm.nih.gov/30131332/
- Blagrove RC, Howatson G, Hayes PR (2018). Effects of strength training on the physiological determinants of middle- and long-distance running performance. *Sports Med* 48:1117–1149 – https://link.springer.com/article/10.1007/s40279-017-0835-7
- Strength training and running economy at different speeds: meta-analysis (2024). *Sports Med*. doi:10.1007/s40279-023-01978-y – https://pmc.ncbi.nlm.nih.gov/articles/PMC11052887
- Schumann M et al. (2022). Compatibility of concurrent aerobic and strength training for skeletal muscle size and function: an updated systematic review and meta-analysis. *Sports Med* 52:601–612 – https://pubmed.ncbi.nlm.nih.gov/34757594/
- Malisoux L et al. (2015). Can parallel use of different running shoes decrease running-related injury risk? *Scand J Med Sci Sports* 25:110–115 – https://pubmed.ncbi.nlm.nih.gov/24286345/
- Heiderscheit BC et al. (2011). Effects of step rate manipulation on joint mechanics during running. *Med Sci Sports Exerc* 43:296–302 (cited from knowledge).
- Bertelsen ML et al. (2017). A framework for the etiology of running-related injuries. *Scand J Med Sci Sports* (cited from knowledge).

Endurance, taper, cross-training, durability
- Bosquet L et al. (2007). Effects of tapering on performance: a meta-analysis. *Med Sci Sports Exerc* 39:1358–1365 – https://pubmed.ncbi.nlm.nih.gov/17762369/
- Tapering in endurance athletes: systematic review and meta-analysis (2023) – https://pmc.ncbi.nlm.nih.gov/articles/PMC10171681/
- Tanaka H (1994). Effects of cross-training: transfer of training effects on VO2max between cycling, running and swimming. *Sports Med* – https://pubmed.ncbi.nlm.nih.gov/7871294/
- Cross-training between cycling and running in untrained females (1997) – https://pubmed.ncbi.nlm.nih.gov/9062047/
- Maunder E et al. (2021). The importance of "durability" in the physiological profiling of endurance athletes. *Sports Med* 51:1619–1628.
- Jones AM (2024). The fourth dimension: physiological resilience as an independent determinant of endurance exercise performance. *J Physiol* 602:4113–4128 – https://pubmed.ncbi.nlm.nih.gov/37606604/
- Hunter B, Maunder E, Jones AM et al. (2025). Durability as an index of endurance exercise performance: methodological considerations. *Exp Physiol* – https://openrepository.aut.ac.nz/items/e4ed557d-8c56-44ba-9eac-520fc0ae1aae

VO2max estimation
- Uth N et al. (2004). Estimation of VO2max from the ratio between HRmax and HRrest – the Heart Rate Ratio Method. *Eur J Appl Physiol* 91:111–115 – https://link.springer.com/doi/10.1007/s00421-003-0988-y
- Kline GM et al. (1987). Estimation of VO2max from a one-mile track walk, gender, age, and body weight. *Med Sci Sports Exerc* 19:253–259 – https://pubmed.ncbi.nlm.nih.gov/3600239/
- Mayorga-Vega D et al. (2016). Criterion-related validity of distance- and time-based walk/run field tests for estimating cardiorespiratory fitness: a systematic review and meta-analysis. *J Sports Sci Med* – https://pmc.ncbi.nlm.nih.gov/articles/PMC4795745
- Validation of Cooper's 12-minute run and multistage shuttle run (2010) – https://pubmed.ncbi.nlm.nih.gov/20647946/
- Validation of wearable VO2max (Garmin fēnix 6) (2025, Sensors) – https://pubmed.ncbi.nlm.nih.gov/39797066/
- Garmin Forerunner 245 VO2max validity in trained athletes (2025). *Eur J Appl Physiol* – https://link.springer.com/article/10.1007/s00421-025-05923-x

Obstacle course racing
- Physiological response and injury-risk-relevant biomechanics in endurance OCR (2024). *Applied Sciences* 14(20):9604 – https://www.mdpi.com/2076-3417/14/20/9604
- Physiological demands of extreme obstacle course racing: a case study (2019). *IJERPH* 16(16):2879 – https://www.ncbi.nlm.nih.gov/pmc/articles/PMC6720877/
- Spartan Ultra format (50 km, 60 obstacles; finish 7–10 h) – https://dk.spartan.com/da/race/ultra ; Zell am See–Kaprun 2026 – https://it.spartan.com/en/races/zell-am-see-kaprun26 ; Ultra cut-offs examples – https://spartanromania.zendesk.com/hc/en-us/articles/360060240773-Spartan-Ultra , https://spartanjapan.zendesk.com/hc/en-us/articles/360060073133-What-Is-A-Spartan-Ultra ; rulebook/penalties – https://spartannetherlands.zendesk.com/hc/en-us/articles/360060091533-Rulebook-And-Penalties , https://shop.spartan.com/blogs/unbreakable-race-stories/2023-spartan-race-rulebook
- Strong Viking Ultra Viking (60 km, 135+ obstacles, 10 h, 4 stages) – https://trainerday.com/events/nl/strong-viking-ultra-viking-amsterdam-2026 ; https://www.mudrunguide.com/link/strong-viking
- Getting Tough – The Race (Rudolstadt) – https://www.runnersworld.de/laufkalender/gettingtough-rudolstadt/ ; https://www.bundeswehr.de/de/organisation/heer/aktuelles/top-five-erfolgreich-bei-europas-haertestem-hindernislauf-165398

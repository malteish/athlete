# 06 — UI/UX Research and Design Direction

Status: research input for the first specification. Date: 2026-12-08.
Scope: UI/UX only. Physiology, BLE and tech stack are covered in other strands.
Target: single user, Pixel 8 Pro (6.7" LTPO OLED, 120 Hz), GrapheneOS, Polar H10, phone GPS, German + English UI, Jetpack Compose.

Confidence markers used in this document:
- **[verified]**: checked against a source listed at the end during this research.
- **[practice]**: widely established design practice / personal synthesis; no single source.
- **[unverified]**: plausible but not confirmed; check before relying on it.

---

## 0. TL;DR — the design thesis

1. **One training log, three lenses.** Every activity (lift, run, ride, test, morning measurement) is a *Session* in one timeline with one load model. Strength, endurance and recovery are lenses over the same data, not three apps.
2. **"Today" decides, "Train" executes, "Insights" explains, "Plan" looks ahead.** Four primary destinations plus a profile/settings entry; nothing else in the bottom bar.
3. **Live screens are a separate design system.** In-workout screens use huge tabular numerals, pure-black background, 64–96 dp targets, no small text, no modals, swipe/hold interactions with haptic confirmation. They are designed for a sweaty, moving, sun-lit, one-handed user.
4. **Numbers with their uncertainty.** Every derived metric shows its value, its personal normal range, its data quality and an evidence-level badge one tap away. No single opaque "readiness score" without the inputs visible.
5. **Calm, not gamified.** No streaks, no badges, no social feed. Plans flex; a missed day is a data point, not a failure (Gentler Streak model).
6. **Local-only is a feature you can see.** Backup/export status lives on the Profile screen and in the first-run flow, not buried in settings.

---

## 1. Benchmark: best apps per domain

### 1.1 Strength logging

| App | Adopt | Avoid |
|---|---|---|
| **Hevy** | Previous set values carried into the new set so a set is effectively one tap to confirm [verified, Hevy's own comparison page]; weight/reps/RPE in one row; inline "previous" column; auto rest timer; routine folders; superset grouping by colour bar. | Social feed on home; upsell surfaces; charts behind paywall. |
| **Strong** | Reviewers consistently rate its in-session polish highest: rest timer, plate calculator, 1RM history are "more refined" [verified, repreturn.com review]; set types (warm-up W, drop D, failure F) toggled by tapping the set number; very dense but legible table. | Dated look; RPE extra tap; limited analysis. |
| **Fitbod** | Muscle-recovery body map as a *glanceable* summary of what's fresh. | Algorithmic workouts that hide the rationale; heavy onboarding quiz. |
| **MacroFactor Workouts** | Setting for "reps-first vs weight-first" progression adjustments; live activities in beta [verified, MacroFactor April 2026 notes]; explicit RIR. | Users report clumsy dashboard and overwhelming equipment lists [verified, Play Store reviews, anecdotal]. |
| **Boostcamp** | Program library with week/day structure and auto-progression shown as "this week's target: 3×5 @ 102.5 kg". | Community/program marketplace clutter. |
| **LiftLog** (open source, AGPL, React Native) [verified] | Minimal, fast session flow; proof that an OSS logger can look modern. | Limited analysis. |

Extracted patterns:
- **Prefill everything** from the last time this exercise was done in this routine slot (weight, reps, RIR). Confirming the set = one tap. Changing it = one stepper tap.
- **Show "last time" and "target" in the row**, not on a separate screen.
- **Set-number chip doubles as set-type toggle** (Strong pattern).
- **Rest timer starts automatically** on set completion, is visible in-app as a bar and outside the app as a Live Update.

### 1.2 Endurance recording

| App | Adopt | Avoid |
|---|---|---|
| **Strava** (2025 Record redesign) | Map and live stats on one screen with a draggable sheet [verified, BikeRadar/advnture]; big start button; sensor pairing from the record screen. | Frequent layout churn angering users [verified, Strava community thread]; social-first IA. |
| **Garmin Connect / Garmin devices** | Configurable data pages (1–6 fields), zone colour gauges, lap key, auto-lap, alerts. | Connect app's IA is a maze of cards; settings sprawl. |
| **Polar Flow / Polar Beat** | Zone-coloured HR gauge; "Training Benefit" one-liner after session; H10 integration. | Beat was neglected; Flow's web vs app inconsistencies. |
| **WorkOutDoors** (Apple Watch) | Extreme configurability (600–800+ fields), vector maps with contours, breadcrumb, GPX route overlay, one-time purchase [verified, App Store]. | Configuration complexity: power users love it, nobody else finds the editor. Lesson: ship great defaults, hide the editor one level deep. |
| **Komoot** | Route planning with elevation profile and surface type strips; clear navigation cues. | Region-pack paywall clutter. |
| **OpenTracks** (OSS) | Privacy-first, no account, simple. | Looks dated; little visual hierarchy — the "old and ugly" baseline to beat. |

Patterns: pages swipeable horizontally (data → map → laps → zones); a *default* page that needs no configuration; zone colour as background tint of the HR field; explicit sensor status pill.

### 1.3 Analysis

| App | Strength | Lesson for us |
|---|---|---|
| **intervals.icu** | Fitness/Fatigue/Form chart with form zones, renamed from the trademarked CTL/ATL/TSB terms [verified]; fully configurable activity charts; huge depth. | Static form-zone bands were reported to not scale for low-volume athletes; developer added a %-based option [verified, forum]. → Use *relative* form (TSB/CTL %) and personal bands. Depth is good; the dense, web-first layout is not phone-shaped. |
| **Runalyze** | Many scientific metrics (VO2max estimate, marathon shape, TRIMP). | Tables of numbers without hierarchy. |
| **TrainingPeaks** | PMC chart, plan-vs-actual compliance colouring of calendar items (green/yellow/red). | Compliance colouring can become guilt; offer neutral palette. |
| **Golden Cheetah** | Everything is possible. | Desktop toolbox UI; no defaults. |

**How to get depth without clutter:** (1) every screen has a *headline answer* (one sentence + one number) above the chart; (2) charts start at a sensible default range with one metric pair, with "Add series" and "Compare" behind a chip row; (3) all raw tables exist but live one tap deeper ("Show data"); (4) a "Lab" section for custom charts keeps power features out of the main flow.

### 1.4 HRV / recovery

| App | Pattern | Notes |
|---|---|---|
| **HRV4Training** | Daily value vs **personal normal range** (built from the past ~60 days) plus a 7-day baseline; coefficient of variation as trend context [verified, Altini Substack]. Advice in plain language, deliberately conservative. | Gold standard for honest communication. The chart is the model for ours (§4). Visual design is dated. |
| **Elite HRV** | Coloured readiness gauge 1–10; guided measurement with breathing option. | Proprietary score scaling obscures RMSSD. |
| **Kubios HRV app** | Readiness from validated pre-processing with a *measurement quality indication* [verified, Kubios Team guide]; scientific credibility. | Explicit quality is the key pattern. |
| **Whoop** | Green/yellow/red recovery bands (67–100 / 34–66 / 0–33) [verified]. | Opaque formula; one study found the composite recovery score not consistently associated with perceived recovery even when its HRV was [verified, secondary source]. Do not build a black-box score. |
| **Oura** | Readiness with *contributors* listed underneath, each with a bar; "Pay attention" label instead of red alarms; ~2 weeks to learn baselines [verified, Oura support]. Readiness was reorganised in Dec 2026 into Recovery/Sleep/Body Balance groups [verified, gadgetsandwearables]. | Contributors list is the pattern to copy; soft language too. Score instability over versions shows the risk of composite scores. |
| **Athlytic / Bevel** | Recovery/strain rings; Bevel praised for prettier UI, Athlytic for more data [verified, user reviews]. | Users asked Bevel for HRV and HR graphs [verified] — pretty summaries without underlying charts frustrate data-literate users. Our user is data-literate. |
| **Gentler Streak** | "Activity Path": a band with a trend line based on a TSB-like model; above = overreaching, below = room; sick/injured/break modes; no streak punishment [verified]. | The best model for non-guilt planning and for showing load as "within your range". |

**Readiness communication rules derived:**
1. Show **inputs before the verdict**: RMSSD (ln), resting HR, sleep, subjective feel, each vs. its own normal range.
2. The verdict is a **sentence, not a grade**: "HRV is within your normal range; resting HR slightly elevated. Train as planned, keep intensity in check if you feel off."
3. Express uncertainty: "Based on 9 of 14 baseline days" / "Measurement quality: fair (3.1 % artefacts)".
4. Use **neutral → caution** colours, never alarm red for physiology unless data quality is broken.

### 1.5 All-in-one attempts and why they fail

Observed failure modes (Garmin Connect, Samsung Health, Google Fit, Polar Flow, MacroFactor Workouts, Bevel) [practice + review evidence above]:
- **Glued modules**: each domain has its own home, charts and vocabulary; load from lifting doesn't affect endurance readiness.
- **Card soup home screen**: 15 equally weighted cards; nothing answers "what should I do today?"
- **Lowest-common-denominator live screens**: endurance recording is good, strength logging is a form (or vice versa).
- **Settings sprawl**: every feature adds a toggle.
- **Monetisation drift**: coach upsells, premium badges, feeds.

Countermeasure: one Session model, one load model (e.g. session-RPE × duration for lifting + TRIMP/HR-based for endurance → one daily load series), one Today page that synthesises, and strictly separated live screens per modality.

---

## 2. Information architecture

### 2.1 Primary navigation (bottom navigation bar; navigation rail in landscape)

```
[ Today ]   [ Train ]   [ Insights ]   [ Plan ]        (avatar top-right on Today → You)
```

| Destination | Job | Content |
|---|---|---|
| **Today** (Heute) | "What's my state and what's next?" | Morning check-in card, readiness inputs, today's planned session with Start button, load band, last session summary, open goal nudge (one). |
| **Train** (Training) | "Start / execute." | Quick-start tiles: Strength (routine list), Endurance (sport picker), Test & Measure (HRV, HRmax, ramp, etc.), Free session. Recent routines. Routine/exercise library. |
| **Insights** (Analyse) | "What happened, what's the trend?" | Top tab row: **Timeline** (all sessions, calendar heatmap), **Body** (HRV, RHR, sleep), **Endurance** (load, zones, pace/power), **Strength** (e1RM, volume per muscle), **Records/Tests**. Each with Learn links. |
| **Plan** (Plan) | "What's coming, how am I tracking toward goals?" | Week strip/calendar, goals, programmes (strength blocks, endurance phases), scheduled tests. |
| **You** (Profil) — avatar, not a tab | Identity and system. | Profile & zones, sensors, data & backup (with status), import/export, units/language, Learn library/glossary, about/privacy. |

Justification:
- Four tabs fits Material guidance (3–5 destinations) and thumb reach on a 6.7" phone [practice].
- Verb/intent-based tabs (decide, do, understand, anticipate) instead of domain-based tabs (Strength / Running / Recovery) is what prevents the "three apps glued together" effect. Domains appear *inside* Insights and Train as filters.
- Profile behind the avatar keeps the bar for daily-use destinations; but **backup status is surfaced on Today** when stale (see §6).

### 2.2 Where things live

| Thing | Home | Also reachable from |
|---|---|---|
| Guided tests (HRmax, DFA-α1 ramp, threshold, morning HRV) | Train → Test & Measure | Today (morning check-in card), Plan (scheduled tests), Insights → Records/Tests (history + "Retest") |
| Goals | Plan → Goals | Today (one goal card), Insights (goal line on relevant chart) |
| Learning content | Contextual "ⓘ" on every metric → bottom sheet; full library in You → Learn | Insights section headers |
| Sensors | You → Sensors | Status pill on every live screen; Today shows pairing prompt only if never paired |
| Import/Export/Backup | You → Data | Today banner if backup stale; post-session share sheet (FIT/GPX/TCX/CSV) |
| Zones & thresholds | You → Profile → Zones | Result screen of each test ("Apply to zones?") |

### 2.3 Coherence mechanisms
- **One Session object** with type (strength/endurance/test/measurement/mobility), RPE, duration, load, HR data if present. The Polar H10 can be worn during lifting and contributes HR load and time-in-zone to strength sessions too.
- **One daily load series and one "load band"** (Gentler-Streak-like) on Today, fed by all modalities.
- **Shared visual vocabulary**: every session card has the same anatomy (icon + type colour, title, 3 key numbers, load chip); every metric uses the same "value / range / quality" anatomy.
- **Cross-links**: an HRV dip shows markers for the hard sessions of the previous 48 h; a strength session's card shows that day's readiness.

### 2.4 Today dashboard

```
┌──────────────────────────────────────────┐
│ Tue 8 Dec                         (avatar)│
│                                           │
│ ┌ Morning check-in ───────────────────┐  │  ← before measurement: big "Measure (3 min)" button
│ │ HRV  62 ms  ▲ within range           │  │    after: inputs vs ranges, one-sentence verdict
│ │ RHR  48 bpm ● +3 vs normal           │  │
│ │ Sleep 7:12  ● regular                │  │
│ │ Feel 😐 3/5                           │  │
│ │ "Normal. Train as planned."     ⓘ    │  │
│ └─────────────────────────────────────┘  │
│                                           │
│ ┌ Today's plan ───────────────────────┐  │
│ │ Lower body A · ~55 min               │  │
│ │ Squat 4×5 @ 105 kg (last 102.5)      │  │
│ │ [ Start ]          [ Swap / Skip ]   │  │
│ └─────────────────────────────────────┘  │
│                                           │
│ Load (7 d)  ▁▃▅▂▆▃░  within your band  ⓘ │
│                                           │
│ Last: Easy run 8.2 km · 46:10 · Z2 86 %   │
│ Goal: Sub-45 10 km — 6 weeks left  ───●── │
└──────────────────────────────────────────┘
```
Rules: max 5 cards; order is fixed and time-aware (morning: check-in first; after a session: summary first; evening: tomorrow preview). No customisable card soup in v1 (allow hiding cards).

---

## 3. Live workout screens

### 3.1 Strength — live logging

**Layout (portrait, one-handed):**
```
┌──────────────────────────────────────────┐
│ ← Lower body A        23:41   ♥ 112  (H10)│  ← elapsed, live HR pill (optional)
├──────────────────────────────────────────┤
│ BACK SQUAT                    ⋮  ⓘ  📈    │
│ Last: 4×5 @ 102.5 · e1RM 118             │
│ Target: 4×5 @ 105 · RIR 2                │
│                                           │
│  SET  PREV       KG        REPS  RIR      │
│  W    60×5       60        5     –    ✓   │  ← done rows collapse to muted text
│  1    102.5×5   [105]     [5]   [2]   ✓   │
│  2    102.5×5   [105]     [5]   [ ]   ◯   │  ← active row: highlighted, 72 dp tall
│  3    102.5×5    105       5             │
│  + Add set                                │
├──────────────────────────────────────────┤
│  REST  1:47 / 3:00   [-15] [+15] [Skip]   │  ← sticky rest bar, progress fill
├──────────────────────────────────────────┤
│        [    ✓  COMPLETE SET  2    ]       │  ← 72–88 dp bottom button, thumb zone
└──────────────────────────────────────────┘
```

Key decisions:
- **Completion is a big bottom button** (thumb zone) *and* the row checkmark. Swipe-right on a row also completes; swipe-left deletes with undo snackbar. Large button beats swipe for sweaty hands; swipe is for power users.
- **Editing values**: tap a value → bottom sheet with **large steppers** (±2.5 / ±5 kg, ±1 rep) plus a **numeric keypad** with the most recent value preselected; long-press stepper for auto-repeat. Avoid the system keyboard (it covers the table and has small keys). Swipe up/down on the value as a scrub gesture is a later nicety.
- **Plate calculator**: in the weight sheet, a visual barbell showing plates per side for the entered weight, using the user's available plates; also "nearest loadable weight" snapping.
- **Prefill**: from same exercise in same routine slot, else last occurrence of the exercise; apply programme progression (e.g. +2.5 kg if all reps hit at RIR ≥ 2) and show it as "Target" with the reason ("+2.5 kg: last session all sets ≥ RIR 2").
- **Rest timer**: starts on completion, default per exercise; shows as sticky bar; ongoing notification promoted to a **Live Update** (see §3.4) with countdown and "+15 s / Skip" actions; haptic + optional sound at 10 s and 0 s; screen stays on during active session (user toggle).
- **Supersets/circuits**: grouped exercises share a coloured left rail; completing a set auto-advances focus to the next exercise in the group; rest timer only after the last exercise of a round.
- **Reorder**: long-press drag handle on exercise header; in a compact "Overview" mode (collapse all to one line each) reordering is easier.
- **Focus mode**: optional single-exercise pager (one exercise per page, huge numerals) for users who hate tables. Keep the table as default — it shows all sets at once.
- **After the fact**: any finished session reopens in the same editor (not a different form); edits are marked "edited" with timestamp; add a session retroactively with date/time picker.
- **Previous performance** button (📈) opens a bottom sheet with last 5 sessions and e1RM sparkline — never a full-screen navigation mid-workout.
- **Finish flow**: summary (volume, PRs, duration, avg HR if H10), session RPE slider (needed for load), notes, then save. No share-to-social prompt.

### 3.2 Endurance — live recording

**Pages (horizontal pager, page dots at top):**
1. **Main data** (default, 4–6 fields)
2. **Map** (with 2-field overlay strip)
3. **Laps/intervals** (current lap big, previous laps list)
4. **Zones** (time-in-zone bars live)
5. *(Workout step page when following a structured session or test)*

```
┌──────────────────────────────────────────┐
│ ● GPS ok   ♥ H10 ok 🔋   ●○○○     12:04   │  ← status row: small but colour-coded
├──────────────────────────────────────────┤
│              HEART RATE                   │
│                 152                       │  ← 120–160 sp tabular, field bg tinted Z3
│   ▁▁▂▂▃▃▃▄▄▄ Z3 ████████░░  (zone bar)    │
├────────────────────┬─────────────────────┤
│  PACE  /km         │  DISTANCE km        │
│     5:12           │     7.84            │
├────────────────────┼─────────────────────┤
│  TIME              │  LAP PACE           │
│   41:22            │     5:08            │
├──────────────────────────────────────────┤
│  [ LAP ]          [ ❚❚ hold to pause ]    │
└──────────────────────────────────────────┘
```

Rules:
- **Field typography**: value 64–160 sp, label 12–14 sp caps, unit small next to label not value. Tabular figures so values don't jitter.
- **Zone colour**: HR field background tinted with zone colour (low alpha on black) plus the zone number "Z3" in text — never colour alone.
- **Configurable pages**: editor reachable from pre-start screen (not mid-run); per sport profile; templates "Easy", "Intervals", "Race", "Ride". Great defaults first (WorkOutDoors lesson).
- **Accidental-touch protection**: auto screen lock (touch lock) after start; unlock by long-press or swipe on a lock knob; hardware volume keys can mark a lap (optional). Pause/stop require **hold-to-confirm** (600–800 ms with progress ring + haptic). Stop → pause first → "Finish" or "Resume"; finish is never one tap.
- **Auto-pause**: optional per sport (default on for cycling, off for running), with speed threshold; big "AUTO-PAUSED" overlay and a haptic pattern distinct from manual pause.
- **Audio/haptic cues**: TTS (de/en) for km/mile splits, lap summaries, interval step changes, zone exits ("Heart rate above zone 2"), with hysteresis (e.g. must be out of zone >15 s, then cooldown 60 s) to avoid nagging; audio ducking of music. Haptic patterns: one short = split, two short = interval start, long = zone alert. Everything configurable in a single "Cues" sheet.
- **Pre-start screen**: sport, page template, route (GPX), sensor pills that must show "connected" or "searching"; GPS accuracy indicator; Start enabled even without GPS fix (with warning) — never block.
- **Map page**: dark vector map, breadcrumb, route overlay, follow mode, north-up/heading toggle; minimal controls; offline maps are a tech-strand decision [practice].
- **Strap disconnect**: status pill turns amber "H10 reconnecting…" + one haptic + TTS "Heart-rate sensor lost"; HR field shows "––" with last value small and greyed (never freeze last value as if live); automatic reconnect attempts; recorded data gets a gap (not interpolated) and the session summary flags "HR gap 2:13 (reconnected)". If reconnection fails for > N min, a passive banner offers "Continue without HR".
- **Signal quality**: H10 contact flag and RR artefact rate shown as dot (green/amber/grey) in the status row; tap for details.

### 3.3 Guided tests and measurements

Common anatomy (stepper protocol):
```
Step 2 of 4 · Morning HRV
┌──────────────────────────────────────────┐
│  Lie still. Breathe naturally.           │
│                                           │
│            ◯  (pacer ring, optional)      │  ← expands/contracts at e.g. 6/min if paced
│           2:14 remaining                  │
│                                           │
│  ♥ 52 bpm   RR quality ●●●●○ good         │
│  ▁▂▁▂▁▂▁▂▁ live tachogram (thin)          │
│                                           │
│  [ Cancel ]                               │
└──────────────────────────────────────────┘
```
- **Pre-check step**: strap moistened? sensor connected? body position chosen (supine/seated/standing, saved as default)? Do not start the timer until signal stable for ~10 s.
- **Countdown with stabilisation**: first 30–60 s shown as "settling" (greyed), then measurement window.
- **Live signal quality**: artefact counter + quality dots; if artefacts exceed a threshold the UI says so *during* the measurement and offers "restart" — Kubios' quality indication and HRV4Training's "signal quality not optimal" are the reference.
- **Breathing pacer** (optional; note paced breathing changes HRV, so default should be natural breathing for daily trend consistency [practice — physiology strand to confirm]). Pacer uses a morphing shape + gentle haptic on inhale start; screen can go dark with only the ring for minimal light.
- **Subjective questions** after: 3–4 quick chips (sleep quality, soreness, motivation, sickness) — one screen, large chips, skippable.
- **Ramp/threshold tests (e.g. DFA-α1 ramp, HRmax)**: stage pager with *current stage target* in huge type ("Stage 4 · 10.5 km/h · 2:41 left"), next stage preview, TTS + haptic 10 s before stage change, live DFA-α1 trace with the 0.75 / 0.5 reference lines, an always-visible "STOP TEST" hold button, safety notes before start (HRmax test: health disclaimer and stop criteria).
- **Result screen**: big result with confidence ("VT1 ≈ 142 bpm, ±4 bpm, artefacts 1.2 %"), the chart that produced it, what it means, and a single primary action "Update my zones" showing a diff of old vs new zones. Then a "How sure is this?" expandable.

### 3.4 Android platform capabilities (state late 2026)

- **Android 17** went stable on Pixels on 16 June 2026 [verified, 9to5Google/GSMArena]; GrapheneOS tracks AOSP closely, so assume Android 17 on the Pixel 8 Pro [practice; exact GrapheneOS version unverified].
- **Live Updates** (Android 16+, API 36): promoted ongoing notifications shown at top of the shade, on the lock screen and as a **status-bar chip**. Requirements: `POST_PROMOTED_NOTIFICATIONS` manifest permission, `requestPromotedOngoing(true)`, ongoing flag, content title, a supported style (standard, BigText, Call, Progress, and on 17 Metric), no custom RemoteViews. Must be user-initiated, ongoing and time-sensitive; check `canPostPromotedNotifications()` and link to `ACTION_MANAGE_APP_PROMOTED_NOTIFICATIONS` [verified, developer.android.com].
- **`Notification.MetricStyle` (Android 17)**: template for health/fitness/timers with up to **3 metrics** (`Metric` with label, value, optional unit; value types FixedInt/Float/Text/Time/Date, TimeDifference for running timers), up to 3 actions, `setCriticalMetric()`; on **Always-On Display** and Live Update chip the value is emphasised [verified, developer.android.com]. This is the ideal surface for: running session (time · distance · HR), rest timer (countdown · next set), HRV measurement (time remaining). Android Authority noted uncertainty whether it shipped in 17.0 or a QPR [verified]; check API availability on the device before relying on it.
- **ProgressStyle** (Android 16): segmented progress with points — suits structured interval workouts (segments = steps) and ramp tests (segments = stages) [verified].
- **Always-on/lock screen**: rely on Live Update/MetricStyle for AOD presence; in-app, keep screen on during sessions as a user option (`FLAG_KEEP_SCREEN_ON`) with dimming; consider `setShowWhenLocked` for the live recording activity so the user can see the full data screen without unlocking (touch-lock overlay protects it) [practice].
- **Predictive back**: on by default for apps targeting API 36; `onBackPressed`/`KEYCODE_BACK` ignored [verified]. Design: back from a live session must *not* end it — it minimises to the Live Update; back from an unsaved edit sheet animates predictively and asks only if data would be lost.
- **Haptics**: use `HapticFeedbackConstants` (CONFIRM, REJECT, GESTURE_THRESHOLD_ACTIVATE, LONG_PRESS) and `VibrationEffect.Composition` primitives (CLICK, TICK, THUD, SPIN) for distinct alert patterns; Pixel 8 Pro has a good actuator [practice; primitive availability per device should be checked].
- **Dark theme**: Android 17 expands forced dark theme to more apps, with per-app exclusion [verified]; our app ships its own dark theme, so opt out of forced darkening.
- **Foreground service** type `health` / `location` for recording — tech strand.

---

## 4. Data visualisation

### 4.1 General rules
1. **Headline + number + chart**: every chart card leads with a sentence and the key number(s) in text; the chart supports, it doesn't carry the message alone. Also makes charts accessible to TalkBack.
2. **Scrubbing**: long-press-and-drag shows a vertical crosshair with a value readout pinned at top (not a tooltip under the finger). Haptic tick per data point / km.
3. **Linked scrubbing**: on activity detail, HR, pace, elevation and map are synchronised — scrubbing one moves the marker on all, including the map dot.
4. **Zoom**: pinch-zoom on time axes; range chips (7 d / 6 w / 3 m / 1 y / All) for trends; double-tap resets.
5. **Compare**: "Compare with…" chip overlays a previous period (dashed line, lower contrast) or a prior session (same route/test).
6. **Data quality visible**: gaps are gaps (broken line), interpolated or low-quality segments are hatched or faded; derived metrics carry a quality dot.
7. **Personal ranges as bands**, not population norms.
8. **Precision honesty**: show HRV as integer ms, e1RM to 0.5 kg, VO2max estimates as integer with "≈", confidence ranges where available. No "73.42 % recovered".
9. **Few colours per chart**: one accent series + neutral greys; zones are the only rainbow, and they're used consistently app-wide.

### 4.2 Chart-by-chart

| Chart | Recommendation |
|---|---|
| **HR over time with zones** | Line chart; zone bands as subtle horizontal background stripes (8–12 % alpha) with zone labels on the right edge; line itself neutral-light; optionally colour the line by zone (segment colouring). Laps as faint vertical separators with numbers. |
| **Pace / elevation** | Pace inverted axis (faster = up) with smoothing toggle; elevation as filled area in neutral grey under the main series, own y-axis on the right, low emphasis. Grade colour only on map. |
| **Lap table** | Sticky first column (lap #), tabular numerals, right-aligned numbers, best lap bold, auto-laps vs manual laps distinguished; horizontal scroll for extra columns; tap row → highlights lap on chart/map. Inline mini bars in pace column for quick comparison. |
| **Time-in-zone** | Horizontal stacked single bar (100 %) for summary + vertical list of zone rows with minutes, % and bar; for trends, weekly stacked columns. Show "polarisation" summary (Z1–2 / Z3 / Z4–5) as text. |
| **RR tachogram** | Thin line or dots, RR in ms on y; artefacts marked with red-orange × and "corrected" markers; scrolling window during measurement; zoomable afterwards. |
| **Poincaré plot** | Square aspect ratio, equal axes, RRn vs RRn+1 dots at low alpha, SD1/SD2 ellipse overlay and numbers beside; artefacts in a distinct shape. Advanced/Lab only, not on Today. |
| **HRV baseline (HRV4Training style)** | Daily lnRMSSD (or RMSSD) as dots; 7-day rolling baseline as a line; **normal range as a shaded band** (e.g. 60-day mean ± k·SD, method from physiology strand); days outside band get a hollow marker; RHR in a small linked panel below. Text: "Baseline within normal range for 12 days." Show N days used while learning ("Learning your range: 9/14 days"). |
| **Fitness/Fatigue (CTL/ATL)** | Use plain-language names (Fitness, Fatigue, Form) like intervals.icu; form as a bar series below with *relative* zones (TSB % of CTL); planned future load projected as dashed lines. Explain that it's a model, not a measurement. |
| **Strength progression** | e1RM per lift: dots per session (best set) + smoothed trend line; PRs marked; formula noted (Epley/Brzycki) and "≈". Volume per muscle group: weekly hard sets per muscle as horizontal bars with a user target range band (e.g. 10–20 sets); body-map heatmap as secondary visual. |
| **Calendar / heatmap** | Month calendar with day cells coloured by load (single-hue sequential, not zones) and a small type glyph (dumbbell / run / bike / HRV dot); year view as GitHub-style heatmap. Tap day → sessions. Avoid "missed day" red. |
| **Sleep regularity** | Horizontal bars per night on a clock axis (bedtime→wake) to show consistency, with mid-sleep dot; regularity metric as text. Duration secondary. (Source of sleep data — tech/physiology strands.) |
| **Goal progress** | Line from start to target date with the "on track" corridor; current value dot; projected trend dashed. For count goals (e.g. 3 sessions/week), simple segmented bar per week — no streak counter. |

### 4.3 Colour and zones
- **Zone palette (5 zones)**: a perceptually ordered *sequential-ish* ramp that remains distinguishable for deuteranopia/protanopia, e.g. built from Okabe–Ito hues: Z1 grey-blue `#56B4E9`-ish, Z2 bluish-green `#009E73`, Z3 yellow `#F0E442`/darker `#E3C500` on light, Z4 orange `#E69F00`, Z5 vermillion `#D55E00` [Okabe–Ito hues verified; mapping to zones is our proposal]. Always pair with zone number text. Validate with a CVD simulator during implementation.
- **Neutral for non-zone data**; one brand accent for "you/current".
- **Readiness**: avoid traffic light; use a calm 3-state scale (within range = neutral/brand, slightly off = amber outline, clearly off = amber fill) plus icons/text.

### 4.4 OLED dark theme and sunlight
- **Live screens: true black (#000)** background for OLED power and contrast at night; analysis screens: near-black surfaces (#0E0F11 / tonal elevation) to keep card separation. Avoid pure-white text on pure black for long reading (halation) — use ~90 % white for body, 100 % for big numerals.
- **Sunlight mode**: live screens offer a high-contrast light variant (black on white, heavier weight) — auto-switch option based on ambient light sensor [practice; the Pixel's peak brightness helps, but light-on-dark loses in direct sun].
- Respect 120 Hz: smooth chart scrubbing; but live screens should **not** animate constantly (battery; LTPO can drop to low refresh when static) [practice].

---

## 5. Design language

### 5.1 Material 3 Expressive — status
- M3 Expressive announced May 2025, backed by Google's claims of 46 studies / 18,000+ participants and "key UI elements spotted up to 4× faster" [verified as Google's claim; not independently replicated].
- Compose: `androidx.compose.material3` **1.4.0 is stable**, **1.5.0 in RC** as of Nov 2026 [verified, release page snapshot]. Expressive components (ButtonGroup, FloatingToolbar, LoadingIndicator, MotionScheme, shape morphing, `MaterialExpressiveTheme`) exist in the library; **whether all of them are out of `@ExperimentalMaterial3ExpressiveApi` in 1.4/1.5 is unverified** — the tech strand should check.
- Expressive brings: spring-based motion scheme, 35-shape library with morphing, emphasised type styles, flexible/variable fonts (Google Sans Flex), larger touch-friendly buttons, floating toolbars.

### 5.2 Dynamic colour vs fixed palette
**Recommendation: fixed brand palette for data, dynamic colour optional for chrome only.**
- Data colours (zones, series, readiness states) must be stable across wallpapers, CVD-validated and consistent with exported charts — dynamic colour can produce zone-clashing hues.
- Offer "Use wallpaper colours for app accents" as an opt-in (Material You citizenship on Pixel), affecting only surfaces/buttons, never chart semantics.

### 5.3 Typography
- **Numerals are the hero.** Use a variable font with **tabular figures** (`font-feature-settings: "tnum"` → in Compose `TextStyle(fontFeatureSettings = "tnum")`) everywhere numbers update live or align in tables.
- Candidates: **Inter** (tnum, excellent digits, OFL), **Roboto Flex** (variable width/weight/grade, Android-native, OFL), **IBM Plex Sans / Plex Mono** for data tables, Google Sans Flex if licensable for open source [licence unverified]. Proposal: Roboto Flex or Inter for UI; a condensed width axis for live data fields (more digits per width at huge sizes).
- Use **grade/weight axis** to compensate dark mode (lighter grade on black) without layout shifts.
- Type scale: Display (live values 96–160 sp), Headline (metric values on cards 32–45 sp), Title, Body 16 sp, Label 12–14 sp. German strings are ~30 % longer — design labels to wrap or use abbreviations from a curated glossary (e.g. "Ruhe-HF").

### 5.4 Motion, iconography, density
- Motion: M3 Expressive springs for navigation and sheets; **number tickers** roll only on change events (set complete, PR), not continuously; charts animate in once (≤ 300 ms) and never during scrubbing. Respect "remove animations" system setting.
- Icons: Material Symbols (variable: fill, weight, grade, optical size) for UI; a small custom set for sport types and exercise categories drawn on the same grid. Rounded variant to match Expressive.
- Density: two densities by context — **Live = ultra-sparse** (≤ 6 values per screen), **Analysis = comfortable-dense** (tables at 40 dp rows, charts edge-to-edge with 16 dp gutters).

### 5.5 Three style principles to look distinctly modern
1. **"Numerals as architecture."** Big, tabular, variable-width numerals define layouts; labels are small caps above. Screens look like instrument panels, not forms. Cards hold one hero number, not ten small ones.
2. **"Black stage, coloured signal."** Pure black/near-black stage; colour only where it carries meaning (zones, the accent for "you now", data-quality states). Everything else greyscale. This is the antidote to rainbow dashboards and makes zone colour pop.
3. **"Shapes that confirm."** Use Expressive shape morphing and springy motion *only* for state transitions that matter: set completed (checkmark morphs into the row), lap pressed, measurement finished, PR. Combined with haptics, the UI feels physical and rewarding without gamification.

(Optional fourth: **"Edge-to-edge charts"** — charts bleed to screen edges with axis labels inside the plot area, like a modern finance app, maximising data-ink on the phone.)

---

## 6. Onboarding and trust (local-only)

### 6.1 First-run flow (≤ 6 screens, all skippable except language)
1. **Welcome** — "Your training data stays on this phone. No account. No cloud." + language (Deutsch/English) + units.
2. **Profile basics** — birth year, sex (for defaults), body mass; "Why we ask" link per field; HRmax/RHR "unknown → we'll estimate and suggest a test".
3. **What do you train?** — strength / endurance (sports) / recovery tracking; only configures Today defaults.
4. **Connect your Polar H10** — illustrated: moisten electrodes, wear, then scan; the **Bluetooth (Nearby devices) permission is requested here**, right when needed, with one sentence why.
5. **Notifications** — explain: "Rest timer and live workout on lock screen" (Live Updates); request POST_NOTIFICATIONS.
6. **Backup** — choose a backup folder (SAF, e.g. on device storage or a synced folder the user controls) and auto-backup frequency; "Skip for now" possible but Today will remind.

Deferred (just-in-time) permissions: **location** at first outdoor recording ("GPS for route and pace; stays on device"), with "while using" plus foreground service; **battery optimisation exemption** when the first long recording starts, with a short explanation that GrapheneOS/Android may otherwise kill long recordings [practice]. **Never** ask all permissions at once.

### 6.2 Empty states
- Every empty Insights tab shows a ghosted example chart + what's needed ("Log 3 sessions of Squat to see your e1RM trend") + primary action.
- HRV baseline: "Learning your normal range — 3 of 14 mornings", progress ring, no score until enough data.
- Import shortcut in empty states: "Coming from Strong/Hevy/Strava/Garmin? Import your history."

### 6.3 Backup / export / privacy visibility
- **You → Data** screen with a status header: "Last backup: today 06:12 · 1,284 sessions · 48 MB · [Back up now]".
- Today shows a gentle banner only if backup > N days old (user-set).
- Export per session from the session's overflow and share sheet: FIT, GPX, TCX, CSV, JSON; bulk export of everything as one archive. Import: FIT/GPX/TCX, Strong/Hevy CSV (format details in tech strand).
- Privacy page in plain language: what's stored, where, no network permission (if true — GrapheneOS lets users revoke Network; the app should work fully without it and say so) [practice].
- Destructive actions (delete all, restore) require typed confirmation and offer a pre-restore auto-backup.

---

## 7. Teaching in the UI ("Learn")

- **Three layers of disclosure** for every metric:
  1. Inline: value + one-line meaning ("HRV within your normal range").
  2. **ⓘ bottom sheet**: what it is, how it's calculated *from your data*, what it can and can't tell you, typical day-to-day variation, **evidence level badge**, link to deeper article.
  3. Learn article: longer explanation with references.
- **Evidence badges** (consistent across app): `Strong evidence` / `Moderate` / `Emerging` / `Model estimate`. E.g. RMSSD trend for load monitoring: moderate; DFA-α1 thresholds: emerging; CTL/ATL: model estimate. (Levels to be set by physiology strand.)
- **Glossary** (de/en) with a stable term list; every term in UI copy links to it (dotted underline). Avoid jargon on Today; allow it in Insights.
- **Language for HRV/readiness** — do: "suggests", "within your usual range", "consider"; don't: "you are 34 % recovered", "your body is ready for high strain". Always invite the user's own judgement ("How do you feel?" is an input). Follow HRV4Training/Altini: trends over single days, baseline vs normal range, context over score.
- **Learn while doing**: test result screens and first-time-seen charts get a one-time coach mark (dismissible, never repeated).
- **"Why?" on every recommendation**: any suggestion (progression, deload, easy day) has a "Why?" that lists the data used.

---

## 8. Planning and goals

- **Week planner** (Plan tab default): horizontal 7-day strip with day columns; each day shows planned sessions as compact chips (type colour + duration/target). Drag-and-drop between days; long-press for options. Below: weekly totals (planned vs done: time, load, hard sets per muscle group).
- **Month/calendar** view toggle; programmes (multi-week blocks) shown as phase bands above weeks (Base / Build / Deload / Test).
- **Plan vs actual**: completed sessions overlay their planned chip (filled vs outline). Differences shown as neutral deltas ("+8 min", "−1 set"), not red/green compliance. Skipped sessions can be marked "rest/sick/travel" and fade — no shaming.
- **Adaptive**: "Move", "Swap for easier", "Skip" are first-class actions on Today and in Plan; a readiness-based suggestion may propose swapping, never auto-changes.
- **Goal cards**: type (performance: 10 km time, squat e1RM; process: sessions/week, Z2 hours; health: RHR/HRV trend), target, deadline, current projection, linked chart. Max ~3 active goals encouraged.
- **No streaks.** Use "consistency over 4 weeks" (e.g. 11/12 planned sessions) and Gentler-Streak-style load band. Streak systems drive compulsion/burnout; recommended design is recovery-first with grace built in [verified, Smashing Magazine 2026, Yu-kai Chou]. Provide "Break mode" (sick/injury/vacation) that pauses plans and goal clocks.
- **Scheduled tests** appear in the plan with a prep note ("Rested day before").

---

## 9. Accessibility and ergonomics

- **Touch targets**: Material minimum 48 dp; our live-screen minimum **64 dp**, primary actions **72–88 dp**, spacing ≥ 12 dp between destructive and primary actions [practice: Material guidance 48 dp].
- **Thumb zone**: primary actions in the bottom third; nothing critical in the top corners during workouts.
- **Font scaling**: support up to 200 % (Android 14+ nonlinear scaling); live values scale less (they're already huge) — clamp display sizes, but labels and analysis text must scale. Test German at 200 %.
- **TalkBack**: every chart has a content description summary + "Data table" alternative; live screens expose values as polite live regions throttled (e.g. HR announced on request, not every second); custom actions on set rows ("Complete set", "Edit weight").
- **Haptics as a channel**: every in-workout confirmation has haptic feedback; alerts distinguishable by pattern (useful when phone is in pocket/armband).
- **Gloves, sweat, rain**: hold/swipe gestures with generous thresholds; avoid precise drags; volume-key shortcuts (lap / complete set) optional; Pixel's "touch sensitivity" (screen protector mode) mention in help [practice].
- **Landscape for bike mount**: live endurance pages reflow to a 2×3 / 3×2 grid; navigation rail; map half-screen; landscape lock option per sport.
- **Screen-on handling**: per-sport option: always on / on for 10 s after alert / off (rely on Live Update + AOD). Default for strength: on while rest timer runs; for running: off (pocket), for cycling: on.
- **Reduced motion**, high-contrast mode, colour-independent encodings (zone numbers, icons, patterns for data quality).
- **Localisation**: de/en with proper number formatting (German decimal comma, "5:12 min/km"), 24 h time, metric default; avoid concatenated strings.

---

## 10. Anti-patterns to avoid

1. **Card-soup dashboards** with 15 equal cards and no answer to "what now?".
2. **Black-box composite scores** ("Recovery 34 %") without inputs, ranges or quality.
3. **Fake precision** (decimals on estimates; VO2max to 0.1; "readiness 73.42").
4. **Streaks, badges, confetti** and guilt notifications ("You haven't trained in 3 days!").
5. **Social feeds and kudos** in a single-user tool.
6. **Paywall-era clutter**: premium locks, upsell banners, "Pro" badges, coach chatbots. (We have none — make the absence visible through calm.)
7. **Modal overload during workouts** (dialogs to confirm sets, rate sessions mid-workout, permission prompts mid-run).
8. **System keyboard for numeric entry** mid-set.
9. **Freezing the last HR value** on sensor loss instead of showing the gap.
10. **Buried export/backup** and proprietary-only formats.
11. **Layout churn** that moves the Start button between versions (Strava community complaints) — keep live screens stable.
12. **Rainbow charts** where colour has no consistent meaning.
13. **One-tap destructive actions** (stop recording, delete set without undo).
14. **Asking all permissions upfront** without context.

---

## 11. Open questions for the spec

- Should the HRV measurement default to natural or paced breathing? (physiology strand)
- Which composite (if any) appears on Today, or only the inputs + sentence? Recommendation: inputs + sentence; no 0–100 score in v1.
- Load unification method across strength and endurance (physiology strand) determines the Today load band.
- MetricStyle availability on GrapheneOS's Android 17 build; fallback to ProgressStyle/standard promoted notification.
- Charting library capability for linked scrubbing at 120 Hz (tech strand).

---

## Sources

Android platform
- Live Updates: https://developer.android.com/develop/ui/views/notifications/live-update , https://developer.android.com/develop/ui/compose/notifications/live-update
- Progress-centric notifications (ProgressStyle): https://developer.android.com/develop/ui/views/notifications/progress-centric
- MetricStyle (Android 17): https://developer.android.com/develop/ui/views/notifications/metric-style
- Android Authority on MetricStyle: https://androidauthority.com/android-17-live-updates-metric-style-template-3669117
- Android 17 stable launch: https://9to5google.com/2026/06/16/google-android-17-pixel-launch/ , https://www.gsmarena.com/android_17_stable_update_is_rolling_out_to_pixel_phones-news-73308.php , https://www.androidauthority.com/android-17-features-3561251/
- Predictive back: https://developer.android.com/guide/navigation/predictive-back-gesture , https://developer.android.com/about/versions/16/summary
- Compose Material 3 releases: https://developer.android.com/jetpack/androidx/releases/compose-material3
- ButtonGroup / FloatingToolbar refs: https://developer.android.com/reference/kotlin/androidx/compose/material3/ButtonGroup.composable , https://developer.android.com/reference/kotlin/androidx/compose/material3/HorizontalFloatingToolbar.composable
- M3 Expressive research: https://design.google/library/expressive-material-design-google-research , https://www.androidauthority.com/google-material-3-expressive-details-3554486/ , https://www.fastcompany.com/91333562/google-maximalist-new-material-design-kit
- Wear expressive benefits: https://developer.android.com/design/ui/wear/guides/get-started/benefits

Strength apps
- Hevy vs Strong (Hevy's own, biased): https://www.hevyapp.com/compare/strong/
- Strong review: https://repreturn.com/strong-app-review/ ; Strong vs Hevy: https://repreturn.com/strong-app-vs-hevy/
- Setgraph comparison: https://setgraph.app/articles/hevy-vs-strong-app-comparison-2026
- MacroFactor Workouts: https://play.google.com/store/apps/details?id=com.sbs.train , https://macrofactor.com/mm-april-2026/ , https://gainframe.app/blog/macrofactor-workouts-review/
- LiftLog: https://github.com/LiamMorrow/LiftLog

Endurance apps
- Strava Record redesign: https://www.bikeradar.com/news/strava-redesigned-record-feature , https://www.advnture.com/tech/apps-software/no-more-switching-between-screens-strava-updates-record-function-for-a-smoother-and-smarter-experience , https://the5krunner.com/2025/07/16/strava-app-redesign/
- Strava layout-churn complaints: https://communityhub.strava.com/developers-api-7/please-stop-changing-the-appearance-on-the-app-13924
- Strava design critique: https://ixd.prattsi.org/2023/01/design-critique-strava-for-iphone/
- WorkOutDoors: https://apps.apple.com/app/id1241909999

Analysis
- intervals.icu fitness chart: https://www.intervals.icu/features/fitness-chart/
- intervals.icu form zones discussion: https://forum.intervals.icu/t/zones-of-form-in-fitness-chart/3623
- TrainingPeaks PMC guide: https://www.trainingpeaks.com/learn/trainingpeaks-athlete-user-guide/ , https://www.trainingpeaks.com/coach-blog/a-coachs-guide-to-atl-ctl-tsb/

HRV / recovery
- HRV4Training normal range: https://marcoaltini.substack.com/p/whats-your-normal-range-for-heart , https://www.hrv4training.com/blog2/the-big-picture , https://marcoaltini.substack.com/p/variability-in-variability
- Kubios: https://apps.apple.com/us/app/-/id1463040412 , https://mindfield-shop.com/wp-content/uploads/2026/05/KubiosHRV-TeamReadiness-UserGuide-2026-05-22.pdf
- Whoop recovery: https://www.community.whoop.com/t/what-is-the-recovery-score-and-how-is-it-calculated/107 , https://wellnesspulse.com/healthtech/wearable-recovery-scores-explained/ , https://dcrainmaker.com/2020/05/whoop-3-platform-review.html
- Oura readiness: https://support.ouraring.com/hc/en-us/articles/360025589793 , https://ouraring.com/blog/readiness-score/ , https://gadgetsandwearables.com/2026/12/03/oura-readiness-score-activity-removed/
- Bevel / Athlytic: https://apps.apple.com/us/app/bevel-all-in-one-health-app/id6456176249 , https://appshunter.io/ios/app/6456176249/reviews , https://apps.apple.com/DE/app/id1543571755
- Gentler Streak: https://www.sketch.com/blog/gentler-streak , https://www.techradar.com/computing/websites-apps/this-fitness-app-shows-apple-a-better-way-to-track-my-workouts , https://imore.com/apps/health-fitness-apps/want-to-hit-your-2023-fitness-goals-drop-apples-rings-and-try-gentler-streak-instead

Streaks / motivation
- Smashing Magazine, streak design: https://smashingmagazine.com/2026/02/designing-streak-system-ux-psychology/
- Yu-kai Chou on streak burnout: https://yukaichou.com/gamification-analysis/streak-design-gamification-motivation-burnout/

Colour / accessibility
- Okabe–Ito palette: https://matplotlib.org/3.11.0/release/next_whats_new/okabe_ito_colormap.html , https://cran.r-project.org/web/packages/ggokabeito/readme/README.html
- Datawrapper colour-blindness guide: https://www.datawrapper.de/blog/colorblindness-part2
- EU data-vis accessible palettes: https://data.europa.eu/apps/data-visualisation-guide/accessible-colour-palettes

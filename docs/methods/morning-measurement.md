# Method sheet: morning measurement and baseline

Method sheet in the sense of spec 3.9 for the morning measurement of spec 3.11: resting heart rate and HRV,
measured under a documented protocol and followed over weeks and months. It builds on
[RR correction and HRV](rr-correction-and-hrv.md), whose rules apply unchanged. Reference implementation:
`core/hrv` (`Morning.kt`, `Baseline.kt`); the worked examples below are the unit tests
`MorningTest.workedExample_byHand`, `MorningTest.moreThanFivePercentCorrectedIsNotValid` and
`BaselineTest.workedExample_byHand`. Background and sources: research
report [02](../research/02-hrv-sleep-recovery.md), sections 1, 3.3, 4 and 5.

| Part | Version | Constant |
|---|---|---|
| RR correction | 4 | `RrCorrectionParams.VERSION` |
| HRV figures | 2 | `HrvParams.VERSION` |
| Morning measurement (window, validity, resting HR) | 3 | `MorningParams.VERSION` |
| Baseline | 1 | `BaselineParams.VERSION` |

Changing a default or a rule below requires bumping the version and updating this sheet. The result screen shows
all four versions.

**Version 2** (decided 2026-12-11): the resting heart rate has its own, looser validity rule (see Validity), and
the RR correction is at version 2 (short stretches count as artefacts; a value below the floor can be an extra
beat). Stored results are recomputed from the raw notifications at the next app start.

**RR correction version 3** (decided 2026-12-11; this method stayed at version 2): breathing, including a deep
breath and slow breathing, is no longer treated as artefact (see the RR correction sheet, "Why version 3").
Stored results are recomputed in the same way.

**RR correction version 4 and HRV version 2.** Contact loss still breaks an uninterrupted stretch when the
notification carries no intervals. Merges and splits stay within the permitted RR range. The rolling HRV window
handles out-of-order beat timestamps. See the [RR correction and HRV sheet](rr-correction-and-hrv.md).

**Version 3** (decided 2026-12-11): the uninterrupted stretch a window needs is the smaller of 60 s and the
window minus 5 s (`MorningParams.windowEdgeMs`, see Validity). The 60 s window needs 55 s to allow for packet
timing at its edges. Windows of 65 s and longer still need the full minute. Stored results are recomputed at the
next app start.

## Protocol

A protocol fixes the conditions of a measurement:

| Field | Values | Default | Why the default |
|---|---|---|---|
| Posture | lying, sitting, standing | lying | easiest right after waking; most common in the literature (report 02, 1.2) |
| Time | right after waking, another fixed time | right after waking | the standard of daily monitoring (report 02, 1.1, 1.5) |
| Breathing | spontaneous, paced at 3–30 breaths/min | spontaneous | paced slow breathing changes RMSSD markedly and makes it a different test (report 02, 1.4) |
| Settling | 60, 90, 120 s | 60 s | ultra-short ln RMSSD stabilises after about 60 s in endurance athletes, 90 s in less trained people (report 02, 1.3) |
| Measurement window | 60, 120, 180, 300 s | 120 s | 60 s agrees well with 5 min at rest (Esco & Flatt 2014); 120 s halves the weight of a single artefact |

Protocols are versioned. The newest version is the default for the next measurement; saving a changed protocol
creates the next version, and an unchanged one keeps the current version. Every measurement stores its protocol
version, its clock time, date and time zone, an optional free-text note (for example "woken by alarm") and an
optional feeling rating ("How do you feel?" on a 5-point scale: 1 very bad, 2 bad, 3 okay, 4 good, 5 very good). A
protocol change is marked in the course and restarts the baseline. The protocol is changed from the measure
screen, from a result's protocol card and from the course screen ("Protokoll ändern"); the editor says that saving
a change creates a new version and restarts the normal range.

The note and the feeling rating are not part of the protocol, so editing them changes nothing in the method. The
rating is picked with one tap, can be changed or cleared (also later, on the measurement's result screen, with or
without blind mode), and "no rating" is stored as none, never as the middle point. The app only shows the rating:
it does not score it, colour it as good or bad, correlate it with the figures or derive advice from it. Every point
carries its words, so nothing depends on colour, and the selected point is announced by screen readers.

## Procedure

1. The measurement can start when the strap sends heart rate, no training session is recording and the blind-mode
   setting has been read (a measurement belongs to the blind period it is taken in; until the setting is read, Start
   is disabled with a reason, and the engine's start entry point refuses at once – before the foreground service
   starts, the shared recording-start lock is taken or the app is marked as recording; the start never waits for the
   read). Start and window times are taken only after everything the start waited for. The app keeps
   the strap connected while it runs; ECG and accelerometer are not streamed.
2. Settling: everything received is stored but not analysed. If more than 10 % of the intervals judged so far
   need correcting (`STRAP_CHECK_PERCENT`), the screen suggests checking the strap.
3. Measurement window [start + settling, start + settling + window). The screen shows a countdown, the heart rate,
   the artefacts so far ("Bisher Artefakte: n von m") and the RR intervals as received. A stretch that is still
   growing at the end and has not reached 20 intervals yet is not counted against the signal there. With paced breathing it shows
   "breathe in" / "breathe out" at the protocol's rate.
4. At the end the app optionally vibrates and plays a tone, computes the result and opens it.

**Abort** deletes the measurement with all its data: an aborted measurement leaves no result.

**Screen lock and process death.** A foreground service (types health and connected device) and a partial wake
lock keep the measurement running with the screen off. Received notifications go through the same write-ahead
journal as sessions (spec 5.2), so at most 5 s of received data are lost if the process dies. A measurement left
recording by a dead process is marked *interrupted* at the next start of the app; its data stay stored (spec 1.2),
it is never valid, and it can be deleted. Exception: if a batch was saved at or after the end of the window, every
notification received in the window is stored (the process died while finishing), and the measurement counts as
complete.

## Blind mode

For people who want to measure without the figures shaping how they feel (spec 3.11 "Blindmodus"). One setting,
"Hide HRV values (blind mode)", off by default, on the profile screen, the measuring screen and the morning card on
Today. Switching it off asks first, because it shows every value at once.

- **What is hidden, everywhere in the app:** every figure derived from the morning measurement (result, Today card,
  trend chart with its description and tooltips, baseline, table), the live heart rate, the quality figure and the
  RR chart while measuring, the resting heart rate the zone editor offers (text and button), and the HRV section of
  a training session (RMSSD, ln RMSSD, SDNN, RR and RMSSD charts). Hidden places say "Hidden – blind mode is on".
  Heart rate during training and the post-exercise heart-rate recovery stay visible; they do not come from HRV.
- **What stays:** the measurement runs and is stored as always; while measuring, the countdown, the phase, whether
  beats arrive, lost skin contact and the "check the strap" hint (no figure). The notification shows phase and
  countdown only, in either mode.
- **Result:** at once whether the measurement is usable, with a plain reason (lost skin contact, signal too
  disturbed, too little undisturbed recording, interrupted, no beat-to-beat data) and "Measure again". Corrected
  intervals are reported as a disturbed signal, not as irregular beats: most come from the strap or movement. The
  same short reasons appear on the Today card and in the trend table. Below the result "How do you feel?": the
  5-point feeling rating (saved at each tap) and the note; note text not yet saved is also saved when the screen is
  left.
- **Until the setting has been read** (cold start, also when opened from the notification), values are hidden,
  the switch and the Start button are disabled and the rating scale and note field take no input: nothing is accepted
  that could not be classified yet. The placeholder then says the setting is still loading, not that blind mode is on. A read that fails is not taken as a value: it is retried after a short wait that grows (0.25 s,
  doubling, at most 30 s) and whenever the app comes to the front, and until it succeeds the same holds. A value
  that was read but is not one the app knows ("unreadable") also hides values; there is no blind period then, notes
  and ratings are ordinary ones, and the switch works. Each view model hands the screens stripped data while values are hidden (`withoutValues`), and every screen goes
  through one gate (`HrvValues`), so a forgotten gate has no figure to show.
- **Zones.** A resting heart rate taken over into a zone set earlier was seen and chosen then; it is an ordinary
  profile value and stays visible (zones, the TRIMP explanation). While blind mode is on the zone editor offers no
  resting heart rate from the morning measurement (text and Apply button hidden, and the offer is not computed), and
  nothing in the app ever writes a morning value into a zone set by itself.
- **Blind periods, not clock times.** Every switch-on starts a new blind period with a random id; a measurement stores
  the period it was taken in (`blind_period`, null when not blind). Its values count as unseen exactly while that
  same period is on, so switching off and on again, or changing the phone's clock, can never make a seen measurement
  unseen again.
- **Notes and ratings given blind are kept.** While a measurement is unseen, every saved note is also its *blind
  note*, with the time – adding to it or clearing it included. From the moment its values could be seen the blind
  note is frozen; editing changes only the current note and records when. Whether a note or rating was changed later
  is decided by that time, not the content: changed back to the blind note is still a later change (detail, list and
  comparison say so). The feeling rating follows the same rule
  (*blind rating*, its time, a later change with its time; one shared implementation in `BlindNotes`).
- **Saving notes and ratings.** Note and rating writes go through one ordered queue (ratings are written
  separately from notes, by the same rules): writes finish in the order they were made, and "saved" appears only
  after the note is stored (a failure says so and keeps the text). Whether a note or rating counts as blind is decided
  when the screen hands it over, from what that screen showed, never from the mode when the write runs. Given on a
  screen hiding the values, it is taken only while the mode that screen showed (the blind period, or the unreadable
  setting) is still current and no reveal is under way; it is then blind if the measurement belongs to that period. A measurement of an earlier period (or a
  restored one) gets an ordinary, later note or rating even while values are hidden, and with an unreadable setting
  there is no running period, so what is given is stored as an ordinary note. A note or rating from a screen left
  over from before a reveal or from an earlier period is declined: nothing is stored and the screen shows what is
  stored. Given on a screen showing the values, it is an ordinary, later one. Each measurement has exactly
  one note editing session, held by the writer (`NoteSession`), not by a screen: its text, what is stored or in
  flight, whether it is unsaved, failed or being discarded. Every note field of that measurement – also one
  recreated after rotation – is a view of it (`NoteEditorView`): it shows the session's text and status and sends
  typing, save, retry and discard to it, so two views always show the same text and there are no per-editor drafts.
  Typing is taken into the session only if the writer admits it; input it does not take is not put into the field.
  Text typed under hidden values is a blind draft: a reveal stores it, and so does leaving the last view of the
  measurement. A failed write is kept per session (and per rating) until something newer of that note is stored or
  it is discarded; it blocks a reveal until then. Saved instance state is used only after the app process ended,
  when the writer has no session: restored text that differs from the stored note is offered to the new session as
  an unsaved draft. While the writer does not admit it (setting not read yet, a reveal under way) the view keeps it,
  shows it as not saved, and offers it again at every change of the mode shown and of admission (a counter that
  grows at every change, `admission`), also after a reveal failed; a view closed before that parks it for the next
  view of the measurement in the same process, and a reveal hands parked text over itself (stored before any value
  shows; a failure blocks the reveal). While a discard runs, the field text is not put into saved instance state, so a
  screen recreated after the discard finished shows the stored note. A write to a measurement that no longer exists stores nothing, is
  not reported as stored (status "deleted", for notes and ratings), drops the session, does not block a reveal, and
  the result screen says the measurement was deleted and closes. Saving the same text or rating again
  after a failure is a retry and keeps the classification and time of the failed attempt. The editor shows the
  session's state, also when opened again: saving, saved, or failed with "save" to retry and "discard
  unsaved text". The writer refuses a discard while a reveal is under way or a write of that note is still running
  (it may yet store the text; the editor then shows its outcome); otherwise it drops the failed write and only then sets the session's text to the note as then
  stored – what every view, also one recreated meanwhile, shows – so nothing of the discarded text is saved later. A
  rating that could not be saved says so under the scale, with "save rating again" and "discard unsaved rating". The
  scale keeps no unsaved pick across a restart of the app: it then shows the rating as stored, as it does after
  "discard". Whether a tap changes anything is decided by the writer, at once and against its own latest state (also a
  rating it has just stored), so a quick second tap is compared with the first one, not with what was drawn or read
  before it. The detail's
  "rated blind / changed later" lines follow the stored row.
- **Showing the values (the reveal).** Switching blind mode off is one ordered operation, bound to the blind period
  (or the unreadable setting) shown when the confirmation was opened: (1) it closes admission – the blind screen says
  the values are about to be shown and takes no more input; (2) every note session holding text typed under hidden values and not saved yet
  hands it over, as given blind; (3) it waits until everything taken is stored, retrying failed writes – if one still fails, the values stay
  hidden, input is possible again and a message says a note or rating could not be saved; (4) only then is `off`
  stored, once, and the values shown – if that fails, they stay hidden and the message says the setting could not be
  saved. Nothing is written back afterwards, so `off` is never stored while something taken under hidden values is
  neither stored nor discarded: after an app restart at any point before (4) blind mode is still on. Every switch
  request carries the mode shown when the user asked (for switching off: when the confirmation was opened); one whose
  mode is no longer current (blind mode switched on again meanwhile, or an earlier reveal already showed the values)
  does nothing, and a confirmation left open across such a change is closed. No request is taken before the setting
  has been read. Switching on while a reveal runs waits for it. The one loss: a write still pending, or note text
  Android does not restore, when the app process ends – blind mode is then still on after the restart. A backup copies the database as committed, so it holds `off` only after
  everything taken was stored.
- **Restore.** Decided when the restore is switched in at the next app start, from the database being replaced
  (not when the backup was checked, so switching blind mode in between still counts): if blind mode is on there, or
  the setting cannot be read, it is on afterwards; otherwise the backup's own setting applies. Either way "on" after
  a restore is a new blind period, so restored measurements never collect blind notes or blind ratings again.
- **Comparison** ("Compare with notes" on the trend screen, when blind mode is off): one row per attempt with local
  date, start time, protocol, validity, whether it counted for that day's baseline (decided by the baseline's own
  rule: the day's first valid measurement, if its protocol is the one in effect that day – on a day where a later
  measurement changed the protocol, none), resting HR, RMSSD, ln RMSSD, the baseline position of that day (below, within or above the normal range,
  or not enough data yet), whether it was taken blind, the blind note with its time and any later note with its time,
  and the same for the feeling rating (as the number 1–5; on screen with its words).
  CSV export as view `morning-notes` ([table-csv.md](../formats/table-csv.md)); on screen headers and status words
  are in the app's language, the file keeps the documented English names. No judgement column.
- **Exports only while blind mode is off.** Readable exports of morning values (the comparison CSV, any morning
  table CSV) are offered only while blind mode is off. Switching it off – with its confirmation – is the one way to
  reveal values; switching it on again starts a new blind period.
- **Backups never change the blind period.** A backup (manual or automatic, encrypted or not) contains all values;
  it is an archive for safekeeping or technical analysis, not something read in the app. Only switching blind mode
  off or on and a restore change the blind period.

## Storage

All data are in the Room database (schema version 5, migration 4 → 5 adds only these tables), so the full backup
covers them: it dumps every table of the database. Restoring a backup made before version 5 creates the tables
empty through the migration. The restore check also requires every sample and result to belong to a stored
measurement, and every measurement to a stored protocol. The screen options (vibration, tone, keep the screen on)
are stored in the `setting` table and travel with the backup as well, like blind mode (`hrv_blind_mode`: `off` or
`on:<blind period id>`). Schema version 10 (migration 9 → 10) adds the blind-mode columns to
`morning_measurement`; measurements from before count as not taken blind and keep their notes. Schema version 11
(migration 10 → 11) adds the feeling-rating columns; measurements from before have no rating.

| Table | Content |
|---|---|
| `morning_protocol` | one row per protocol version, never changed |
| `morning_measurement` | protocol version, state (recording, complete, interrupted), start, window, end, time zone, local date, strap, note; since schema 10: blind period, note as written blind and when, time of the last later edit; since schema 11: feeling rating (1–5 or none), the rating as given blind and when, time of the last later change |
| `morning_hr_sample` | every heart-rate notification as received: receipt time, bpm, RR in 1/1024 s, contact |
| `morning_result` | derived figures with the three method versions they were computed with, the HRV validity and whether the resting heart rate is valid |

The result is recomputed from the stored notifications at every app start for each measurement whose result is
missing or was computed with another method version. The result screen always recomputes from the raw data.

## Figures

The analysis uses the notifications received in the measurement window, with the rules of the RR correction sheet;
notifications received during settling are kept as "not analysed" (`INACTIVE`). Within the window:

- **Resting heart rate** = 60 000 / mean corrected RR interval, in beats per minute. This equals the number of beats
  divided by the time they cover. It is the mean heart rate over the window, as recommended in report 02, 5.1;
  the strap's own bpm values are not used.
- **RMSSD**, **ln RMSSD**: as in the RR correction sheet, over the window only.
- **Corrections**: count of each kind (split, merged, replaced long, replaced short, removed), the artefact share
  (changed, removed and in too short stretches, as in the RR correction sheet, version 2), intervals without
  contact and in too short stretches.
- **Usable time** (Σ corrected intervals) and **longest uninterrupted stretch**.
- SDNN is stored for completeness but not shown, because it depends on the window length.

### Validity

| Rule | Value | Applies to | Status | Shown as |
|---|---|---|---|---|
| The measurement ran to the end of its window | – | all figures | – | "not valid: interrupted" |
| RR intervals in the window | at least one | all figures | – | "not valid: no RR" |
| Longest uninterrupted stretch (`MorningParams.requiredStretchMs`) | at least the smaller of 60 s and the window minus 5 s | all figures | 60 s agrees well with 5 min at rest (Esco & Flatt 2014). See the 5 s edge below. | "not valid: too little uninterrupted data" |
| Artefact share (`HrvParams.maxArtifactPercent`) | at most 5 % (5.0 % is still valid) | RMSSD, ln RMSSD | product convention (spec 3.11, 13), common practice (Kubios), not a study result | "HRV not valid: too many artefacts" |

**Why the 5 s edge (version 3).** Beats are assigned to the window by the receipt time of the notification that
carries them, so the intervals of even a perfect recording cover the window only up to about one notification:
at 1062.5 ms per beat a 60 s window holds 56 or 57 of them, 59.5 s or 60.6 s, depending on when the first
arrives, and at a low heart rate a notification can carry two or three beats. A rule of 60 s in a 60 s window
could therefore pass or fail depending on when notifications arrived. The 5 s allowance accounts for typical
packet timing. Morning HRV also caps its minimum corrected duration (`HrvParams.minValidMs`) at the window minus
5 s, so both defaults require 55 s of data in a 60 s window. The standard HRV analysis uses its own minimum.

The **resting heart rate** is shown whenever the window ran to its end and meets the uninterrupted stretch requirement,
even if the HRV figures are not valid because of more than 5 % artefacts (decision of 2026-12-11). Reason: a few
corrected beats barely move the mean RR interval, but RMSSD, which is built from beat-to-beat differences, reacts
strongly. Example: 120 beats of 1000 ms with 8 extra beats merged back (16 of 128 intervals changed, 12.5 %) still
give a mean of exactly 1000 ms, 60 bpm. A figure that is not valid shows "not valid" with the reason instead of a
number. The course of resting heart rate uses the same rule; the ln RMSSD and RMSSD courses and the baseline use
only measurements with valid HRV figures.

## Baseline

The course starts as a single course of values ("Einzelverlauf"). The baseline adds two lines to the ln RMSSD
view, and is released only when the conditions of spec 3.11 are documented; they are:

| Condition (spec 3.11) | Rule |
|---|---|
| Repeatability | Day-to-day variation of morning ln RMSSD is typically 3–13 % of the value (report 02, 4.1). The app shows the person's own robust spread of the reference period next to the range, so the repeatability under the chosen protocol is visible; it does not judge it. |
| Stabilisation | The protocol's settling time (default 60 s) precedes every window. |
| Minimum number of valid days | 4 of the last 7 days for the recent mean; 21 in the reference period. |
| Averaging of ln(RMSSD in ms) | All averages and the range use ln RMSSD, never RMSSD. |
| Separate earlier reference period | The 60 days before the recent 7 days; the two never overlap. |
| Robust spread | 1.4826 × median absolute deviation from the median. |
| Restart after a protocol change | Only values of the protocol in effect that day count. |

**Day value.** Only measurements with valid HRV figures count, one per local date: the first valid measurement of the day. Later
measurements of the same day are shown in the course and the table but do not enter the baseline.

**Rule (version 1)** for day d, using only day values of the protocol in effect on d: the newest protocol of any
measurement, valid or not, on or before d (protocol versions only grow):

| Figure | Definition | Status |
|---|---|---|
| Recent mean | mean of the day values in [d − 6, d], if at least 4 | 7 days and 4 values: product convention following Plews et al. 2012/2013 (weekly means of ln RMSSD) |
| Reference period | the 60 days [d − 66, d − 7]; needs at least 21 values | 60-day window: product convention after HRV4Training; 21 values: product convention |
| Centre | median of the reference values | robust against single outliers |
| Spread | 1.4826 × median(\|x − centre\|) | the factor scales the MAD to a standard deviation under normality |
| Normal range | centre ± 0.5 × spread | half a standard deviation is the "smallest worthwhile change" used by Vesterinen et al. 2016 and Javaloyes et al. 2019 (exact formula there unverified); product convention |
| Position | below / within / above (bounds count as within) | shown neutrally |

The app shows where the recent mean lies and nothing more: no colour, no score, no advice. A value above the range
is not "good" and a value below it is not "bad"; both have many possible causes. Without enough values it says
which condition is still missing. No baseline is computed for resting heart rate or RMSSD in milliseconds.

## Limits

- Day-to-day variation is large; single days carry little information, and the app makes no statement about
  recovery, readiness, training or health (spec 10). No individual measurement error is known.
- Lying measurements of very fit people with a very low resting heart rate can saturate: RMSSD stops rising or
  falls although vagal activity rises (report 02, 1.2). The protocol hint names this; the app does not detect it.
- Ectopic beats are corrected like artefacts. Frequent corrections are a reason to remeasure, not a diagnosis.
- Notifications are assigned to the window by their receipt time; a notification received right after the window
  starts can carry an interval that began up to its own length earlier.
- The interrupted-process path, screen lock and strap reconnection during a measurement are not tested on a device.
- A morning measurement and a training session never record at the same time (both need the strap); backup and
  restore wait while a measurement runs.

## Worked example: one measurement

Start at 0 s, protocol default (60 s settling, 120 s window, so the window is [60 s, 180 s)).

1. Settling: 58 intervals of 1000 ms, one impossible value of 250 ms and one of 750 ms, the last received at 59 s.
   All 60 are recorded and marked "not analysed" — the impossible value is not even counted as removed.
2. Window: 112 beats alternating 1000 ms and 1125 ms (raw 1024 and 1152), received from 60 s to 178 s, except
   that beats 50 and 51 (1000 + 1125 ms) arrive as one interval of 2125 ms: the strap missed a beat.

**Correction** (RR correction version 3). The ordinary differences are ±125 ms, below the floor of the
beat-to-beat threshold (20 % of the local median, 200 or 225 ms). The median of the 11 intervals centred on the
2125 ms interval (five of 1000, five of 1125 and itself) is 1125 ms. It jumps up by 1000 ms (from 1125) and the
next difference comes back down by 1125 ms (to 1000): an artefact. k = round(2125 / 1125) = 2, and
2125 / 2 = 1062.5 ms lies 62.5 ms from the median, within the tolerance (at least 10 % of it, 112.5 ms): a missed
beat, split into 1062.5 + 1062.5 ms. The next interval is measured from 1062.5 ms: 62.5 ms, normal. 111 intervals received in the window, 1 corrected, none in too short stretches: 0.90 % ≤ 5 %.

**Time.** One stretch of 112 corrected intervals, Σ = 56 × 2125 = 119 000 ms: usable 119 s, longest 119 s ≥ 60 s.
Complete window and a minute in one piece: the resting heart rate is valid; with 0.90 % ≤ 5 % the HRV figures are
valid too.

**Resting heart rate.** Mean NN = 119 000 / 112 = 1062.5 ms; 60 000 / 1062.5 = **56.47 bpm**.

**RMSSD.** 111 differences: 108 of ±125 ms, and around the split 1125 → 1062.5 → 1062.5 → 1000, i.e. 62.5, 0
and 62.5 ms.

```
Σ d² = 108 × 125² + 2 × 62.5² = 1 687 500 + 7 812.5 = 1 695 312.5 ms²
RMSSD = √(1 695 312.5 / 111) = 123.58 ms;  ln RMSSD = 4.8169
```

## Worked example: baseline

One protocol. Day values of ln RMSSD: days 0–20 hold 3.90, 3.91, …, 4.10 (one each), days 21–29 none, days 30–33
hold 4.10. Baseline on day 36:

- Recent days 30–36: four values of 4.10, at least 4 → recent mean **4.10**.
- Reference period days −30 to 29: the 21 values of days 0–20, at least 21 → centre = median = **4.00**.
- Absolute deviations from 4.00: 0, 0.01, 0.01, 0.02, 0.02, …, 0.10, 0.10 (21 values); their median, the 11th, is
  0.05. Spread = 1.4826 × 0.05 = **0.0741**.
- Normal range = 4.00 ± 0.5 × 0.0741 = **3.963 to 4.037**.
- 4.10 > 4.037: the recent mean lies **above the normal range**.

Had a measurement under a new protocol been taken on day 34, valid or not, the day-36 baseline would use only
values of that protocol: no recent mean (fewer than 4 values) and no reference period.

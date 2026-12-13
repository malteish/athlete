# Method sheet: distance filter (GPS track)

Spec 5.3 ("Distanz, geglättetes Tempo und Anstieg haben getrennte, versionierte Filter") and 4 (GPX). Reference
implementation: `core/recording/Track.kt` (`TrackBuilder`, `TrackFilterParams`); the worked example below is the unit
test `TrackTest.gapIsBridgedByTheStraightLineInVersion2` (and its version 1 twin). The live display and the stored
summary run the same code; detail and training views rebuild the track from the stored fixes.

## Inputs

| Input | Unit | Source |
|---|---|---|
| Fix time | ms, session wall time (monotonic clock, spec 5.3) | every stored location fix |
| Latitude, longitude | degrees WGS84 | the satellite receiver |
| Horizontal accuracy | m (68 % radius as Android reports it) | the satellite receiver |
| Active intervals | ms | session events: start, pause, resume, interruption, continuation, stop |
| Sport | – | the session; sets the plausible maximum speed |

Distances are great circles on a sphere with the mean Earth radius 6 371 008.8 m (haversine); the error against the
ellipsoid is below 0.5 %.

## Rules

Fixes are processed in delivery order: the session-wide sequence number that events and fixes share (spec 5.2).
The live recorder and the rebuild from stored rows use the same rule, so they give the same result. Each fix goes
through these checks, in this order:

1. **Paused.** A fix belongs to an active interval only if its **own time** lies in the interval and its sequence
   number lies between the events that opened and closed it. So a fix taken during a pause but delivered after the
   resume stays paused, and after a process death the continuation is a new interval even if the wall clock went
   back. The closing time of an interval counts as inside (a fix delivered just before the pause can share its
   millisecond); the sequence number keeps it out of an interval that starts in the same millisecond. A fix outside
   every active interval is ignored; it does not break the segment that is open, so a late fix from a pause cannot
   suppress a bridge after the resume. Entering another interval is a break.
2. **Accuracy.** A fix with no accuracy or an accuracy worse than 25 m is rejected.
3. **Explicit break.** After a pause, an interruption (the process ended) or a continuation, the fix starts a new
   segment. Nothing is bridged and the time in between is not counted.
4. **Reception gap.** More than 15 s since the last accepted fix while recording, with no break in between:
   - version 1: the fix starts a new segment, no distance is added;
   - version 2: the straight line from the **last accepted fix** before the gap to this fix is checked for speed
     (line ÷ gap duration ≤ plausible maximum). If plausible, the fix starts a new segment and the line is added to
     the distance, unless it is shorter than 5 m. If implausible, the fix is a speed rejection like any other (rule 6).
5. Exactly 15 s is not a gap; the fix is handled like a normal step. A fix not later than the last accepted fix of
   its segment (delivered out of order) is dropped. Fixes rejected for accuracy do not end a gap: the bridge runs from
   the last accepted fix.
   There is **no upper limit** on the gap's duration: however long the gap, whoever was at A and later at B covered
   at least the straight line, so it stays a valid lower bound. Only the speed check limits it.
6. **Speed.** A step faster than the sport's plausible maximum is rejected. After 5 rejections in a row the track
   restarts at the new fix as a new segment (the earlier fix was probably the bad one); nothing is bridged then.
7. **Counting.** Within a segment, distance grows only once the position is 5 m from the last counted point (the
   anchor), which ignores jitter while standing. A new segment moves the anchor to its first fix.

The segments stay separate in every version: the GPX export writes them as separate track segments and the map
draws no line across a gap. Only the distance number carries the estimate. Current pace, speed at similar heart
rate and efficiency keep using single segments, so the first fix after a gap alone gives no current pace.

The summary reports `bridgedDistanceM` (part of the distance estimated across gaps) and `bridgedGapCount` (gaps that
added distance). The true path through a gap is usually longer than the straight line, so the bridge is a lower
estimate; GPS error at both ends can add a little.

## Parameters

| Parameter | Version 1 | Version 2 |
|---|---|---|
| Maximum horizontal accuracy | 25 m | 25 m |
| Gap limit | 15 s (more than) | 15 s (more than) |
| Minimum step to count | 5 m | 5 m (also for a bridge) |
| Speed rejections before a restart | 5 | 5 |
| Plausible maximum speed | running 12, walking 6, cycling and other 30 m/s | same |
| Reception gaps | not bridged | straight line, after the speed check |

## Stored figures

The session list, Today and the plan read a cached summary (`session_summary`). Its `algorithm_version` is 2 from
filter version 2 on. At every app start, finished sessions whose summary is missing, invalidated (version 0) or older
are recomputed in the background, one session at a time; an interrupted run simply continues at the next start.
Sessions that are recording, paused or interrupted are not touched.

- A distance entered by hand or corrected afterwards stays in force; if that correction was revoked, the recomputed
  GPS distance applies.
- Every distance correction and every revocation of one invalidates the cached summary in the same database
  transaction (notes and effort ratings are not part of the summary and leave it alone); the summary is then
  recomputed straight away, in a step that leaving the screen cannot cancel. A summary is written in one statement
  only while the session exists and its distance corrections are unchanged since they were read. A deletion or
  correction that commits while a summary is being computed therefore never leaves an orphan or an outdated row.
- While a row is invalidated, the session list, the plan and the evaluation export show no distance for it (it is
  being recalculated), never the replaced or revoked one. If the process dies in between, the next start
  recomputes it.
- A recorded outdoor session with no stored fix at all (not expected; possible after external damage) keeps a
  stored non-zero distance at its old version instead of having it replaced by zero, unless a distance correction is
  in force. Checking this needs only row counts, so repeating it at every start is cheap. Before the first distance
  correction of such a session, the cached figure is kept as a correction row of its own kind ("recorded distance,
  kept by the app"; never a user edit, cannot be revoked) in the same transaction, so revoking the correction brings
  it back, also after a restart or a backup and restore.
- The evaluation export reads sessions, summaries and corrections fresh from the database in one transaction for
  every export, never values cached by the screen.
- The detail view explains the figure with the text of the filter version that computed it.

## Worked example with a gap

Running, one fix per second, all with 5 m accuracy, heading north.

| Time | Position | Version 1 | Version 2 |
|---|---|---|---|
| 0–10 s | 0 m to 30 m in 3 m steps | anchor moves every 6 m: 30 m | 30 m |
| 11–40 s | tunnel, no fix | – | – |
| 41 s | 230 m | gap of 31 s: new segment, +0 m | line 200 m, 200 ÷ 31 = 6.5 m/s ≤ 12 m/s: +200 m |
| 42–50 s | 233 m to 257 m | counted at 236, 242, 248, 254 m: +24 m | +24 m |
| **Total** | | **54 m** | **254 m**, of it 200 m across 1 gap |

Both versions keep two segments. Had the fix at 41 s been at 500 m (470 m in 31 s = 15.2 m/s), version 2 would have
rejected it as too fast and checked the next fix against the fix at 10 s again.

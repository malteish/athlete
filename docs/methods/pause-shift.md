# Method sheet: pause markers and pause shifting

Spec 3.11 ("Tagesnotiz und Pause-Marker") and 3.4 ("Krankheit, Reise oder bewusste Pause verschieben den Plan …
Feste Ereignisdaten bleiben immer fest … das Verschieben wird vorher als Vorschlag gezeigt"). Reference
implementation: `core/plan` (`Pauses.kt`, `PlanTracker.weeklyBalance` and `pauseShift`); the worked example below is
the unit test `PauseShiftTest.workedExample` on the synthetic plan `winter-a`. Day notes and markers are stored in
Room version 9 (table `day_entry`).

## Pause markers

A day can carry a note and one marker: sick, travel or pause. In plan vs. actual, an open planned session on a marked
day is **paused**, not missed: it leaves the count of planned sessions and is listed as paused. A completed session
stays completed. Markers can be set for single days or for a range (from–to, both included).

## Shifting proposal

For every open session of the active plan whose date is marked:

1. A session with a fixed date, or an event, **stays** ("fixed date").
2. A session without a window **stays** ("no window"): only a window says how far the plan lets it move. You can
   still move it by hand.
3. Otherwise it moves to the **first later day that is not marked**, no later than the window's last day and never
   before today in the plan's time zone. If there is none it **stays** ("no free day within the window").

Nothing changes until you apply the proposal; applying makes one local plan revision with the moves (inside their
windows, so the windows do not change), which can be undone like any other revision. If the plan or proposed moves
have changed since the preview, the app asks you to check the proposal again. Relative deadlines are not part
of the plan format, so they are not shifted.

## Worked example

Plan `winter-a`, week of Monday 2027-01-11. Sick Monday to Wednesday (11–13 Jan), travelling Saturday (16 Jan).

| Session | Planned | Window | Proposal |
|---|---|---|---|
| strength-a2 | Mon 11 Jan | 11–13 Jan | stays: 12 and 13 Jan are marked too, no free day within the window |
| run-b | Tue 12 Jan | 11–15 Jan | moves to Thu 14 Jan |
| trail-test (event, fixed date) | Sat 16 Jan | – | stays: fixed date |

Plan vs. actual before: "0 of 1 planned sessions, 3 paused". After applying: run-b is on 14 Jan with its window
unchanged, and the week reads "0 of 2 planned sessions, 2 paused". A second proposal moves nothing.

Further unit tests: a completed session is not proposed and a session without a window stays; seen on Thursday 14th
a session sick on the 12th moves to the 14th, not to the past 13th, and seen on Saturday 16th its window is over.

## Limits

The proposal does not rebalance load, add or drop sessions, or move later sessions to make room: two sessions can end
up on one day. Designing the plan stays outside the app.

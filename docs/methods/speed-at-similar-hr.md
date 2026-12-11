# Method sheet: speed at similar heart rate

Method sheet in the sense of spec 3.9 ("Tempo bei ähnlicher Herzfrequenz unter vergleichbaren Bedingungen ersetzt
die passive VO2max-Schätzung als direkt beobachtbare Verlaufsgröße"). Reference implementation: `core/training`
(`SimilarHr.kt`); the worked example below is the unit test `SimilarHrTest.workedExample_byHand`. The block rules
are those of [speed per heart rate and drift](speed-per-hr-and-drift.md).

| Part | Version | Constant |
|---|---|---|
| Blocks, band, session value | 1 | `SimilarHrParams.VERSION` |

Nothing is estimated or rated: the view shows observed speed while the heart rate was in a band you choose, one value
per session, over time. No VO2max, no trend line, no judgement.

## Inputs

| Input | Unit | Source |
|---|---|---|
| Sport | – | the session; only sessions of one sport are compared |
| Heart-rate band | bpm, both ends inclusive | chosen centre ± 5 bpm (default: median of the sessions' average heart rates, rounded to 5) |
| Heart rate | bpm | strap, valid values only |
| Position | accepted fixes of the track filter | finished outdoor recordings, reported horizontal accuracy ≤ 25 m, and sport-specific speed checks |
| Active intervals | – | start, pause, resume, stop |

## Rules

1. The first **10 min of active time** are warm-up and left out. A pause does not restart the warm-up: 8 min, a
   pause and then 8 min more leave 6 min after the warm-up.
2. The rest of each active interval is cut into **1-min blocks** from its start; a partial block at the end of an
   interval is dropped. Paused time is never in a block. The track starts anew after a pause, so when the blocks
   would begin at a resume they begin at the first fix after it instead, if that comes within **15 s**.
3. A block counts when, checked in this order:
   - valid heart rate covers at least **90 %** of it (otherwise "too little heart rate");
   - one accepted GPS segment covers the whole minute, with a fix at or before its start and at or after its end,
     and no spacing above **15 s** within the minute
     (otherwise "GPS break");
   - its speed is at least **0.5 m/s** (otherwise "standing");
   - its four 15-second speeds have a sample coefficient of variation (standard deviation ÷ mean) of at most
     **10 %** (otherwise "uneven speed");
   - its time-weighted mean heart rate lies in the band (otherwise "outside the band").
4. The session gives a value when the counted blocks add up to at least **5 min**:
   speed = their distance ÷ their time (m/min, also shown as min/km); heart rate = time-weighted mean over their
   covered time.

Distance and heart-rate means are computed as in the speed-per-heart-rate sheet (straight lines between fixes, a
pair straddling an edge counted by time; a heart-rate value holds until the next valid value within 5 s). The view
lists, per session, how many minutes were left out and why. The 5 min minimum, ± 5 bpm and 10 % steadiness cutoff
are product conventions.

## Worked example (with a gap)

Active 0–20 min, 3.0 m/s throughout, fixes every 5 s except none between 18:00 and 19:00 (a 60 s GPS gap). Heart
rate every 5 s: 145 bpm, except 160 bpm from 16:00 to 16:55. Band 140–150 bpm (centre 145).

| Block (min) | Heart rate | Track | Outcome |
|---|---|---|---|
| 0–10 | – | – | warm-up, not counted |
| 10–16 (6 blocks) | 145 | covered | in band |
| 16–17 | 160 | covered | outside the band |
| 17–18 | 145 | covered (last fix at 18:00) | in band |
| 18–19 | 145 | 60 s without a fix | GPS break |
| 19–20 | 145 | covered (first fix at 19:00) | in band |

Counted: 8 blocks = 8 min, 8 × 180 m = **1440 m**, speed **180 m/min** = **5:33 min/km** (333.3 s/km), heart rate
**145 bpm**. Left out: 1 min outside the band, 1 min with a GPS break.

Further unit tests: a pause during the warm-up (warm-up counts active time; a minute without heart rate is left
out, giving exactly the 5 min minimum), a band nobody reached (too little time) and a session without track.

## Limits

The app checks sport, heart-rate band, GPS coverage and steadiness. For the conditions it cannot check, use the
same route and direction, or routes with a similar gradient, elevation and surface. Compare similar temperatures
and wind, similar equipment and a similar point in the session. A flat run and an uphill run can both give a value
without being comparable. Heart rate is averaged over a minute, so short swings can remain. Indoor sessions
without GPS give no value.

# Method sheet: recovery heart rate

Method sheet in the sense of spec 3.9 ("Erholungspuls"). Reference implementation: `core/training`
(`Recovery.kt`); the worked example below is the unit test `RecoveryTest.workedExample_byHand`. Background:
research report [01](../research/01-endurance-physiology.md), section 4.11.

| Part | Version | Constant |
|---|---|---|
| Recovery heart rate | 1 | `RecoveryParams.VERSION` |

## Procedure

During a recording, the live screen offers **"Erholungspuls messen (60 s)"**. It is voluntary.

1. The user picks posture (standing, sitting, lying, walking) and recovery (passive or active) on the live screen;
   default standing, passive.
2. Tapping the button defines the **end of load**: the session is paused at that moment (so the 60 s do not count
   as active time or load) and an event `RECOVERY_START` with posture and recovery is stored.
3. The screen counts down 60 s and vibrates at the end. The strap keeps recording heart rate during the pause.
4. Afterwards the user resumes or stops. Resuming, stopping or being interrupted before 60 s ends the measurement.
   The recorder saves through its normal journal and requests an immediate flush at the start and at 60 s.
   After a process death, stored samples can provide a result if the recorded recovery reached 60 s. An
   unfinished measurement ends when the session is marked interrupted.

The result is computed from the stored heart rate whenever the session is shown; nothing else is stored. While the
session is open and the 60 s have not passed, the session screen says "Die 60 s laufen noch" instead of a result or
"endete vorzeitig" (`EfficiencyRecoveryTest.openSessionWithinTheSixtySecondsIsStillRunningNotEndedEarly`).

**Signal at 60 s.** The vibration at the end uses the Android vibration usage *alarm* (`USAGE_ALARM`), not
*notification*. The user started a 60 s timer on purpose and usually has the phone locked in a pocket or on the
floor; Android drops or mutes notification vibrations in silent mode on many devices and under Do Not Disturb, while
alarm vibrations follow the alarm stream, which silent mode does not mute and Do Not Disturb lets through by
default. That is the same choice a clock app makes for its timer. The vibration is a single 400 ms pulse, only for
this user-started measurement; interval announcements keep their own usage. If the user also mutes alarms (alarm
volume 0 on some devices, or a Do Not Disturb rule that blocks alarms), there is no vibration and the screen still
shows the countdown and "fertig". This needs a device check (silent, vibrate-only and Do Not Disturb).

## Inputs and rule

| Input | Unit | Rule |
|---|---|---|
| End of load | UTC ms | the moment of the tap |
| Heart rate at the end | bpm | mean of the valid values received in [end − 5 s, end], at least 2 values |
| Heart rate 60 s later | bpm | mean of the valid values received in [end + 55 s, end + 60 s], at least 2 values |
| Posture, recovery | – | as chosen; shown with the result |

**Recovery heart rate = heart rate at the end − heart rate 60 s later**, in bpm. Without both values there is no
result ("kein Messpaar"). 5 s windows smooth single beats and the strap's update rhythm (product convention).

## Worked example (with a gap)

End of load at 100 s. Valid values: 149 (90 s), 150 (96 s), 152 (98 s), 154 (100 s), 130 (130 s), 121 (154 s),
120 (155 s), 118 (157 s), 116 (160 s), 110 (161 s). Between 100 s and 130 s and between 130 s and 154 s nothing
arrived (gaps); they do not matter, only the two windows do.

- At the end: window 95–100 s → 150, 152, 154 → **152 bpm** (149 at 90 s is outside).
- 60 s later: window 155–160 s → 120, 118, 116 → **118 bpm** (121 at 154 s and 110 at 161 s are outside).
- Recovery heart rate = 152 − 118 = **34 bpm**, standing, passive.

If the session stops at 130 s, there is no result. If it stops at 158 s, the two values at 155 s and 157 s still do
not form a result because recovery ended before 160 s.

## Limits

Recovery heart rate depends strongly on the effort before, posture, active or passive recovery and surroundings;
compare only like with like. Its meaning for training status is ambiguous (Daanen et al. 2012). The app makes no
health statement about it. Cole et al. used the decline from peak exercise to one minute after exercise. Athlete
uses the chosen end of load and the two averaging windows above. [Cole et al. 1999](https://www.nejm.org/doi/abs/10.1056/NEJM199910283411804).

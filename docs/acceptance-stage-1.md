# Stage 1 acceptance: device test protocol

Covers the acceptance criteria of stage 1 (spec 11) and early trials 3, 4 and 6 that need a real phone and strap.
Everything else is covered by unit tests (`./gradlew :core:plan:test :core:recording:test :core:backup:test
:app:testStableDebugUnitTest`).

## Setup

- Target: Pixel 8 Pro with GrapheneOS, Polar H10. Record for every run: Android/GrapheneOS build
  (`adb shell getprop ro.build.fingerprint`), app version (Profile → About), H10 firmware (Profile → Sensor).
- Build: a **stable debug** build (`./gradlew :app:assembleStableDebug`) so data can be read with `run-as`; repeat
  test 6 once with a signed release. Battery optimisation for the app at its default ("Optimised").
- PC with `adb`, `sqlite3`, Python 3.
- Helper to copy the database off the phone (debug build only):

  ```
  adb exec-out run-as malteish.athlete cat databases/athlete.db > athlete.db
  adb exec-out run-as malteish.athlete cat databases/athlete.db-wal > athlete.db-wal   # if it exists
  ```

  With a release build, make a backup instead and read `db/*.jsonl` from the ZIP.
- Phone clock and PC clock: note `adb shell date +%s` against the PC once per test, to compare times.

Each test below says what to record. Put results in a copy of this file under `docs/acceptance/` with date and
build, one table per test. A test passes only if every "expect" line holds.

## 1. Multi-hour session with strap loss and lock (spec 11; early trial 3)

1. Charge to 100 %. Strap on, outdoor running session with **Intervals** (e.g. warm-up 5 min, 20 × run 60 s /
   walk 90 s, cool-down 5 min) — about 1 h of program, then keep recording.
2. Lock the screen immediately. Phone in pocket. Do not unlock until step 5 except where stated.
3. At about 0:30 h take the strap off for 2 min, then put it on again. At about 1:15 h walk out of Bluetooth range
   (leave the phone, walk 50 m away) for 3 min. At about 1:45 h press **Pause** in the notification, wait 2 min,
   **Resume** there.
4. Keep going until at least **3 h** total.
5. Unlock, stop, enter exertion and note, open the session.

Record: start/stop times; for each strap loss the times from the session's event list (`SENSOR_LOST`,
`SENSOR_STREAMING`); whether the loss was announced once (vibration, tone/speech); whether every step change was
announced while locked (count missed ones); whether the notification on the lock screen showed step and countdown;
whether "voice installed" or "no voice" was shown on the start screen; HR gaps count and "time with valid heart
rate" from the detail page; number of RR values; ECG/ACC sample counts and file sizes.

Expect: recording never stopped; each strap loss is one gap in the HR curve and `––` live, no invented values;
after reconnection HR, RR, ECG and ACC flow again (sample counts keep growing — compare
`raw_stream.sample_count` with 130 × seconds for ECG, minus gaps); step announcements on time (±1 s) with the
screen locked; pause stopped the step clock and the step continued with the same remaining time after resume;
distance and track plausible (open in OsmAnd).

## 2. Storage and battery per hour (spec 11)

Run alongside test 1, or as a separate 2 h indoor session with strap.

1. Before start: Profile → Storage: note database and raw sizes. `adb shell dumpsys batterystats --reset`.
2. After each full hour: battery %, Profile → Storage values.
3. At the end: `adb shell dumpsys batterystats malteish.athlete > batterystats.txt` and the per-app battery use
   from Settings → Battery.

Record per hour: Δ database bytes, Δ raw bytes (ECG and ACC separately from the session's raw section), Δ battery %,
with screen-on time. Also the size of a backup of only this session (Data → Back up now on a phone with just this
session).

Expect: figures recorded (no fixed limit yet — the spec asks to measure). Flag if raw data exceed 50 MB/h or the
battery drops more than 10 %/h with the screen off.

## 3. Abort test: the 5-second promise (spec 5.2, 11; early trial 4)

Killing the process: `adb shell am crash malteish.athlete` (makes the app process crash like a real fault;
`am force-stop` is a deliberate stop and does not count). Note the kill time right before:
`adb shell 'echo $EPOCHREALTIME'`.

Run three variants, each with three kills spread over ≥ 10 min:

| Variant | Setup |
|---|---|
| a. Low data rate | Indoor, **no strap**, intervals running (only the 4 s heartbeat and step events are written) |
| b. Under load | Outdoor with strap (HR, RR, ECG 130 Hz, ACC 50 Hz, GPS 1 Hz), and a second app playing video |
| c. During compaction | Not testable yet: compaction of saved rows into blocks is not implemented. Record as open. |

After each kill: reopen the app. Today shows the interrupted session; tap **Continue**. After the last kill tap
**Finish** instead. Copy the database off the phone.

Measure per kill (times in ms, UTC):

```
sqlite3 athlete.db "SELECT type, utc_ms, detail FROM session_event WHERE session_id = '<id>' AND type IN ('INTERRUPTED','CONTINUE','STEP') ORDER BY seq"
sqlite3 athlete.db "SELECT MAX(utc_ms) FROM hr_sample WHERE session_id = '<id>' AND utc_ms < <kill_ms>"
```

and for raw data the last frame's `received_utc_ms` before the kill (`RawStreamCodec.read` on the copied
`files/raw/<id>/ecg.athraw`, e.g. via a scratch unit test).

Record: kill time; `INTERRUPTED` time (= last saved time); last saved HR, GPS fix, ECG frame times; whether the
interval program continued at the step and remaining time it had (compare the `STEP … resumed` detail with the
program).

Expect: kill time − last saved time ≤ 5 000 ms in every case (variant a: via `INTERRUPTED` time, which comes from
the heartbeat; b: for HR, GPS and ECG). The time between kill and **Continue** is a gap, not active time. The app
did not continue on its own.

## 4. Full storage (spec 5.2, 11)

1. Start an indoor session with strap.
2. Fill the internal storage: `adb shell dd if=/dev/zero of=/sdcard/Download/fill.bin bs=1M` until it stops with
   "No space left". Wait 30 s.
3. Delete the file: `adb shell rm /sdcard/Download/fill.bin`. Wait 30 s, stop the session.

Record: time from full storage to the "Recording interrupted" display and its vibration/announcement (screen
locked); the "last saved" time shown; whether `PERSIST_LATE` and `PERSIST_RECOVERED` appear in the events.

Expect: warning within about 5 s of the first failed save, noticeable with the screen locked; after space is freed
saving resumes by itself; values received while the disk was full are kept in memory and saved afterwards if the
process survived (no invented values, no lost values beyond the warning).

Then the backup side: with a backup folder on a nearly full medium (e.g. a USB stick via OTG, filled with
`dd` from the PC), tap **Back up now**. Expect "backup folder is full", the previous backup still present and still
shown as the last success.

## 5. Reboot (spec 5.2, 11)

1. Start an outdoor session with intervals and strap. After 10 min reboot the phone (power menu → Restart).
2. Unlock, do not open the app for 2 min. Then open it.

Record: what the notification shade shows after the reboot; what Today shows; event list of the session.

Expect: the app does not resume by itself after the reboot. Today offers continue or finish for the interrupted
session, with the last saved time. **Continue** starts a gap and the program at the step where active time
stopped. If daily backups are on: the job runs again only after the app was opened once (known limitation:
the job is re-scheduled at app start, not at boot).

## 6. Backup under faults and restore on a fresh install (spec 4, 11; early trial 6)

Prepare a mixed data set: one indoor session with strap (raw files), one outdoor interval session, one manual
session with distance, exertion and note, one correction that was taken back, a changed interval setup.

1. Data → choose a folder (e.g. one synced by Syncthing), switch on encryption with a passphrase, **Back up now**.
   Record file name, size, time; check the folder holds exactly one `.zip.enc`, no `.partial`.
2. Back up twice more. Expect only the newest two files of this channel remain.
3. **Access lost:** rename or delete the backup folder in the Files app, then **Back up now**. Expect
   "can no longer write to the backup folder", Today shows the backup hint, the last success is unchanged.
   Choose the folder again.
4. **Daily and overdue:** switch on daily backup; next day check a new file appeared without opening the app.
   Then set the phone's date 2 days ahead (or revoke access as in 3) and open the app: expect the hint on Today.
5. **Truncated file:** on the PC `head -c 100000 athlete-backup-….zip.enc > cut.zip.enc`, copy to the phone,
   Data → Choose backup file. Expect "file is incomplete", data unchanged. Repeat with a copy whose middle byte is
   changed (`printf '\x00' | dd of=bad.zip.enc bs=1 seek=50000 conv=notrunc`): expect "damaged".
6. **Wrong passphrase:** choose the good file, enter a wrong passphrase. Expect "passphrase does not match", asked
   again; nothing changed.
7. **Fresh install:** copy the good backup off the phone. Uninstall the app (`adb uninstall malteish.athlete`),
   install again, open Data → Choose backup file, enter the passphrase. Record the preview (sessions, space).
   Confirm; the app restarts.
8. Compare with the data from before: number of sessions, for each session start time, active time, distance,
   exertion, note, correction history (including the revoked one), HR sample count, RR count, ECG/ACC sample counts
   and raw file sizes (detail page), interval setup on the training screen, remembered strap. Export one GPX before
   and after and `diff` them.
9. **Older version:** restore a backup made with the previous release (schema 3) on the current app. Expect it to
   be migrated (sessions present, no manual flag, no corrections).
10. Restore while recording: start a session, try Data → Choose backup file. Expect it to be refused.

Record for each step: what was shown (screenshot), file names in the folder, the last-success line.

Expect: in steps 3–6 and 10 the current data are unchanged and the last good backup remains; in step 8 every
listed value is identical; step 9 succeeds. Also check that the encrypted file decrypts on the PC with the script
in [backup-format.md](formats/backup-format.md) (confirms the documented key derivation matches the phone's).

## 7. Intervals without strap, screen locked (spec 3.1, 5.2)

Indoor, no strap set up (Profile → Sensor → Forget), intervals 3 × (run 30 s / walk 30 s). Start, lock the screen
at once, phone on the table, music playing in another app.

Record: each announcement (speech or tone, vibration), timing against a stopwatch, whether music was lowered
during speech, the "voice" line on the start screen. Repeat once with a text-to-speech engine installed (e.g. an
offline engine from F-Droid) and once without any.

Expect: all six step changes and "intervals done" announced on time with the screen locked; without a voice,
tone and vibration still come; the session keeps recording after the program ends.

## 8. Pulse between screen ticks

1. Start indoor endurance recording with an H10. Watch the pulse and active time together for at least 30 seconds.
   With valid readings arriving each second the number should stay visible between updates and the time should stay
   in position. Repeat with zones configured.
2. Trigger reported contact loss, then restore contact. The number and zone should clear and return with a fresh
   reading. Repeat with a disconnect. If notifications stop silently, the first refresh at or after five seconds
   without a reading should show a missing pulse.
3. Compare the saved session with what the strap delivered. A gap must remain a gap in the recorded series.

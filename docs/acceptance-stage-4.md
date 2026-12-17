# Stage 4 acceptance

Device checks are pending. Record app build, Android build, H10 firmware and outcome for each run.
Use a test plan and recordings that can be removed after the check.

## H10 memory

1. Connect the H10 and open Endurance → Other options → H10 memory. With an empty strap, select cycling.
   Start on the strap. Wait for confirmation that the H10 is recording before leaving the phone behind.
2. Go out of range for several minutes. Close Athlete and reopen it while still disconnected. Return to range,
   reopen the memory panel and verify the original sport and start time. Stop the recording.
3. Interrupt the transfer by disconnecting. Reconnect and check memory again. If the import committed,
   open it. Otherwise retry. Verify one completed cycling session with the original local date, time zone,
   heart rate, duration and a single contribution to the plan week. No GPS, RR, ECG or accelerometer data
   should appear. Check heart-rate zones and the history after restarting Athlete.
4. Cancel removal and verify the strap still holds the session. Confirm removal and verify the strap is
   free and the local session still opens. Test live pulse and morning measurement again.
5. Check an occupied strap with an unrelated recording. Starting, stopping, importing and erasing must be
   unavailable. Check a running morning measurement and a live session also block memory actions.

The app persists the local start and sport before sending the command. The device identifier and the recording
identifier must both match. An unrecognised recording requires the corresponding start reference from the original installation or a matching backup. The app uses
the phone clock at the start command, with the time zone at that instant. BLE command latency can shift the
series slightly. Sample index 0 starts at that time. A series of 600 samples at one second spans 10 minutes.
A zero remains in the raw series as a gap. The end time is the first instant after the final sample interval.
The importer checks a one-second interval and stores the recording, samples, summary and week update in a
single transaction. Removal requires an explicit confirmation and a fresh comparison with the stored samples.

## Phase conditions and zones

1. Add manual and automatic conditions to both sides of a phase. Check an empty benchmark, a result
   exactly at the threshold and a weaker later result. Repeat with an upper bound. Change the protocol
   and verify the existing rule remains tied to its selected version. Reimport a plan with a missing
   benchmark and verify the condition is visibly open. See [benchmarks](methods/benchmarks.md).
2. Enter Friel running and cycling sets with LTHR 150. Check the different cutoffs and labels in
   preview, saved sets, live view and session detail against the [zone example](methods/hr-zones.md).
   Confirm the two-threshold model still produces three zones.
3. Check the existing field tests, session effort and load, recovery heart rate, drift, pace at similar
   heart rate, fallback goals and pause preview with a copy of the training plan. A strength session
   should allow entering effort without a strap.

# Inspecting a backup for recording faults

`tools/inspect` is a command-line tool for developers. It reads a full backup
([format](formats/backup-format.md)) and looks for faults in the recording chain: GPS, chest-strap connection,
the write-ahead journal and raw streams ([raw format](formats/raw-stream-format.md)), and the time bases. It is a
plain JVM program, not part of the app or the APK, and reuses the app's own code from `core/backup` (archive
checks, row decoding), `core/recording` (raw frame reader, distance filter, active time, heart-rate statistics,
corrections) and `core/hrv` (RR correction, morning analysis).

## Keep real data private

A backup holds personal health and location data. Put real backups only into the git-ignored `private/` folder
of the repository, for example `private/backups/`. The tool reads a backup from anywhere, but prints a reminder
when it is not inside a `private/` folder. It writes its report to `private/inspect/<backup name>/` of the
repository by default. It finds the repository from the current directory or from its own location, and requires
`--out` when it cannot. It unpacks the archive into a temporary folder inside the output folder and deletes it at
the end. Every write is checked to stay inside the output folder: ids from the archive that are not plain UUIDs
become hashed folder names, and symbolic links in the output folder are not followed. An output folder that is
itself a symbolic link is refused; a link among its existing parent folders is resolved once, and the report's
real location is printed. Cleanup deletes links as links and never follows them. Reports, JSON and CSV dumps contain
the same personal data as the backup: do not commit them, attach them to issues or paste them into pull requests.

## Run

Requires JDK 21 (see the main README).

```
./gradlew :tools:inspect:run --args="private/backups/athlete-backup-20251206-120000.zip"
./gradlew :tools:inspect:run --args="private/backups/athlete-backup-20251206-120000.zip --csv --session <session id>"
```

Or build a start script once and run it directly:

```
./gradlew :tools:inspect:installDist
tools/inspect/build/install/athlete-inspect/bin/athlete-inspect private/backups/athlete-backup-….zip --out private/inspect/run1
```

| Option | Meaning |
|---|---|
| `--out DIR` | output folder (default `<repository>/private/inspect/<backup name>/`) |
| `--csv` | also write `csv/`: findings, sessions, and per session events, heart rate with RR, GPS fixes with the distance filter's decision, raw frame timing |
| `--session ID` | examine only this session or morning measurement; archive checks always cover everything |
| `--passphrase-file FILE` / `--ask-passphrase` | for an encrypted backup (`.zip.enc`); without one the tool stops and asks for an unencrypted backup |

Exit status: 0 no errors, 1 errors found, 2 the backup could not be read at all (also a wrong passphrase). A damaged
archive, including a damaged encrypted chunk, still gives a report of the entries before the damage. Such a
report is marked **partial** at the top, with what was not recovered. Every check that reads an unrecovered or
damaged table or raw file is shown as "not evaluated" and raises no findings, because missing rows would look like
recording faults.

## Output

`report.md` for reading, `report.json` with the same content for scripts. Every finding has a severity (error,
warning, note), an area, a stable code, the session or measurement, a time, a description and possible causes.
The causes are candidates: the backup shows only what was saved, and often several explanations fit. In
particular, **a clean report cannot prove that the phone never lost data**: values lost before saving (the last
seconds before a process death), notifications the strap never sent and fixes the location service never
delivered leave no trace unless they show up as gaps in time or sequence numbers.

## What is checked

1. **Archive:** the app's strict check (`BackupArchiveReader`); then a tolerant pass that reads as far as the
   file goes: entry names, manifest, format and codec versions, size and SHA-256 of every entry, row counts against
   the manifest, row types, references between tables (the same as before a restore), raw files without a
   `raw_stream` row and the reverse, raw frame integrity.
2. **Sequence numbers and raw streams:** numbers are session-wide, so events, heart-rate rows, fixes and raw
   frames are merged before looking for gaps. Duplicate raw frames (a retried save repeats the raw append, which
   precedes the database commit), numbers used by two different items, `last_seq` against the highest stored
   number, and `raw_stream` frame, sample and byte counts against the archived file (backup creation keeps only the
   valid prefix of a damaged file). Large ECG files are streamed frame by frame (`RawStreamCodec.visit`).
3. **Time bases:** every item's wall time against its `CLOCK_ANCHOR` (synthetic events with `elapsed_ns = -1`
   are skipped), wall-clock jumps between anchors, reboots, times going backwards, items outside the session,
   receiver time of GPS fixes against the session clock, `PERSIST_LATE` events, heart-rate cadence and ECG/
   accelerometer sample rate against the channel settings in the file header.
4. **GPS:** each fix's fate in the distance filter (accepted, accuracy, speed, duplicate, paused; "paused" means
   outside every active span, including a fix taken before a pause but delivered after it), accuracy
   distribution, reception gaps over the filter's 15 s limit with their straight-line distance (inside active
   intervals and at their edges), acquisition time to the first fix of each recorder segment (a warning only
   above 120 s; silence before the first fix is not a reception gap), segments, and the distance of
   every filter version this build of `core/recording` implements. A session is examined with the filter version
   its stored summary used (summary algorithm 1 → filter 1, 2 → filter 2, in `TrackVersions`), else with the
   build's default. The track is rebuilt with the same core replay as the app (`TrackBuilder.fromStored`): fixes in
   delivery (sequence) order against active spans bounded by the sequence numbers of their opening and closing
   events, so a late fix is ignored without breaking the open segment.
5. **Heart rate and strap:** coverage of active time with valid values, dropouts (gaps inside each active
   interval, including its start and end) with nearby `SENSOR_LOST`; the time until the strap's first value in
   each recorder segment counts as acquisition (a warning only above 60 s after the start, continuation or
   `SENSOR_STREAMING`), not as a dropout;
   interruptions or late saves, reconnect times, RR intervals summed against receipt time, artefact rate from the
   RR correction, and continuity of the ECG and accelerometer sensor timestamps.
6. **Sessions:** stored state against the replayed events, orphaned sessions, interruptions and continuations,
   pauses, interval steps, and the stored summary against a recomputation with the filter of its algorithm version
   and distance corrections applied through core's `CorrectionLayer` (a distance correction in force wins, else
   the GPS distance, else a kept `RECORDED_DISTANCE_M`). Unknown versions, and versions whose filter this build
   lacks, are marked "not evaluated". A row with algorithm version 0 was invalidated by a correction and waits to
   be recalculated by the app: a note, not a mismatch. A recorded outdoor session without any stored fix keeps the
   non-zero distance of its old row while no distance correction is in force, as the app does; that distance is
   not compared. The summary formula itself (`SessionSummaries.summaryOf`) lives in `app/`, so the tool mirrors
   it; tests pin the mirror with rows built the app's way.
7. **Morning measurements:** window against the protocol, sequence and receipt gaps, contact, RR sum, and the
   stored result against a recomputation with the current method versions.

Thresholds are constants in `SessionInspector` (`tools/inspect`); tests build synthetic backups in code
(`SyntheticBackup`) with injected faults.

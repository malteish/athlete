# Inspecting a backup for recording faults

`tools/inspect` is a command-line tool for developers. It reads a full backup
([format](formats/backup-format.md)) and looks for faults in the recording chain: GPS, chest-strap connection,
the write-ahead journal and raw streams ([raw format](formats/raw-stream-format.md)), and the time bases. It is a
plain JVM program, not part of the app or the APK, and reuses the app's own code from `core/backup` (archive
checks, row decoding), `core/recording` (raw frame reader, distance filter, active time, heart-rate statistics,
corrections) and `core/hrv` (RR correction, morning analysis).

## Keep real data private

A backup holds personal health and location data. Put real backups only into the git-ignored `private/` folder
of the repository, for example `private/backups/`. The tool writes its report to `private/inspect/<backup name>/`
by default (relative to the current directory; `./gradlew … run` runs from the repository root), and unpacks the
archive into a temporary folder inside the output folder, deleted at the end. Reports, JSON and CSV dumps contain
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
| `--out DIR` | output folder (default `private/inspect/<backup name>/`) |
| `--csv` | also write `csv/`: findings, sessions, and per session events, heart rate with RR, GPS fixes with the distance filter's decision, raw frame timing |
| `--session ID` | examine only this session or morning measurement; archive checks always cover everything |
| `--passphrase-file FILE` / `--ask-passphrase` | for an encrypted backup (`.zip.enc`); without one the tool stops and asks for an unencrypted backup |

Exit status: 0 no errors, 1 errors found, 2 the backup could not be read at all.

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
4. **GPS:** each fix's fate in the distance filter (accepted, accuracy, speed, duplicate, paused), accuracy
   distribution, reception gaps over the filter's 15 s limit with their straight-line distance, time to first fix
   after every start and continuation, segments, and the distance of every filter version this build of
   `core/recording` offers (found at run time, so a newer version is compared as soon as it exists).
5. **Heart rate and strap:** coverage of active time with valid values, dropouts with nearby `SENSOR_LOST`,
   interruptions or late saves, reconnect times, RR intervals summed against receipt time, artefact rate from the
   RR correction, and continuity of the ECG and accelerometer sensor timestamps.
6. **Sessions:** stored state against the replayed events, orphaned sessions, interruptions and continuations,
   pauses, interval steps, and the stored summary against a recomputation (algorithm version 1, with distance
   corrections applied).
7. **Morning measurements:** window against the protocol, sequence and receipt gaps, contact, RR sum, and the
   stored result against a recomputation with the current method versions.

Thresholds are constants in `SessionInspector` (`tools/inspect`); tests build synthetic backups in code
(`SyntheticBackup`) with injected faults.

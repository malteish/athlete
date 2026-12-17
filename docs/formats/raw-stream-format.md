# Raw sensor data storage

How a recorded session keeps the chest strap's data (spec 5.1, 5.2 and 7, "Zeitreihen"). The reference
implementation is `core/recording` (`RawStreamCodec`) and `app/.../recording/RawStreamStore.kt`.

## Where what lives

| Data | Rate | Stored in | Why |
|---|---|---|---|
| Heart rate + RR intervals | ~1/s | Room table `hr_sample` | small, queried for charts and statistics |
| Location fixes | ~1/s | Room table `location_fix` | small, queried for distance and GPX |
| ECG | 130 Hz | file `files/raw/<session id>/ecg.athraw` | ~11,000 samples/min; one row per sample would bloat the database and its indices |
| Accelerometer | 50 Hz × 3 axes | file `files/raw/<session id>/acc.athraw` | same reason |

An [H10 memory import](../acceptance-stage-4.md) has `H10_MEMORY` in the START event detail.
Only heart rate is recorded at one-second intervals. RR and contact stay null. The sample at index i has
sequence i + 2, UTC time start + i × 1000 ms, and elapsed time i × 10⁹ ns relative to the recording start.
The phone clock at the start command supplies the time origin. There are no raw files or GPS fixes.

Each raw file has one row in the Room table `raw_stream` (channel, relative file name, codec, sensor
settings, frame/sample/byte counts), so the database knows what exists and the storage figure shown in the
app is measured, not estimated. Deleting a session deletes its directory.

All rows and raw frames of a session share one sequence number (`seq`), assigned on receipt. Every batch
is saved within 5 seconds of receipt (spec 5.2): raw frames are appended to their file and flushed first,
then the database rows and the `raw_stream` counters are written in one transaction.

## `hr_sample`

| Column | Meaning |
|---|---|
| `utc_ms`, `elapsed_ns` | receipt time (session clock / `SystemClock.elapsedRealtimeNanos`) |
| `bpm` | heart rate as reported by the strap |
| `rr_1024` | RR intervals that arrived with this value, unsigned 16-bit little-endian, unit 1/1024 s, as the strap sends them; `NULL` when none arrived |
| `contact` | skin contact as reported; `NULL` when the strap does not report it |

## File format `athraw/1`

All multi-byte fixed-width integers are little-endian.

```
magic         8 bytes   "ATHRAW1\n"
header_len    u32
header        header_len bytes, UTF-8, one "key=value" per line
frame*        repeated until end of file
```

Header keys: `channel` (`ecg` or `acc`), `codec` (`athraw/1`), `unit` (`uV` for ECG, `mG` for
accelerometer), and the sensor settings actually used: `sampleRateHz`, `resolutionBits`, and for the
accelerometer `rangeG` and `channels`. A reader must ignore unknown keys.

Each frame is one batch as delivered by the sensor library:

```
payload_len   u32
crc32         u32       CRC-32 (zlib polynomial) of the payload
payload       payload_len bytes
```

The payload is a sequence of LEB128 varints; "signed" values are zigzag-encoded first:

1. `seq` – session-wide sequence number
2. `received_elapsed_ns` (signed) – receipt time, `elapsedRealtimeNanos`
3. `received_utc_ms` – receipt time on the session clock
4. `n` – number of samples, `a` – number of axes (ECG 1, accelerometer 3: x, y, z)
5. sensor timestamps (signed): first value, first difference, then differences of differences.
   The timestamps are the sensor's own, in nanoseconds, unchanged (Polar documents them as counted
   from 2000-01-01 00:00 UTC; they are not converted).
6. per axis: first value, then successive differences (signed), in the header's `unit`.

**Missing values** are not encoded as sentinels: a gap is simply a gap between timestamps, and a
lost strap connection shows up as a `SENSOR_LOST` event in `session_event`. Data keep being stored
while a session is paused; the `PAUSE`/`RESUME` events in `session_event` say which parts were paused.

**Damage handling:** frames are append-only and self-contained. A frame whose length runs past the end of
the file, whose checksum does not match or whose payload does not decode is a torn write from a process
death; readers stop there and keep everything before it. On reopening, the app truncates the file to the
last valid frame. A frame whose `seq` was already seen (a save retried after a failed database write) is
skipped.

## Accelerometer settings

The spec leaves the rate to an experiment. Until that experiment is done, the app requests **50 Hz,
±8 g** with the highest offered resolution: 50 Hz is enough to see steps and cadence, ±8 g avoids clipping
on foot strikes, and the storage cost is about a quarter of the H10's 200 Hz. If the strap does not offer
the preferred value, the highest offered one is used; the header always records what was actually used.
ECG uses the strap's maximum setting (130 Hz on the H10).

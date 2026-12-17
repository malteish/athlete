# Full backup format

The only export with a complete round trip (spec 4). Reference implementation: `core/backup`
(`BackupArchiveWriter`, `BackupArchiveReader`, `BackupEncryption`, `RowCodec`) and
`app/.../backup/` (`DatabaseDump`, `BackupManager`, `RestoreSwitch`).

## File names

`athlete-backup-YYYYMMDD-HHMMSS.zip` (time in UTC), or `.zip.enc` when encrypted. The nightly channel writes
`athlete-nightly-backup-…`, so both channels can share one folder without pruning each other's files. While a
backup is written and checked it is named `….partial`; only a checked file gets its final name.

## Layers

```
[ athlete-enc/1 ]            optional, see "Encryption"
  ZIP (deflate)
    db/<table>.jsonl         one file per database table
    raw/<session id>/<channel>.athraw   raw sensor files, unchanged (raw-stream-format.md)
    manifest.json            always the last entry
```

No other entry names are allowed. A reader accepts exactly these patterns and nothing else:

```
manifest.json
db/[a-z_][a-z0-9_]{0,63}\.jsonl
raw/[0-9a-f-]{36}/[a-z0-9_]{1,32}\.athraw
```

The archive has no comment, so its last 22 bytes are the ZIP end-of-central-directory record.

## `manifest.json`

```json
{
  "format": "athlete-backup",
  "formatVersion": 1,
  "createdUtcMs": 1765443600000,
  "app": { "applicationId": "malteish.athlete", "versionName": "0.2.0", "versionCode": 3 },
  "database": {
    "schemaVersion": 4,
    "tables": [
      {
        "name": "session",
        "createSql": "CREATE TABLE `session` (…)",
        "indexSql": ["CREATE INDEX `index_session_start_utc_ms` ON `session` (`start_utc_ms`)"],
        "columns": [ { "name": "id", "type": "TEXT" }, … ],
        "rows": 12,
        "file": "db/session.jsonl"
      }
    ]
  },
  "codecs": { "rows": "jsonl/1", "raw": "athraw/1" },
  "files": [ { "path": "db/session.jsonl", "bytes": 5120, "sha256": "…" }, … ]
}
```

- `schemaVersion` is SQLite's `user_version`, i.e. the Room schema version (`app/schemas/`).
- `tables` holds every table of the database, including Room's `room_master_table`, with the statements SQLite
  stored for it. Those statements describe the export. In-app restore uses the Room schema and identity for that
  version bundled with Athlete.
- `files` lists every entry except the manifest itself, with its unpacked size and SHA-256 (lowercase hex).
- Readers ignore unknown keys. A different `format`, a `formatVersion` other than 1 or an unknown codec is refused.

## Rows: codec `jsonl/1`

UTF-8, one JSON object per line, keyed by column name, in `rowid` order. Values by the column's declared type:

| SQLite value | JSON |
|---|---|
| NULL | `null` |
| INTEGER | number (64-bit), written as a whole number: digits with an optional minus, no fraction or exponent |
| REAL | number, shortest form that reads back to the same double |
| TEXT | string |
| BLOB | string, Base64 (RFC 4648, with padding) |

Example (`hr_sample`, RR intervals as unsigned 16-bit little-endian in 1/1024 s):

```
{"session_id":"0194f7a0-…","seq":2,"utc_ms":1765000001000,"elapsed_ns":1,"bpm":131,"rr_1024":"AP8EAg==","contact":null}
```

Every line must have exactly the table's columns. The number of lines must equal `rows`.

## Encryption: `athlete-enc/1`

Optional; the whole ZIP is the plaintext. All integers big-endian.

```
magic        8 bytes   "ATHENC1\n"
kdf          u8        1 = PBKDF2-HMAC-SHA256
iterations   u32       600000 when written by the app
salt_len     u8        16
salt         salt_len bytes, random per file
chunk_size   u32       65536
key_check    16 bytes
chunk*       AES-256-GCM ciphertext + 16-byte tag per chunk
```

Key derivation: PBKDF2-HMAC-SHA256(passphrase as UTF-8, salt, iterations) → 64 bytes. Bytes 0–31 are the AES key,
bytes 32–63 the check key. `key_check` = first 16 bytes of HMAC-SHA256(check key, ASCII
`athlete-enc/1 key check`); a reader compares it first and so reports a wrong passphrase before reading content.

Chunks: the plaintext is cut into pieces of `chunk_size` bytes; only the last may be shorter (or empty). Chunk *i*
(from 0) is encrypted with nonce = 11-byte big-endian *i* followed by one byte that is 1 for the last chunk and 0
otherwise, and with the header (all bytes before the first chunk) as additional authenticated data. Since the key
is unique per file (random salt), nonces never repeat. A file cut at a chunk boundary lacks a chunk marked as last
and is rejected as incomplete; reordered or altered chunks fail authentication.

To decrypt by hand, save the following as `decrypt.py` and run `python3 decrypt.py input.zip.enc output.zip`.
It uses Python's `cryptography` package and prompts for the passphrase.

```python
import getpass
import hashlib
import hmac
from pathlib import Path
import struct
import sys
from tempfile import TemporaryDirectory

from cryptography.hazmat.primitives.ciphers.aead import AESGCM


def read_exact(source, size):
    value = source.read(size)
    if len(value) != size:
        raise ValueError("incomplete encryption header")
    return value


source_path, output_path = map(Path, sys.argv[1:])
with source_path.open("rb") as source:
    prefix = read_exact(source, 14)
    magic, kdf, iterations, salt_size = struct.unpack(">8sBIB", prefix)
    if magic != b"ATHENC1\n" or kdf != 1:
        raise ValueError("unsupported encryption format")
    if not 1 <= iterations <= 10_000_000 or not 8 <= salt_size <= 64:
        raise ValueError("invalid key derivation parameters")
    salt = read_exact(source, salt_size)
    chunk_bytes = read_exact(source, 4)
    chunk_size, = struct.unpack(">I", chunk_bytes)
    if not 1024 <= chunk_size <= 16 << 20:
        raise ValueError("invalid chunk size")
    check = read_exact(source, 16)
    header = prefix + salt + chunk_bytes + check
    passphrase = getpass.getpass().encode("utf-8")
    keys = hashlib.pbkdf2_hmac("sha256", passphrase, salt, iterations, 64)
    expected = hmac.digest(keys[32:], b"athlete-enc/1 key check", "sha256")[:16]
    if not hmac.compare_digest(check, expected):
        raise ValueError("wrong passphrase or damaged header")
    aes = AESGCM(keys[:32])
    with TemporaryDirectory(dir=output_path.absolute().parent) as directory:
        temporary = Path(directory) / "backup.zip"
        with temporary.open("wb") as output:
            counter = 0
            while True:
                sealed = source.read(chunk_size + 16)
                if len(sealed) < 16:
                    raise ValueError("missing or incomplete final chunk")
                final = not source.peek(1)
                nonce = counter.to_bytes(11, "big") + bytes([final])
                output.write(aes.decrypt(nonce, sealed, header))
                if final:
                    break
                counter += 1
        temporary.replace(output_path)
```

## Writing (spec 4, Sicherung)

1. Not while a session records (the run waits and is retried).
2. `VACUUM INTO` a snapshot of the database in the app cache: a consistent state, independent of later writes.
   The recording check, database snapshot and raw file limits are taken under the same lock as recording starts
   and continuations. Raw frames are flushed before their byte counts are committed. If a file differs from its
   committed size or has no database row, check its frames and capture only the valid prefix. This keeps complete
   frames left by an interrupted write and excludes any incomplete tail. A file damaged before the backup (shorter than
   its committed byte count after a power loss, or with a half-written frame inside) is copied up to its last valid
   frame, the part every reader sees; failing would block all later backups. A committed file that is missing or has
   no valid header fails the backup, because a restore would refuse it.
3. Write `db/*.jsonl` from the snapshot, then the raw files of the sessions in the snapshot, each only up to the
   limit from step 2, then the manifest, as `….partial` into the chosen folder (storage access framework).
   Starts and continuations can proceed during this step. A continuation can cut a torn tail and append new frames
   beyond the captured prefix. If a file goes missing or the copy ends before the captured limit, the backup fails.
4. Open the written file again and read it completely with all checks below; the manifest read back must equal
   the one written.
5. Only then rename to the final name and record time, folder, file name and size as the last success.
6. Delete this channel's older backups beyond the newest two, and `….partial` leftovers. A failed run deletes only
   its own partial file, so the last good backup is never displaced.

## Reading and restoring (spec 4, Wiederherstellung)

Checks while reading: entry names against the patterns above; at most 100 000 entries; at most 32 GiB unpacked in
total, counted while unpacking (sizes in ZIP headers are not trusted); manifest and each JSONL row at most 16 MiB;
no duplicate
entries; every entry's size and SHA-256 equal the manifest; the manifest lists exactly the entries present; the
ZIP ends with its end record.

1. **Preview pass:** the file is read once without writing anything. Shown: creation time, app, schema version,
   number of sessions, space needed (unpacked size plus the size of the rows, plus 20 MB) and free space, and
   whether existing data will be replaced. A schema version newer than the app's is refused here.
2. **Staging pass** after confirmation: the file is read again and unpacked into `files/restore/staged/`; each
   entry is stopped as soon as it exceeds its size from the preview pass. The manifest and the encryption mode
   must match the preview. Staging waits for any recording being started and refuses an active session,
   morning measurement or strength workout. Reserving the staging directory blocks new recordings until
   the restore is switched in or staging fails. The bundled versioned Room schema supplies the tables, indices and Room identity.
   Application table rows are loaded in one transaction, row counts compared, and `user_version` set. References are checked: every row with a
   `session_id` points to a session, every strength entry, set and correction to its workout (`workout_id`), every
   strength set to its entry and every template line to its template, plan keys, remembered documents and stored
   plan weeks to a plan with revisions, and every `raw_stream.file_name` names a
   verified raw archive entry. Then Room opens the staged database,
   which runs the migrations of an older schema and validates the result.
3. A `READY` marker is written and the app restarts. At the next process start, before anything opens the
   database, the current database and raw files are moved aside, the staged ones moved in, then the old ones
   deleted. Each step is a rename and is skipped when done, so a process death in between is completed at the
   following start. A failed rename preserves `READY` and stops startup before Room opens; the next start
   retries the remaining moves. Without `READY`, leftovers of an aborted staging are cleaned up.

A wrong passphrase, a cut-off or damaged file, too little space or an unknown version stop before step 3; the
current data are not touched. Restoring replaces everything; merging two data sets is not supported (spec 4,
Ausbau).

Not in a backup: the backup settings themselves (folder permission, daily schedule, stored passphrase), which are
tied to the phone, and caches such as exported GPX files. Everything in the database is included, also settings
like the last interval setup and the remembered strap. A backup always holds every value; whether HRV values are
shown on screen (the eye icon, spec 3.11) is a SharedPreferences setting of the device, not part of the backup, and a
restore does not touch it. Schema version 10 added the blind-mode columns of `morning_measurement`, schema version 11
its feeling-rating columns (`feeling` and `blind_feeling`: an integer 1–5, or NULL for no rating;
`blind_feeling_utc_ms` and `feeling_edited_utc_ms`: times in UTC milliseconds, or NULL). Since the blind mode was
dropped (after v0.7.1) these columns other than `note` and `feeling` – `blind_period`, `blind_note`,
`blind_note_utc_ms`, `note_edited_utc_ms`, `blind_feeling`, `blind_feeling_utc_ms`, `feeling_edited_utc_ms` – are
legacy and unused: still in the schema and in every backup, restored as they are, null on new rows, read by nothing.
The old `hrv_blind_mode` row of the `setting` table is likewise restored as it is and no longer read. A restore refuses a backup
whose `feeling` or `blind_feeling` holds anything else (another number, a fraction, or a number written as text);
more generally, an INTEGER or REAL column must hold a JSON number, never a string, and an INTEGER column a whole-number
token (so `50000000000000001e-16` is refused, not rounded to 5); a REAL column also accepts a whole-number token such
as `2`. A backup of an older version is
migrated as usual, `formatVersion` stays 1.

The `setting` entry `h10.start.<device ID>` retains the most recent H10 recording reference for that strap.
It stores the session UUIDv7 generated at start, the sport name and the IANA time zone, separated by vertical
bars. The start time is the UUID timestamp. A backup includes the reference and any sessions already imported.
It cannot include samples that still reside only on the strap. Restoring a backup from before the start can
therefore leave an unrecognised recording on the strap. Athlete leaves that recording untouched.

Schema version 13 adds the nullable `strength_entry.source_entry_id`. It selects the comparison exercise when repeating
a workout. Existing entries have no selection. If the source is gone the usual most recent comparison applies.

Schema version 12 (weekly quotas, decided 2026-12-13) added `plan_link.target_type` (`session` or `quota`; links of
an older backup become `session`) and the table `plan_week`: one row per finished week of a plan. Its `content`
(JSON) is the record of that week, and the source of its quota totals and of its weekly balance (spec 3.4 says what
the app still takes from the current plan, such as week type and phase, or from the target pinned to a workout):
`planId`, `start`, `end`, the
quotas it asked for with their wording and template name, `counts` (each workout that counted: `kind`, `id`,
`localDate`, the quota's internal ID and `countedBy`), `pausedDays`, `notOwed` (quotas a workout was assigned to that
no longer applied that week) and `sessions` (the dated sessions due in the week: `key`, `internalId`, `localDate`,
the session as planned or as pinned, `completed`, and `doneKind`/`doneId` of the workout that completed it).

Where counts live: the counts of a stored week are in its `content`, also the automatic ones. `plan_link` holds links
to dated sessions and quotas: what the user started from or assigned, revoked rows for "do not count", and, outside
stored weeks, the automatic counts of the running week, which the app writes as links (`countedBy` `automatic`)
before every plan change so that no change moves them. When that week is stored later, those counts are copied into
its `content`; the link rows stay. Deleting a plan deletes its `plan_week` rows and every `plan_link` row with its
`plan_id`.

Before writing a backup the app stores every week that has ended; if that fails, no backup is written. A backup is
the only way this history travels: a plan export carries the current plan only. The migration from version 11 to 12
also removes `plan_link` rows whose workout no longer exists.

A restore refuses a backup where a `plan_week` row does not belong to a plan with revisions, where weeks of one plan
overlap, where `content` cannot be read or names another plan, start or end than its row, where a week is longer than
seven days or a count, dated session or paused day lies outside it, where a count names a quota the week does not
have or a workout is counted twice, where a stored week counts or completes a session with a workout that does not
exist or is not finished, where one workout is claimed by two stored weeks (of the same or another plan), where a
`plan_link` names a workout that does not exist, or where a workout has more than one link in force. The app runs the
same check on the data it is about to write before every backup: a backup that a restore would refuse is not
written, not reported as made, and no older backup is removed for it. `formatVersion` stays 1.

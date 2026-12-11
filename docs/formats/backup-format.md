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
  stored for it. Restoring needs no knowledge of the entities.
- `files` lists every entry except the manifest itself, with its unpacked size and SHA-256 (lowercase hex).
- Readers ignore unknown keys. A different `format`, a `formatVersion` other than 1 or an unknown codec is refused.

## Rows: codec `jsonl/1`

UTF-8, one JSON object per line, keyed by column name, in `rowid` order. Values by the column's declared type:

| SQLite value | JSON |
|---|---|
| NULL | `null` |
| INTEGER | number (64-bit) |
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

To decrypt by hand, e.g. in Python with `cryptography`:

```python
import hashlib, hmac, struct
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
data = open("athlete-backup-….zip.enc", "rb").read()
it, = struct.unpack(">I", data[9:13]); sl = data[13]; salt = data[14:14+sl]
chunk, = struct.unpack(">I", data[14+sl:18+sl]); head = data[:34+sl]
k = hashlib.pbkdf2_hmac("sha256", b"passphrase", salt, it, 64)
assert hmac.new(k[32:], b"athlete-enc/1 key check", "sha256").digest()[:16] == data[18+sl:34+sl]
body, out, i = data[34+sl:], b"", 0
while body:
    part, body = body[:chunk+16], body[chunk+16:]
    out += AESGCM(k[:32]).decrypt(i.to_bytes(11, "big") + bytes([0 if body else 1]), part, head); i += 1
open("backup.zip", "wb").write(out)
```

## Writing (spec 4, Sicherung)

1. Not while a session records (the run waits and is retried).
2. `VACUUM INTO` a snapshot of the database in the app cache: a consistent state, independent of later writes.
3. Write `db/*.jsonl` from the snapshot, then the raw files of the sessions in the snapshot, then the manifest,
   as `….partial` into the chosen folder (storage access framework).
4. Open the written file again and read it completely with all checks below; the manifest read back must equal
   the one written.
5. Only then rename to the final name and record time, folder, file name and size as the last success.
6. Delete this channel's older backups beyond the newest two, and `….partial` leftovers. A failed run deletes only
   its own partial file, so the last good backup is never displaced.

## Reading and restoring (spec 4, Wiederherstellung)

Checks while reading: entry names against the patterns above; at most 100 000 entries; at most 32 GiB unpacked in
total, counted while unpacking (sizes in ZIP headers are not trusted); manifest at most 16 MiB; no duplicate
entries; every entry's size and SHA-256 equal the manifest; the manifest lists exactly the entries present; the
ZIP ends with its end record.

1. **Preview pass:** the file is read once without writing anything. Shown: creation time, app, schema version,
   number of sessions, space needed (unpacked size plus the size of the rows, plus 20 MB) and free space, and
   whether existing data will be replaced. A schema version newer than the app's is refused here.
2. **Staging pass** after confirmation: the file is read again and unpacked into `files/restore/staged/`; each
   entry is stopped as soon as it exceeds its size from the preview pass. The tables are created from `createSql`,
   filled in one transaction, row counts compared, `user_version` set. References are checked: every row with a
   `session_id` points to a session, every strength entry, set and correction to its workout (`workout_id`), every
   strength set to its entry and every template line to its template, and every `raw_stream.file_name` exists. Then Room opens the staged database,
   which runs the migrations of an older schema and validates the result.
3. A `READY` marker is written and the app restarts. At the next process start, before anything opens the
   database, the current database and raw files are moved aside, the staged ones moved in, then the old ones
   deleted. Each step is a rename and is skipped when done, so a process death in between is completed at the
   following start. Without `READY`, leftovers of an aborted staging are deleted and nothing else changes.

A wrong passphrase, a cut-off or damaged file, too little space or an unknown version stop before step 3; the
current data are not touched. Restoring replaces everything; merging two data sets is not supported (spec 4,
Ausbau).

Not in a backup: the backup settings themselves (folder permission, daily schedule, stored passphrase), which are
tied to the phone, and caches such as exported GPX files. Everything in the database is included, also settings
like the last interval setup and the remembered strap.

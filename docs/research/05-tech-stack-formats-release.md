# 05 — Tech stack, data architecture, file formats, reusable OSS, build & release

Status: research input for the first specification. As of 2026-12-08.

Evidence tags used throughout:

- **[V]** verified in this session against a primary source (release page, Maven metadata, repo API, licence text).
- **[K]** established knowledge, not re-checked in this session. Low risk, but check before you rely on it.
- **[U]** unverified or uncertain. Treat as a hypothesis and check during implementation.

Other strands cover physiology (01–03), BLE, Polar and GrapheneOS (04) and UI (06). This report stays consistent with 04: **own GATT implementation, no Polar BLE SDK, no `INTERNET` permission**. That constraint drives several decisions below, most importantly the licence.

---

## 0. TL;DR

| Topic | Recommendation | Runner-up |
|---|---|---|
| Framework | **Native Kotlin + Jetpack Compose**, single Android app. Domain and algorithm modules are pure Kotlin (KMP-ready). | Kotlin Multiplatform + Compose Multiplatform, only if a desktop analysis client becomes a goal |
| Toolchain | Kotlin **2.4.21** at bootstrap, then **2.5.x** (2.5.0 released 2026-12-02) once CI is green. AGP **9.5.3**, Gradle **9.9.x**, JDK 21 (Temurin), KSP **2.3.15**, Compose BOM **2026.12.00** | — |
| SDK levels | compileSdk/targetSdk **37** (Android 17), **minSdk 34** | targetSdk 36 if Android 17 behaviour changes block you |
| Architecture | Multi-module: `core:model`, `core:analysis`, `core:formats` (pure JVM) + `core:sensors`, `core:recording`, `core:data`, `core:backup`, `feature:*`, `app`. UDF with ViewModel + `StateFlow`, coroutines/Flow everywhere. | — |
| DI | **Hilt 2.61**. The graph is validated at compile time, which catches agent mistakes at build time. | Metro 1.6.x, or manual DI |
| Persistence | **Room 3.0.x** (`androidx.room3`) on the **bundled SQLite driver** (`androidx.sqlite:sqlite-bundled` 2.7.1). Time series are stored as **chunked, delta-encoded BLOBs**; ECG/ACC go in per-session files. No SQLCipher; backups can be encrypted instead. | SQLDelight 2.4.1 |
| Activity export | **FIT** (own encoder, with HRV/RR messages), **GPX 1.1 + Garmin TrackPointExtension v2**, **TCX**, **CSV**, plus plain RR `.txt` for Kubios | — |
| FIT library | **Write our own FIT codec.** The Garmin FIT SDK licence forbids distribution under copyleft and is proprietary [V]. | Garmin SDK in CI tests only, as an oracle |
| Backup | Versioned **ZIP archive**: `manifest.json` + JSONL entities + binary/CSV series + settings + JSON Schemas. Scheduled via WorkManager to a SAF folder (works with Syncthing). Optional passphrase encryption. | Raw `VACUUM INTO` SQLite snapshot as an expert option |
| Charts | **Vico 3.4.0** (Apache-2.0) for standard charts. **Custom Compose `Canvas`** for dense time series, Poincaré, heatmaps and calendars. | KoalaPlot 0.13.0 (MIT) |
| Maps | **Track rendering without a basemap** (own Canvas, Web-Mercator). Optional **MapLibre Android 13.8.0** with an **offline PMTiles** extract chosen by the user. No online tiles in the default build. | Mapsforge 0.25 (LGPL-3.0) + `.map` files |
| Licence | **GPL-3.0-or-later** | Apache-2.0, only if a proprietary SDK (Polar/Garmin) must be linked |
| Fork vs build | **Build from scratch.** Borrow ideas and code from OpenTracks (Apache-2.0) and FitoTrack/openScale (GPL-3.0), and use FatMaxxer and NeuroKit2 as algorithm oracles. | Fork OpenTracks: rejected (Java/Views, no HRV, no strength) |
| CI/CD | GitHub Actions: `ci.yml` (lint, ktlint, unit, Robolectric, Roborazzi, manifest guard), `emulator.yml` (scheduled), `nightly.yml` (pre-release, separate appId), `release.yml` (tag → signed APK, SHA256SUMS, SBOM, build-provenance attestation). Actions pinned by SHA; Renovate for updates. | Dependabot |
| Obtainium | One APK asset per release (arm64-v8a). Tag `vX.Y.Z` = versionName `X.Y.Z`. Nightlies are pre-releases with applicationId `….nightly`. Publish the certificate SHA-256 and an `obtainium://app/…` link in the README. | — |
| i18n | `values/` (en) + `values-de/`, per-app language (`generateLocaleConfig`). SI units internally; format with ICU `NumberFormatter`/`MeasureFormat` and `java.time`. Exports are locale-invariant. | — |

---

## 1. Framework choice

### 1.1 Comparison

| Criterion | Native Kotlin + Compose | Flutter | KMP + Compose Multiplatform | React Native |
|---|---|---|---|---|
| BLE reliability and foreground services (FGS) | Direct access to `BluetoothGatt`, `CompanionDeviceManager` and FGS types `connectedDevice\|location\|health`. No bridge. | BLE via plugins (flutter_blue_plus, flutter_reactive_ble). FGS needs a plugin or your own Kotlin. Background isolates add complexity. Recording-critical code ends up in Kotlin anyway. | Android source set is native Kotlin, same as the left column. Shared code adds nothing for an Android-only app. | Bridge-based BLE (react-native-ble-plx). FGS via native modules. Weakest option. |
| No Play Services | Trivial (AndroidX only). | Fine, but plugins sometimes pull in `play-services-location`. You have to audit them. | Same as native. | Same audit problem as Flutter. |
| Charting | Vico, KoalaPlot, Canvas (§5) | fl_chart (strong) | KoalaPlot, Vico (both KMP) | Victory, Skia-based |
| Maps | MapLibre Android, maplibre-compose, Mapsforge | flutter_map (excellent offline story), maplibre_gl | maplibre-compose (KMP) | maplibre-react-native |
| Long-term maintenance | One language, Google's first-party toolkit, AndroidX stability guarantees | Two languages (Dart + Kotlin for the platform layer), plus plugin churn | KMP is stable, but CMP-specific libraries are younger | Highest churn |
| Build reproducibility | Gradle + dependency verification, a known path (OpenTracks has reproducible builds [V]) | Flutter engine binaries are harder to reproduce | As native, plus Kotlin/Native toolchains if iOS is added | npm supply chain |
| AI-agent development and testing without a device | **Best.** Pure-JVM unit tests, Robolectric for Android APIs and Compose UI, Roborazzi/Paparazzi JVM screenshot tests, emulator in CI. Agents have abundant training data. | Good widget tests in the Dart VM, but the platform layer still needs Android tests. Two test stacks. | Same as native for Android, plus a commonTest overhead | Weak |

### 1.2 Recommendation

**Native Kotlin + Jetpack Compose.** The hard parts of this app are a 2-hour foreground recording service with BLE and GPS, background survival on GrapheneOS, and local data. These are Android-platform problems, and every cross-platform framework pushes them back into Kotlin. Keeping `core:model`, `core:analysis` and `core:formats` as **pure Kotlin/JVM** modules keeps the door open to KMP (for example, a desktop analysis app) without paying for it now.

**Runner-up:** KMP + Compose Multiplatform. Choose it only if a desktop or web companion is an explicit goal.

### 1.3 Versions (checked 2026-12-08)

| Component | Version | Source |
|---|---|---|
| Kotlin | 2.5.0 (2026-12-02); 2.4.21 (2026-10-08) is the latest 2.4.x | [V] kotlinlang.org/docs/releases.html |
| Android Gradle Plugin | 9.5.3 (needs Gradle ≥ 9.6.0 and JDK ≥ 17; max API 37) | [V] developer.android.com AGP 9.5 release notes, Google Maven |
| Gradle | 9.9.3 current | [V] services.gradle.org |
| KSP | 2.3.15 (KSP2 is versioned independently of Kotlin since 2.3.x) | [V] github.com/google/ksp releases; [K] decoupling |
| Compose BOM | 2026.12.00 (foundation 1.13.1, material3 1.5.0) | [V] Google Maven, BOM mapping page |
| Navigation 3 | 1.2.2 | [V] Google Maven |
| Lifecycle | 2.11.1 | [V] |
| Room 3 | 3.0.3 stable (`androidx.room3`); 3.1.0-alpha04 | [V] Room 3 release notes |
| androidx.sqlite bundled | 2.7.1 | [V] |
| DataStore | 1.3.0 | [V] |
| WorkManager | 2.12.0 | [V] |
| Hilt | 2.61 | [V] Maven Central |
| kotlinx.coroutines | 1.11.0 | [V] |
| kotlinx.serialization | 1.13.0 | [V] |
| Robolectric | 4.18.1 | [V] |
| Roborazzi | 1.81.0 | [V] |
| Vico | 3.4.0 (released 28 Nov 2026) | [V] GitHub releases + Maven |
| MapLibre Android | 13.8.0 (2026-11-26); separate `2026.11.2-globe` line | [V] GitHub releases, Maven |
| maplibre-compose | 0.21.0 (BSD-3, pre-1.0) | [V] |
| Health Connect client | 1.1.0 stable, 1.2.0-alpha06 | [V] Google Maven |

**Pinning advice.** Kotlin 2.5.0 is six days old, and Room 3's latest alpha already references it [V]. Start on **2.4.21** with the matching KSP. Let Renovate propose 2.5.x, and merge it when the full CI (including KSP/Hilt/Room codegen) is green. The Compose compiler version follows the Kotlin version, since it is not in the BOM [V].

**SDK levels.** Use compileSdk/targetSdk **37**: the Android 17 behaviour-change docs exist and AGP 9.2+ supports API 37 [V]. Use **minSdk 34** (Android 14): the Pixel 8 Pro shipped with it, FGS types are mandatory, and Health Connect is a framework module from Android 14. Report 04 also allows 33 or 34; 34 removes compat branches. Check whether the Android 17 restrictions on background audio affect voice cues (see 04/06).

---

## 2. Architecture

### 2.1 Module layout

```
build-logic/                 Gradle convention plugins (android-lib, jvm-lib, compose, hilt, room, test)
gradle/libs.versions.toml    single version catalog (Renovate-managed)

core/model        (Kotlin/JVM)  Ids (UUIDv7), units (SI), Instant/zone handling, domain entities:
                                Session, Stream, Lap, StrengthWorkout, Set, Exercise, Plan, Goal, TestResult,
                                DailyMetric, SleepSession. No Android imports.
core/analysis     (Kotlin/JVM)  HRV time and frequency domain, artefact correction (Lipponen–Tarvainen), DFA-α1,
                                Poincaré, HR zones, TRIMP/hrTSS, CTL/ATL/TSB (EWMA), e1RM, volume/tonnage,
                                GPS smoothing, distance, elevation gain, pace, LTTB down-sampling.
                                Each algorithm carries an ALGO_VERSION.
core/formats      (Kotlin/JVM)  FIT codec, GPX/TCX writer+reader, CSV, RR-txt, backup archive (JSON Schemas),
                                importers (Strava/Garmin/Polar export, Strong/Hevy CSV). Uses kotlinx.serialization,
                                kotlinx-io or Okio, kxml2 (the XmlPullParser implementation Android ships).
core/series       (Kotlin/JVM)  Stream codecs: delta + zigzag + varint, optional Deflate; chunking; resampling.
core/sensors      (Android)     SensorSource interface plus implementations: BLE HRS (0x180D), Polar PMD (ECG/ACC),
                                CSC/RSC/power later, phone GPS (LocationManager, no fused provider),
                                barometer, **SimulatedSource / ReplaySource** (plays back recorded sessions).
core/recording    (Android)     Foreground service shell around a pure-Kotlin RecordingStateMachine
                                (states: idle → connecting → recording ⇄ paused → finalizing).
                                Flushes chunks every 15 s; recovers after process death.
core/data         (Android/KMP-ready) Room 3 DB, DAOs, repositories, migrations, schema JSON in VCS.
core/backup       (Android)     Export/import orchestration, SAF folder handling, WorkManager scheduled backups.
core/settings     (Android)     DataStore (JSON via kotlinx.serialization), settings export/import.
core/ui           (Android)     Theme, design system, chart components (Vico wrappers + Canvas charts), map view.
feature/record, feature/history, feature/session-detail, feature/strength, feature/hrv-morning,
feature/sleep, feature/tests, feature/plan, feature/analysis, feature/settings, feature/import-export
app               (Android)     Navigation 3 graph, Hilt entry point, manifest, flavors (stable/nightly).
```

**Why this split.** Everything numerically sensitive (HRV, DFA-α1, load metrics, FIT encoding, backup schema) lives in JVM modules. AI agents can run them with `./gradlew :core:analysis:test` in seconds, with no emulator. The physiology reports (01–03) name the reference oracles: NeuroKit2 `signal_fixpeaks(method="kubios")`, systole, and Kubios exports. Generate golden JSON fixtures from these with a small Python script kept in `tools/` (it is not part of the build), and commit the outputs. Test data can come from PhysioNet RR databases; check each dataset's licence, many are ODC-By [K].

### 2.2 Sensor abstraction

```kotlin
interface SensorSource {
    val id: SensorId
    val capabilities: Set<Capability>          // HR, RR, ECG, ACC, GPS, CADENCE, POWER, BARO
    val state: StateFlow<SensorState>          // Disconnected/Connecting/Connected(battery, rssi)/Error
    fun samples(): Flow<SensorSample>          // sealed: HrSample, RrBatch, EcgFrame, AccFrame, GpsFix …
    suspend fun start(config: StreamConfig)
    suspend fun stop()
}
```

The recording service consumes `Flow<SensorSample>` from N sources. The **ReplaySource**, which feeds a stored session or a fixture file at 1× or 100× speed, lets agents test the whole recording pipeline under Robolectric or on an emulator without an H10. This is the single most important enabler for device-less, agent-driven development.

### 2.3 State management, DI, concurrency

- **UDF:** each screen has a `ViewModel` that exposes `StateFlow<UiState>` (an immutable data class) and accepts `onEvent(UiEvent)`. One-shot effects go through a `Channel`. Compose collects with `collectAsStateWithLifecycle`.
- **Navigation 3** (1.2.2): type-safe keys, with the back stack owned by the app.
- **DI: Hilt 2.61.** The graph is validated at compile time, which matters when agents write code. Hilt integrates first-party with ViewModel, WorkManager (`@HiltWorker`) and Services, and it is the best-documented option. Pure-Kotlin modules don't use DI annotations; they take constructor parameters only.
  - Runner-up: **Metro** (1.6.1) [V], a compile-time, KMP-capable compiler plugin, if KMP becomes real.
  - Koin 4.2.2 [V] resolves at runtime, so errors appear only when the app runs. Avoid it for agent-driven work.
- **Coroutines/Flow:** use structured concurrency, inject `CoroutineDispatcher`s for tests (`StandardTestDispatcher`, Turbine for Flow assertions), and never use `GlobalScope`. The recording service owns a `SupervisorJob` scope; sensor reconnect loops are child coroutines.
- **Lint and static analysis:** Android Lint (warnings as errors), **ktlint** (1.8.0, or 2.0.0 released 2026-12-07 [V]) via Spotless or ktlint-gradle, and Slack's compose-lints rules [K]. **detekt 1.23.8 is stale (Feb 2025) and 2.0 is still alpha.7 [V]**, so treat detekt as optional until 2.0 is stable.

### 2.4 Testing pyramid (works without a device)

1. **JVM unit tests:** `core:*` algorithms, codecs and round-trips (FIT encode → decode → equal), backup schema migrations.
2. **Room DAO tests on the JVM:** the bundled SQLite driver is KMP and runs on desktop JVM targets, so DAOs can be tested without Robolectric [K/U: confirm that host-JVM natives are included in `sqlite-bundled-jvm`].
3. **Robolectric 4.18:** service lifecycle, WorkManager (`work-testing`), SAF fakes, Compose UI tests (`createComposeRule`).
4. **Roborazzi 1.81** screenshot tests on the JVM (Robolectric Native Graphics), in light/dark and en/de.
5. **Emulator in CI** (scheduled): Room migration tests with `MigrationTestHelper`, FGS start rules, and a ReplaySource end-to-end recording run.
6. **On-device manual checklist:** Pixel 8 Pro, real H10, a 2-hour run, screen off (owned by 04).

---

## 3. Persistence

### 3.1 Room 3 vs SQLDelight vs others

| | Room 3.0.x | Room 2.8.5 | SQLDelight 2.4.1 | ObjectBox / Realm |
|---|---|---|---|---|
| Status | Stable since 2026-07-01, KMP, Kotlin/KSP only, coroutines-first, `SQLiteDriver`-based [V] | Maintained, legacy package | Apache-2.0, active [V] | Realm Kotlin is deprecated [K]; ObjectBox is not SQL |
| Migrations | Auto-migrations from exported schema JSON + `Migration` classes; `MigrationTestHelper` | same | `.sqm` files, verified by `verifyMigrations` | weak |
| Fit for agents | Annotations + SQL. Most Android docs and examples use Room. The 3.0 API mostly differs by import names [V] | Most training data | SQL-first and very explicit, also agent-friendly | — |
| Notable 3.0 features | FTS5, `WITHOUT ROWID` tables, custom DAO return types, `allowDataLossOnRecovery` (3.1-alpha) [V] | — | — | — |

**Recommendation: Room 3.0.x + `BundledSQLiteDriver`.** The bundled driver gives the same modern SQLite on every device (JSON functions, window functions, FTS5) and on the JVM in tests. Use `WITHOUT ROWID` for chunk tables keyed by `(stream_id, chunk_index)`.

**Runner-up: SQLDelight**, if you prefer writing raw SQL first. There is no rush to switch to Room 3 from Room 2. But this is a greenfield project, so starting on 3.x avoids a later package migration.

### 3.2 Time-series storage strategy

Volumes assume 1 h/day of training (~360 h/yr with H10) and ~200 h/yr outdoors with GPS:

| Stream | Rate | Samples/yr | As rows (≈30–60 B incl. index) | Delta-varint chunks + Deflate |
|---|---|---|---|---|
| RR intervals (training, ~140 bpm) | ~2.3/s | ~3.0 M | ~100 MB | ~4–6 MB |
| RR (morning HRV, 5 min/day) | ~1/s | ~0.1 M | ~4 MB | <0.3 MB |
| HR 1 Hz | 1/s | ~1.3 M | ~40 MB | ~1–2 MB |
| GPS 1 Hz (lat, lon, alt, acc, speed, bearing) | 1/s | ~0.72 M | ~45–60 MB | ~6–8 MB |
| ECG 130 Hz, 5 min/day (opt-in) | 130/s | ~14 M | not sensible | ~25 MB (files) |
| ECG 130 Hz during *all* training (opt-in) | 130/s | ~170 M | not sensible | ~300 MB (files) |
| ACC 25–200 Hz ×3 axes (opt-in) | — | very large | — | files only |

These figures are back-of-envelope [U: compression ratios are estimates; measure with real H10 data].

**Decision.**

1. **Metadata, summaries and strength data as normal rows.** This covers sessions, laps, sets, exercises, plans, goals, daily metrics, sleep and tests.
2. **Moderate-rate streams (RR, HR, GPS, speed, cadence, power, altitude, derived series such as DFA-α1 per window) as chunked BLOBs** in `stream_chunk(stream_id, idx, t0_ms, n, codec, payload)`. Each chunk covers 60 s (or N samples). Encoding: timestamps and values as delta + zigzag + varint, ints in fixed units (RR in ms, lat/lon in 1e-7°, altitude in cm), optional Deflate. The chunk codec is versioned.
3. **High-rate raw streams (ECG, ACC) as per-session files** in `filesDir/streams/<session-uuid>/<stream>.bin`, in the same chunk format with a header. The DB holds the path, SHA-256, sample count and codec.
4. **Derived aggregates as rows** keyed by `algo_version`: zone times, TRIMP, TSS, HRV results per measurement, DFA-α1 thresholds, best efforts. They are recomputed from raw streams when an algorithm changes. The raw recording is the source of truth.

Why not rows for everything? SQLite would cope with roughly 10 M rows per year. But backups, chart loading and migrations would get slow, and analysis needs whole streams anyway. Why not files for everything? You would lose transactional consistency for the moderate streams that are read on every session-detail screen.

**Recording durability.** Buffer samples in memory and flush a chunk transaction every ~15 s (WAL mode). On process death, the service restarts (see 04), finds the `recording` session and resumes, losing at most about 15 s.

### 3.3 Identity, time and schema evolution

- Every entity has a **UUIDv7** primary key (or a unique column), which is time-ordered and stable across export and import. Merge-imports are upserts by UUID. Kotlin has `kotlin.uuid.Uuid`, and Room 3 has a built-in converter for it [V]. UUIDv7 generation may need a 20-line helper [U: whether the stdlib offers v7].
- Store timestamps as UTC epoch ms plus the IANA zone and offset at session start, so "morning HRV" stays correct across travel.
- Units: SI internally, always (see §11).
- **Schema strategy:** `room3 { schemaDirectory("$projectDir/schemas") }` and commit the JSON schemas [V]. Prefer auto-migrations; write manual migrations with a test for each version step. CI runs migration tests from every released schema version to HEAD.
- Recovery: enable `allowDataLossOnRecovery()` (3.1) **only** together with a scheduled-backup guarantee [V for the API; policy is our choice].

### 3.4 Encryption (SQLCipher?)

- GrapheneOS uses file-based encryption with per-profile keys protected by the secure element (Titan M2), and app-private storage is sandboxed [K]. SQLCipher would only add protection against an attacker who already has code execution as our app or root while the device is unlocked. That is a marginal gain for this threat model.
- SQLCipher (`net.zetetic:sqlcipher-android` 4.21.0 [V]) plugs in through `SupportSQLiteOpenHelper.Factory`. With Room 3 that means the `room3-sqlite-wrapper` or a custom driver, and it gives up the bundled-driver benefits [U: whether a first-class SQLCipher `SQLiteDriver` exists].
- **Recommendation: no SQLCipher.** The real exposure is **backup archives in shared storage or a sync folder**. Offer **optional passphrase encryption of backup archives**: AES-256-GCM with a key derived via Argon2id or PBKDF2-HMAC-SHA256 with high iterations, implemented with the JCA. Alternatively write the `age` file format so archives can be decrypted on a PC with `age` [U: availability of a maintained pure-Java/Kotlin age implementation].

---

## 4. Import, export and backup

### 4.1 Activity formats

| Format | HR | Cadence/power | RR intervals | Laps/events | Notes |
|---|---|---|---|---|---|
| **FIT** (binary, Garmin) | yes (`record.heart_rate`) | yes | **yes: `hrv` message (global #78), field `time[]` = RR in s, scale 1000** [K] | yes | The universal interchange format. Developer fields allow custom data. |
| **GPX 1.1** | via `gpxtpx:TrackPointExtension` v2 (`hr`, `cad`, `atemp`, `speed`, `course`) [K] | cadence yes; power has no standard (`pwr:PowerInTrackpoint` is ad hoc) [K] | **no** | no | Best for tracks. OpenTracks adds `opentracks:trackid` to avoid duplicates [V]. |
| **TCX** | `HeartRateBpm` | `Cadence`, `ns3:TPX/Watts`, `Speed` | **no** | laps yes | Legacy, but widely accepted |
| **CSV** | yes | yes | possible | — | Our own documented columns; for spreadsheets |
| **RR `.txt`** | — | — | one RR per line, in ms | — | Kubios and most HRV tools accept it [K] |
| KML/KMZ | — | — | — | — | Import only (OpenTracks exports KMZ 2.3 [V]) |

**Garmin FIT SDK licence [V]** (from `garmin/fit-java-sdk` LICENSE.txt, the "Flexible and Interoperable Data Transfer (FIT) Protocol License Agreement"):

- The grant is "non-exclusive, royalty-free, non-transferable, non-sublicensable, limited … for Licensee's internal business purposes".
- Licensees may not "distribute, publish … or otherwise make available the Licensed Technology … to any third party", "except as set forth herein".
- Licensees may not distribute it "so that any part of it becomes subject to any license that requires that the Licensed Technology … be disclosed or distributed in source code form, or that others have the right to modify it".
- Either party can terminate on 30 days' notice [V, via the licence search results].

Consequence: **the Garmin SDK cannot be shipped in a GPL app, and it is legally fragile even in an Apache app.** A forum post claims Garmin allows bundling in APKs, but that claim is unverified [U].

**Decision: write our own FIT codec in `core:formats`.**

- The **encoder** only needs about ten message types: `file_id`, `device_info`, `event`, `record`, `lap`, `session`, `activity`, `hrv`, and optionally `sport` and `user_profile`. It is roughly 1–2 kLOC including CRC.
- The **decoder** for imports must handle definition/data messages, compressed timestamp headers, developer fields, little/big endian and invalid sentinels. It is another 1–2 kLOC.
- Profile constants (message and field numbers, enums) come from the public FIT protocol documentation and profile [U: whether `Profile.xlsx` falls under the SDK licence. If it does, transcribe only the subset you need from the public docs. Field numbers are facts.].
- **Validate in CI** against independent decoders, run in a test-only job:
  - Python `fitdecode`/`fitparse` (MIT) [K]
  - Rust `fitparser` (MIT) [K]
  - optionally Garmin's `FitCSVTool` in a non-distributed CI step [U: whether CI use counts as "internal business purposes"].
- Other reference implementations: Gadgetbridge has a FIT implementation (AGPL-3.0, Codeberg) and GoldenCheetah has `FitRideFile.cpp` (GPL-3.0) [V licences]. Read them for quirks; copying is possible only under a compatible licence (see §8).

**What target platforms accept (for manual transfer)** [K unless marked]:

| Platform | Accepts | RR/HRV used? |
|---|---|---|
| Strava | FIT, TCX, GPX (also `.gz`), via web upload | no |
| Garmin Connect | FIT, TCX, GPX import | stores FIT HRV [U] |
| intervals.icu | FIT, TCX, GPX, zip | **yes**: reads FIT HRV messages, DFA-α1 and HRV analysis [K] |
| Runalyze | FIT, TCX, GPX, HRM and many more | **yes**: FIT HRV → HRV and DFA-α1 views [K] |
| Golden Cheetah (GPL-3.0, desktop) | FIT, TCX, GPX, CSV, HRM … | yes, from FIT HRV [K] |
| Kubios HRV | RR text/CSV, Polar HRM, EDF; FIT [U] | core use |

**Export MVP:** per-session FIT (with HRV), GPX (with TrackPointExtension), RR `.txt`, session CSV. **Later:** TCX, multi-session bulk export (ZIP), auto-export after each session to a SAF folder (an OpenTracks feature [V]).

### 4.2 Strength formats

There is **no open standard** [K]. De-facto formats:

- **Strong CSV**: one row per set; columns approximately `Date, Workout Name, Duration, Exercise Name, Set Order, Weight, Reps, Distance, Seconds, Notes, Workout Notes, RPE`. The delimiter and units depend on locale [U: exact header; verify against a real export].
- **Hevy CSV**: approximately `title, start_time, end_time, description, exercise_title, superset_id, exercise_notes, set_index, set_type, weight_kg, reps, distance_km, duration_seconds, rpe` [U].
- **FitNotes CSV**: `Date, Exercise, Category, Weight, Reps, Distance, Time…` [U].
- **wger** (AGPL-3.0 server and app [V]) has a REST API/JSON. Its exercise database content is CC-BY-SA licensed per exercise [U: per-item licence field].
- **Our approach:** our own documented **JSON (in the backup) and CSV** (one row per set, with stable exercise UUIDs plus names), and importers for Strong, Hevy and FitNotes CSV with a column-mapping step and an exercise-name matching UI.
- **Exercise catalogue seed:** `yuhonas/free-exercise-db` (**Unlicense**, ~800 exercises, active [V]) as the base. wger data is CC-BY-SA, so ship it as a separately attributed dataset, if at all. Our own German translations go in `exercise_name(locale)`.

### 4.3 Imports from prior history (priority order)

| Source | What you get | Effort | Priority |
|---|---|---|---|
| Generic FIT/GPX/TCX file or ZIP import | Covers almost everything below | Needs our FIT decoder | **MVP+1** |
| **Polar Flow** account data export ("download your data", GDPR) | ZIP of JSON per training session with samples (HR, speed, altitude, maybe RR), plus 24/7 activity, sleep and Nightly Recharge [U: exact structure; verify with the user's own export]. Polar Flow web can also export single sessions as FIT/TCX/GPX/CSV [K]. | JSON mapper | **High**: the user's H10 history most likely lives here |
| Strava bulk export | `activities.csv` + `activities/*.fit.gz / .gpx.gz / .tcx.gz` originals [K] | Reuse the FIT/GPX/TCX importers + CSV for titles | High |
| Garmin Connect GDPR export | ZIP with uploaded FIT files + JSON summaries (sleep, HRV status, RHR) [K/U] | FIT reuse + JSON mapper | Medium |
| OpenTracks | GPX/KMZ export (+ `opentracks:trackid`) [V] | GPX/KML importer | Medium |
| FitoTrack | GPX export; own backup format [K] | GPX importer | Low |
| Gadgetbridge | "Export database" → SQLite file; device-specific tables (HR samples, sleep) [K] | Per-device SQL mapping | Later |
| Strong/Hevy/FitNotes CSV | strength history | CSV mapper | **MVP+1** for strength |
| Health Connect | see §4.5 | Jetpack client | Later, optional |

Imports must be **idempotent**: deduplicate on source + external id + start time ± tolerance, with a dry-run preview.

### 4.4 Full backup and restore

**Format: a versioned, documented, human-readable ZIP archive** (extension `.zip`, so ordinary tools can open it):

```
aiofit-backup-2026-12-08T0300Z.zip
├── manifest.json        {format:"aiofit-backup", formatVersion:3, appVersion:"1.4.2", appVersionCode:…,
│                         dbSchemaVersion:12, createdAt, timezone, encryption:null|{…},
│                         files:[{path, sha256, bytes, entity, count}]}
├── README.txt           short human description + link to docs/backup-format.md
├── schema/*.schema.json JSON Schemas for each entity file (generated from kotlinx.serialization descriptors)
├── data/sessions.jsonl, laps.jsonl, strength_workouts.jsonl, sets.jsonl, exercises.jsonl, plans.jsonl,
│        goals.jsonl, tests.jsonl, daily_metrics.jsonl, sleep.jsonl, hrv_measurements.jsonl, devices.jsonl …
├── streams/<session-uuid>/<stream>.bin   (same chunk codec, documented) — plus optional .csv mirror
├── settings/settings.json                (DataStore content; secrets excluded)
└── derived/  (optional; recomputable, may be omitted)
```

- **JSONL**: one entity per line, streamable and diff-able. **Restore modes:** *replace all* or *merge by UUID*. **Forward migration:** a chain of `formatVersion` transformers in `core:formats`, unit-tested with frozen fixture archives committed to the repo, one per released format version.
- **Raw SQLite snapshot** (`VACUUM INTO`): offer it as an *expert/debug* export only. It is exact and fast but tied to the schema version and not documented. The JSON archive is the contract.
- **Settings export/import** on its own (`settings.json`) is useful for testing and for sharing configurations.
- **Scheduled local backups:**
  - The user picks a folder via `ACTION_OPEN_DOCUMENT_TREE`; persist it with `takePersistableUriPermission`.
  - A `PeriodicWorkRequest` in WorkManager (daily; constraints: battery not low; device idle preferred) writes the archive through `DocumentsContract`/`DocumentFile`, rotates to keep the last N, and records success or failure in a visible "last backup" status.
  - This works with Syncthing-Fork or the Nextcloud folder sync, because they simply see a file in a folder. No Play Services are needed.
  - Also run an "export after each session" job for FIT/GPX (OpenTracks pattern).
- **Android Auto Backup / Seedvault on GrapheneOS:**
  - GrapheneOS ships Seedvault, but its developers have said they will replace it, and users report flaky device-to-device (D2D) mode and incomplete app coverage [V: forum statements; U: 2026 status].
  - Set `android:allowBackup="true"` with `dataExtractionRules` that include the DB, DataStore and stream files for `device-transfer` (and `cloud-backup`, which goes to Seedvault's transport on GrapheneOS [K]).
  - Do not rely on it. The app's own archive is the supported path.
  - The AGP 9.5 alpha "automated backup and restore testing" could test these rules later [V, experimental].

### 4.5 Health Connect

- From Android 14, Health Connect is an AOSP framework module (HealthFitness) [K]. Google's FAQ still says Play services are required, but that applies to the APK on Android ≤13 [V for the FAQ text].
- Third-party developers report it working on GrapheneOS **without sandboxed Google Play** via the Jetpack client, in the owner or a secondary profile (not in work profiles) [V: claim from a third-party app's docs (Luma); U: not tested by us]. Gadgetbridge can sync to Health Connect [V].
- **Recommendation:** *optional, later* bridge (`feature/health-connect`, separate module, off by default). Read sleep and RHR from other apps (for example Gadgetbridge with a watch); write exercise sessions so other apps can see them. It needs no `INTERNET`. Not MVP. The local archive and file formats remain the primary interchange.

---

## 5. Charts

| Library | Licence | Status (Dec 2026) | 10k+ points | Zoom/pan/scrub | Dual axes | Scatter / heatmap / calendar |
|---|---|---|---|---|---|---|
| **Vico** (patrykandpatrick) | Apache-2.0 [V] | Very active: 3.4.0 on 2026-11-28; 3.x adds a `compose` KMP module and experimental pie charts [V] | Fine for line/column at a few thousand points; down-sample first [K] | Built-in zoom, scroll, marker/scrub [K] | Yes, start and end axes with separate ranges [K] | Line/column/candlestick/pie. No real heatmap or calendar [K] |
| **KoalaPlot** | MIT [V] | Active: 0.13.0, pushed 2026-12-07 [V] | Moderate | Zoom/pan in XY graphs [K] | Partial [U] | XY line/scatter, bar, pie; heatmap [U] |
| ComposeCharts (ehsannarmani) | Apache-2.0 [V] | Last push 2026-07 [V] | Weak (animation-heavy) | Limited | Limited | — |
| YCharts | Apache-2.0 | **Archived** [V] | — | — | — | — |
| MPAndroidChart | Apache-2.0 | Repo pushed 2026-10, but no maintained release line for years [V/K] | Good (Views) | Good | Yes | Scatter yes. Needs `AndroidView` interop. |
| **Custom Compose Canvas** | ours | — | **Best**: draw a pre-down-sampled `Path` (LTTB) per zoom level | Full control with `transformable`/`pointerInput` | Yes | **Required** for Poincaré (SD1/SD2 ellipse), HR-zone heatmaps, training calendar, DFA-α1 vs HR scatter |

**Recommendation:**

- **Vico 3.4** for standard dashboard charts: weekly volume, CTL/ATL/TSB, e1RM progression, RHR/HRV trends.
- **Our own `core:ui` Canvas chart kit** for session time-series (HR/pace/altitude/DFA-α1 stacked with a shared scrubber), Poincaré, heatmaps and calendars. Stay at ≤ 2–3 k drawn points per series by applying LTTB down-sampling (in `core:analysis`) per viewport. This is easy for agents to test with Roborazzi screenshots.
- **Runner-up:** KoalaPlot.
- Avoid MPAndroidChart: View interop, and it is effectively unmaintained.

---

## 6. Maps without Google and ideally without network

### 6.1 Options

| Option | Licence | Status | Offline | Notes |
|---|---|---|---|---|
| **MapLibre Native Android** | BSD-2-Clause [V] | Active: android-v13.8.0 on 2026-11-26, Vulkan default since 13.0 [V] | Yes: `pmtiles://` / `mbtiles://` local sources [K]. Requires a style JSON + glyphs + sprites stored locally. | No Play Services, no telemetry. Native libs (~10–20 MB per ABI [U]). |
| maplibre-compose | BSD-3-Clause [V] | 0.21.0, 2026-12-03, pre-1.0 [V] | via MapLibre | Compose-first API; API may still change |
| osmdroid | Apache-2.0 | **Archived on GitHub 2024-11** [V] | raster tile archives | Avoid |
| Mapsforge (+ VTM) | **LGPL-3.0** [V] | Active: 0.25.0, pushed 2026-12 [V] | Yes: `.map` vector files (download.mapsforge.org, OpenAndroMaps) [K] | Used by OSMDashboard (OpenTracks' map companion, now on Codeberg [V]) and by FitoTrack [K] |
| OSM tile server (tile.openstreetmap.org) | ODbL data | — | **Offline use, prefetch and bulk download prohibited.** Needs a distinct User-Agent, honoured caching and visible attribution [V] | Light interactive use only |
| OpenFreeMap | MIT (code) [V] | Free hosted vector tiles, no API key | Its own ToS; no offline packaging clause found [U] | Good opt-in online source |
| Protomaps / PMTiles | BSD-3 (code), spec CC0 [V]; data ODbL | Active [V] | **Yes**: single-file regional extracts via `pmtiles extract` from planet builds [K] | Best offline story with MapLibre |

### 6.2 Recommended approach (graceful degradation)

1. **Level 0, the default with no `INTERNET`:** render tracks in our own Compose `Canvas` on a neutral background, projected in Web-Mercator. Add a scale bar, start/finish markers, colour-by-HR/pace/zone, lap splits and the scrubber linked to the charts. No map SDK needed. This is enough for session detail and thumbnails, and it is trivially testable.
2. **Level 1, offline basemap:**
   - The user imports a **`.pmtiles` regional extract** (for example their country or Bundesland, generated on a PC with `pmtiles extract` from a Protomaps build) plus our bundled style (glyphs and sprites in assets).
   - MapLibre renders it fully offline.
   - Ship it as a **separate Gradle module, enabled at runtime**, so the APK stays lean if you skip it. Alternatively, keep MapLibre in a `maps` product flavor.
   - Attribution: "© OpenStreetMap contributors" visible on the map.
3. **Level 2, online tiles (optional, explicit opt-in):** only in a separate flavor that declares `INTERNET`, or not at all.
   - Default source: OpenFreeMap vector style.
   - Make the tile URL configurable and set a distinct User-Agent. Never prefetch from tile.openstreetmap.org (OSMF policy [V]).
   - Report 04 recommends a provable no-`INTERNET` default build. Keep it that way.

**Runner-up:** Mapsforge with `.map` files (mature offline vector maps, the same approach as OSMDashboard and FitoTrack). It is View-based and LGPL; dynamic linking from the AAR is fine.

---

## 7. Reusable OSS: survey and the build-vs-fork verdict

| Project | Licence | Activity (Dec 2026) | Tech | Reusable |
|---|---|---|---|---|
| **OpenTracks** | Apache-2.0 [V] | Active on Codeberg; v4.29.0 on 2026-09-28. GitHub mirror archived [V] | Java, Views | Recording service design, BLE sensor handling (HR, CSC, RSC, power, barometer), GPX/KML/KMZ export incl. `opentracks:trackid`, auto-export to folder, elevation handling (EGM2008), reproducible-build setup, Renovate config [V for features] |
| OSMDashboard | Apache-2.0 [V] | Active on Codeberg [V] | Java + Mapsforge | Pattern for a separate maps add-on app or module |
| **FitoTrack** | GPL-3.0 [V] | Active on Codeberg; v16.3 on 2026-08-22 [V] | Java, Views, Mapsforge [K] | Workout UI ideas, GPX import/export, interval-training structures, Weblate setup |
| **Gadgetbridge** | AGPL-3.0 [V] | Very active on Codeberg; 2026.11.1 [V] | Java/Kotlin | FIT codec (reference), Health Connect sync, DB export. Learn from it, do not copy (licence; see 04) |
| FatMaxxer | Apache-2.0 for the author's code (README statement; repo has no top-level OSS LICENSE file); bundles the Polar SDK [V] | Low activity (pushed 2025-05) [V] | Java, Polar SDK | **DFA-α1 reference**: 2-min window, 20-s update, artefact thresholds 5/25 %/auto, smoothness-priors detrending [V]. Use it as an oracle and for ideas. |
| openScale | GPL-3.0 [V] | Very active [V] | Kotlin | Body-weight/composition data model, CSV import/export, Room usage |
| wger (server + Flutter app) | AGPL-3.0 [V] | Very active [V] | Python/Django, Flutter | Exercise DB (CC-BY-SA data [U]), plan/routine data model |
| LiftLog | AGPL-3.0 [V] | Active [V] | TypeScript (React Native) [V] | Ideas for progression UX |
| Flex (formerly Flexify) | MIT [V] | Very active [V] | Flutter | Strength UX ideas; MIT, so code can be adapted |
| Massive | GPL-3.0, **archived** [V] | — | React Native | — |
| free-exercise-db | **Unlicense** [V] | Active [V] | JSON + images | **Seed exercise catalogue** |
| GoldenCheetah | GPL-3.0 [V] | Active [V] | C++/Qt | FIT/TCX parsers, PMC (CTL/ATL), CP models as reference |
| HRV references | NeuroKit2 (MIT), systole, hrvester (see 02) [K] | — | Python/R | Test oracles via fixtures, not runtime dependencies |
| Kotlin/Java FIT libraries | Garmin `com.garmin:fit` 21.223.0 is proprietary [V]. No mature permissive JVM FIT library known [U]. | — | — | → our own codec |
| GPX libraries | `io.jenetics:jpx` (Apache-2.0, uses StAX, Android compatibility unclear [U]); androidgpxparser (old) [K] | — | — | → our own small writer + kxml2 reader |
| Kotlin/Java HRV or DFA libraries | **None mature found** [U, from a GitHub search returning only small Python repos] | — | — | → implement in `core:analysis` |

### Verdict: build, do not fork

- **No existing app is close.** OpenTracks is the nearest for endurance recording, but it is Java/Views, has no RR/HRV pipeline, no strength, planning, tests or readiness, and none of the analysis depth. FitoTrack is similar and GPL. Strength apps (Flex, LiftLog, wger) are Flutter, React Native or AGPL, with no endurance features.
- Forking means inheriting a legacy architecture that the target (Compose, multi-module, JVM-testable core) would replace almost completely. The surviving parts (GPX writer, BLE parsing) are small and easy to re-implement or adapt with attribution.
- AI agents work well on a clean, conventional greenfield structure, and much worse inside a large legacy Java/View codebase with its own idioms.
- **Plan:**
  1. Greenfield Kotlin/Compose.
  2. Adapt specific Apache-2.0 code from OpenTracks with a NOTICE entry.
  3. Optionally adapt GPL-3.0 code (FitoTrack, openScale) given the licence choice below.
  4. Use FatMaxxer, NeuroKit2 and Kubios as numeric oracles.
  5. Seed exercises from free-exercise-db.

---

## 8. Licence for our app

Constraints:

- No Polar SDK (04 decided to write our own GATT/PMD code).
- No Garmin FIT SDK (own codec).
- Dependencies: MapLibre BSD-2, maplibre-compose BSD-3, Mapsforge LGPL-3, Vico Apache-2.0, AndroidX Apache-2.0, free-exercise-db Unlicense.
- Desirable code donors: OpenTracks (Apache-2.0), FatMaxxer (Apache-2.0), FitoTrack (GPL-3.0), openScale (GPL-3.0), GoldenCheetah (GPL-3.0), Gadgetbridge (AGPL-3.0).

| Option | Can include Apache/MIT/BSD code | Can include GPL-3.0 code (FitoTrack, openScale, GC) | AGPL code (Gadgetbridge, wger) | Proprietary SDK (Polar/Garmin) | Prevents closed forks |
|---|---|---|---|---|---|
| **GPL-3.0-or-later** | yes (one-way compatible) | **yes** | via GPLv3 §13 the combination is allowed, and the AGPL parts keep AGPL terms [K]. Avoid unless needed. | Only with a §7 additional-permission exception for our own code. Third-party GPL code inside would not carry it. | yes |
| AGPL-3.0 | yes | yes | yes | same issue | yes; the network clause is irrelevant for an offline app |
| Apache-2.0 | yes | **no** | no | yes | no |
| MPL-2.0 | yes | no (GPL code cannot be relicensed to MPL) | no | yes (file-level copyleft) | partially |

**Recommendation: GPL-3.0-or-later.** With the Polar and Garmin SDKs out, nothing pushes us toward a permissive licence. GPL lets the project take code from the largest pool of relevant FOSS fitness apps, and it keeps derivatives open. Put `SPDX-License-Identifier: GPL-3.0-or-later` headers in every file, keep a `NOTICE`/`THIRD_PARTY.md` (generate it with the AboutLibraries or `licensee` Gradle plugins [K]), and add a CI licence-allowlist check on dependencies.

**Runner-up: Apache-2.0**, only if the Polar SDK (or Garmin SDK) must be linked after all. Then no GPL code can be copied.

Data licences to track separately: exercise DB content (Unlicense, CC-BY-SA), map data (ODbL attribution), test datasets (PhysioNet licences per dataset).

---

## 9. GitHub Actions: build and release

### 9.1 Workflows

| Workflow | Trigger | Jobs |
|---|---|---|
| `ci.yml` | PR, push to `main` | Gradle wrapper validation; `./gradlew check` = Android Lint (fail on warnings in new code via baseline), ktlint, JVM tests (`core:*`), Robolectric tests, Roborazzi `verify`, `assembleDebug`; **manifest guard** (`aapt2 dump permissions` / `apkanalyzer manifest permissions` on the merged release APK must not contain `INTERNET` or unexpected permissions); `actions/dependency-review-action` with a licence allowlist on PRs |
| `emulator.yml` | `schedule` (nightly), label `run-emulator`, before release | `ReactiveCircus/android-emulator-runner` v2.38.0 [V] on `ubuntu-latest` with KVM, API 36/37 x86_64 image; `connectedCheck` (Room migrations, FGS, ReplaySource end-to-end). Cache AVD snapshots. |
| `nightly.yml` | `schedule` daily, only if `main` changed; `workflow_dispatch` | Build the `nightly` variant (applicationId `…nightly`, launcher label "AIO Fitness Nightly"); create a **pre-release** tagged `nightly-YYYYMMDD-<sha7>` with a single APK; prune to the last 5 nightlies |
| `release.yml` | push tag `v*.*.*` | Runs in the `release` **environment** (secrets only there, optional required reviewer). Build, sign, verify certificate fingerprint, SBOM, checksums, attestation, GitHub Release |
| `renovate` | GitHub App or self-hosted Action | grouped updates (Kotlin + KSP + Compose compiler; AndroidX; actions) |

Security baseline:

- Top-level `permissions: contents: read`. The release job adds `contents: write`, `id-token: write` and `attestations: write`.
- **Pin every action by full commit SHA** with a version comment (`uses: actions/checkout@<sha> # v7.0.1`); Renovate keeps the digests current. Current majors [V]: `actions/checkout` v7.0.1, `actions/setup-java` v6.3.0, `gradle/actions` v6.4.1, `softprops/action-gh-release` v3.0.5, `actions/attest-build-provenance` v4.2.2 (also `actions/attest` v4.2.2), `anchore/sbom-action` v0.24.4.
- No `pull_request_target`. Forks get no secrets.

### 9.2 Versioning from tags

- Tag `vMAJOR.MINOR.PATCH`, optionally `-rc.N`. **versionName = the tag without the `v`**, for example `1.4.2` or `1.5.0-rc.1`.
- **versionCode** = `MAJOR*1_000_000 + MINOR*10_000 + PATCH*100 + BUILD`, where `BUILD` is 0–98 for rc builds and 99 for final. This sorts rc before final and stays far below the 2,100,000,000 limit.
- Nightly (separate applicationId, so a separate version space): `versionCode = git rev-list --count HEAD` (or `GITHUB_RUN_NUMBER`), versionName `1.5.0-nightly.20261208+abc1234`.
- Gradle computes these from `-PversionName/-PversionCode` passed by CI, or from `git describe`. Local builds fall back to `0.0.0-dev`.
- **Release notes:** keep `CHANGELOG.md` (Keep a Changelog format), and have the release job extract the section for the tag. Alternatively use git-cliff with Conventional Commits, which agents follow easily. GitHub's `--generate-notes` is the fallback.

### 9.3 Signing

```yaml
- name: Decode keystore
  run: echo "$KEYSTORE_B64" | base64 -d > "$RUNNER_TEMP/release.jks"
  env: { KEYSTORE_B64: ${{ secrets.RELEASE_KEYSTORE_B64 }} }
- name: Build
  run: ./gradlew :app:assembleStableRelease
  env:
    RELEASE_STORE_FILE: ${{ runner.temp }}/release.jks
    RELEASE_STORE_PASSWORD: ${{ secrets.RELEASE_STORE_PASSWORD }}
    RELEASE_KEY_ALIAS: ${{ secrets.RELEASE_KEY_ALIAS }}
    RELEASE_KEY_PASSWORD: ${{ secrets.RELEASE_KEY_PASSWORD }}
- name: Verify signer
  run: |
    $ANDROID_HOME/build-tools/36.0.0/apksigner verify --print-certs app/build/outputs/apk/stable/release/*.apk \
      | grep -q "SHA-256 digest: ${{ vars.RELEASE_CERT_SHA256 }}"
```

- The `signingConfigs.release` block reads these env vars. When they are absent (local or PR builds), the release build is unsigned or debug-signed.
- Use APK Signature Scheme v2 + v3 (v1 is unnecessary at minSdk 34).
- Alternative: build unsigned and sign with `apksigner` in a separate step, which keeps Gradle free of secrets. That is equivalent; choose it if you want reproducibility checks on the unsigned APK.

**Key management:**

- Generate the key locally once: `keytool -genkeypair -keyalg RSA -keysize 4096 -validity 36500`.
- Keep the master copy in a password manager plus an offline encrypted copy (two locations). Store it in GitHub only as an **environment secret**.
- Publish the **certificate SHA-256 fingerprint** in the README, on the release page and in `docs/`.
- Use a **separate key for nightly** builds, stored only in CI. Losing it is harmless: only the nightly appId is affected.

**If the release key is lost:** Android refuses updates signed with a different certificate. The user must uninstall, which **deletes all app data**, and then install the newly signed app. A new Obtainium entry or URL may also be needed.

- Mitigations: (a) the documented backup archive plus scheduled backups make reinstall-and-restore a 2-minute operation; (b) the APK Signature Scheme **v3.1 key rotation** (`apksigner rotate` → lineage) lets you roll to a new key while the old one is still available, for example after a suspected compromise [K].
- Rotation is impossible once the old key is gone, so off-site key backup is mandatory.

### 9.4 Reproducibility, supply chain, attestations

- Gradle wrapper with `distributionSha256Sum`.
- **Dependency verification** with `gradle/verification-metadata.xml` (checksums + PGP where available). Agents must regenerate it with `--write-verification-metadata sha256` when changing dependencies; CI fails otherwise.
- Pin the JDK distribution and version (Temurin 21), the build-tools version and `SOURCE_DATE_EPOCH`. Disable non-deterministic features (no build timestamps in `BuildConfig`, stable resource ordering). OpenTracks publishes reproducible builds for F-Droid, which shows the path works with AGP [V].
- Optionally add a CI job that builds twice and runs `diffoscope`, or compares against the unsigned APK (strip the signature block, then compare).
- **SBOM:** CycloneDX Gradle plugin 3.6.1 [V] → `sbom.cdx.json` attached to the release (or `anchore/sbom-action` on the APK).
- **Build provenance:** `actions/attest-build-provenance` on the APK and the SBOM [V]. Users or scripts verify with `gh attestation verify app.apk -R <owner>/<repo>` [K].
- Release assets: `aiofit-<version>.apk`, `SHA256SUMS`, `sbom.cdx.json`, optionally `mapping.txt` (fine for an open-source app; helps with stack traces).

### 9.5 Updates and dependency bots

**Renovate** (OpenTracks uses it [V]) handles `libs.versions.toml`, Gradle wrapper, action SHA digests, and grouped lockstep updates (Kotlin/KSP/Compose compiler). Automerge patch updates of test-only dependencies when CI is green. **Runner-up:** Dependabot (native, simpler, weaker grouping).

---

## 10. Obtainium specifics

What Obtainium needs from a GitHub release (sources: Obtainium README [V], community wiki [V partial], apps.obtainium.imranr.dev docs [V]):

1. **The APK as a release asset**, not inside a ZIP. Prefer **exactly one APK per release** so Obtainium never has to ask the user which file. The Pixel 8 Pro (Tensor G3) is arm64-only, so build `abiFilters += "arm64-v8a"` for releases. Native libraries come from MapLibre and sqlite-bundled; the emulator debug builds add `x86_64`. If you ever publish several APKs, give them clear names (`…-arm64-v8a.apk`) and document an "APK filter regex" for users [U: Obtainium's automatic ABI matching by file name].
2. **Version detection:** Obtainium compares the release's version string (the tag by default) with the installed **versionName**. It disables "version detection" for an app if the formats don't match [V: wiki statement]. So keep **tag `v1.4.2` ⇔ versionName `1.4.2`**, a plain SemVer, and never re-use or move tags. If needed, users can set a version-extraction regex [U: exact option names].
3. **Pre-releases:** GitHub pre-releases are ignored unless the user enables "include prereleases" in the app's source settings [K/U: exact label]. Stable users therefore never see nightlies.
4. **Nightly channel:** a **separate applicationId** (`applicationIdSuffix = ".nightly"`) so stable and nightly install side by side, each with its own data. It needs a separate Obtainium entry with "include prereleases" plus an APK filter regex `nightly`. Use unique pre-release tags per nightly (not a moving `nightly` tag), so version and date detection works.
5. **Signing-certificate verification:** Android itself enforces that updates match the installed certificate. Obtainium is trust-on-first-use for the first install [U: whether Obtainium can pin a fingerprint].
   - Publish the SHA-256 fingerprint and recommend that users check it with **AppVerifier** (a GrapheneOS-community tool) or `apksigner verify --print-certs` [K].
   - The GrapheneOS App Store's own verification does not apply to sideloaded apps.
6. **Config link for one-tap add** [V: BADGING.md]:
   - `obtainium://app/<url-encoded JSON>` and `https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/<url-encoded JSON>`.
   - The JSON needs at least `{"id":"<applicationId>","url":"https://github.com/<owner>/<repo>","author":"<owner>","name":"<App name>"}`.
   - Optional `additionalSettings` (a JSON string with keys such as `includePrereleases`, `apkFilterRegEx`) can preconfigure the nightly entry [U: exact keys; check by exporting a configured app from Obtainium].
   - Put both links (stable and nightly) in the README as badges.
   - Listing on the crowdsourced apps.obtainium.imranr.dev site requires ≥ 35 GitHub stars and a project age ≥ 4 months [V], so it does not apply initially.
7. **Unattended background updates (Android 12+)** [V: Obtainium wiki summary; K/U: exact thresholds]:
   - Android 12 or newer.
   - The app must have been **installed by Obtainium**, so that Obtainium is the installer of record. Do the first install via Obtainium, not via a browser or adb.
   - The app must target a recent API level. The threshold rises with each Android release; targetSdk 37 satisfies any current rule [U: exact per-release minimum].
   - Background updates must be enabled in Obtainium, and they are best-effort.
   - Android 14 *update ownership* is respected if Obtainium declared it at install [V: AOSP docs on update ownership].
   - On GrapheneOS this works the same way. Obtainium needs "Install unknown apps" permission, and its background checks need it to be exempt from battery optimisation [K].
8. **Never change applicationId or signing key** for the stable channel. Either forces a reinstall and data loss (see §9.3).

---

## 11. Localisation (German + English from day one)

- **Resources:** `values/strings.xml` (English as the source) and `values-de/strings.xml`. Use `plurals` for counts and string templates with positional args (`%1$s`).
  - Lint `MissingTranslation` is an **error**, and `ExtraTranslation` is a warning.
  - Enable pseudo-locales (`en-XA`, `ar-XB`) in debug to catch truncation and hard-coded strings.
  - Roborazzi snapshots run in both `en` and `de`, because German strings are longer.
- **Per-app language:** `androidResources { generateLocaleConfig = true }` + `resources.properties` (`unqualifiedResLocale=en`) [K], plus an in-app language picker via `AppCompatDelegate.setApplicationLocales` or the platform `LocaleManager` (API 33+).
- **Translations:** start with agents and the user (a native German speaker) maintaining `values-de`. Add Weblate (Codeberg's translate.codeberg.org or hosted.weblate.org, both used by OpenTracks and FitoTrack [V]) only if outside contributors appear.
- **Units:**
  - Store SI internally: m, s, kg, m/s, ms (RR), µV (ECG), Pa, °C.
  - Default display is **metric**, with an imperial option (lb, mi, ft, °F) stored in settings. Mixed settings (for example kg for lifting but miles for running) are possible later.
  - Pace is a custom formatter (`m:ss /km`). Speed is `km/h`.
  - Formatting goes through one `UnitFormatter` in `core:ui` using `android.icu.number.NumberFormatter` / `MeasureFormat` (API 30+), which handles `5,2 km` vs `5.2 km` and unit spacing per locale [K].
- **Dates and times:** `java.time` + `DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)` / `ofLocalizedTime`. Honour the system 24 h setting (`DateFormat.is24HourFormat`). Week start comes from `WeekFields.of(locale)` (Monday for de-DE). ISO week numbers suit training weeks.
- **Content localisation:** exercise names, test protocols and sport names are DB/asset content with a `locale` column, separate from UI strings.
- **Exports are locale-invariant:** ISO 8601 timestamps, `.` as the decimal separator, UTF-8, comma-separated CSV with a header. Offer an optional "Excel (DE)" CSV variant with `;` and `,` decimals.

---

## 12. Format support matrix

| Format / source | Export | Import | Phase |
|---|---|---|---|
| Backup ZIP (JSONL + streams + settings) | ✔ | ✔ (replace/merge) | **MVP** |
| Settings JSON | ✔ | ✔ | **MVP** |
| FIT activity incl. HRV/RR | ✔ | — | **MVP** |
| GPX 1.1 + TrackPointExtension | ✔ | ✔ | **MVP** export, MVP+1 import |
| RR `.txt` (Kubios) | ✔ | ✔ (morning HRV from other tools) | **MVP** |
| Session CSV | ✔ | — | **MVP** |
| FIT import (generic) | — | ✔ | MVP+1 |
| TCX | ✔ | ✔ | MVP+1 |
| Strength CSV (own) | ✔ | ✔ | **MVP** |
| Strong / Hevy / FitNotes CSV | — | ✔ | MVP+1 |
| Polar Flow GDPR export (JSON) | — | ✔ | MVP+1 (high value for this user) |
| Strava bulk export | — | ✔ (via FIT/GPX/TCX + CSV) | MVP+1 |
| Garmin GDPR export | — | ✔ | Later |
| OpenTracks KMZ/KML | — | ✔ | Later |
| Gadgetbridge DB | — | ✔ | Later |
| Health Connect | ✔ (sessions) | ✔ (sleep/RHR) | Later, optional |
| Raw SQLite snapshot | ✔ (expert) | ✔ (same schema only) | Later |

---

## 13. Open questions and unverified items

1. Whether Health Connect works on GrapheneOS without sandboxed Play: third-party claims only [U]. Test on the device.
2. Garmin `Profile.xlsx` licence status, and whether using Garmin's FitCSVTool in CI counts as "internal business purposes" [U].
3. Exact Strong, Hevy and FitNotes CSV headers, and the Polar Flow export JSON structure [U]. Obtain real exports from the user.
4. Obtainium option names (`includePrereleases`, `apkFilterRegEx` in `additionalSettings`), ABI auto-selection, certificate pinning [U].
5. The exact minimum targetSdk for `USER_ACTION_NOT_REQUIRED` per Android release [U]. Irrelevant at targetSdk 37.
6. KoalaPlot heatmap support; Vico performance above 10 k points [U]. Benchmark with real data before committing.
7. Whether `sqlite-bundled` JVM natives run in the plain unit-test classpath on Linux CI runners [U, likely yes].
8. GrapheneOS Seedvault status in 2026 [U].
9. Compression ratios in §3.2 [U]. Measure on real H10 sessions.
10. detekt 2.0 stability and Kotlin 2.5 compatibility of Hilt 2.61 [U]. Settle both during project bootstrap.

---

## Sources

Toolchain and libraries

- Kotlin releases: https://kotlinlang.org/docs/releases.html
- Kotlin 2.4.0 announcement: https://blog.jetbrains.com/kotlin/2026/06/kotlin-2-4-0-released/
- AGP release notes (9.5): https://developer.android.com/build/releases/gradle-plugin
- AGP 9.2 (API 37 support): https://developer.android.com/build/releases/agp-9-2-0-release-notes
- Compose BOM: https://developer.android.com/develop/ui/compose/bom and https://developer.android.com/develop/ui/compose/bom/bom-mapping
- Android 17 behaviour changes: https://developer.android.com/about/versions/17/behavior-changes-17
- Room 3 release notes: https://developer.android.com/jetpack/androidx/releases/room3
- Google Maven (version metadata): https://dl.google.com/android/maven2/ ; Maven Central: https://repo1.maven.org/maven2/
- KSP: https://github.com/google/ksp/releases
- SQLDelight: https://github.com/sqldelight/sqldelight
- SQLCipher for Android: https://github.com/sqlcipher/sqlcipher-android
- Hilt: https://dagger.dev/hilt/ ; Metro: https://github.com/ZacSweers/metro ; Koin: https://insert-koin.io
- Robolectric: https://robolectric.org ; Roborazzi: https://github.com/takahirom/roborazzi
- detekt: https://github.com/detekt/detekt ; ktlint: https://github.com/pinterest/ktlint

Charts and maps

- Vico: https://github.com/patrykandpatrick/vico/releases
- KoalaPlot: https://github.com/KoalaPlot/koalaplot-core
- ComposeCharts: https://github.com/ehsannarmani/ComposeCharts ; YCharts (archived): https://github.com/codeandtheory/YCharts ; MPAndroidChart: https://github.com/PhilJay/MPAndroidChart
- MapLibre Native: https://github.com/maplibre/maplibre-native/releases ; Maven: https://central.sonatype.com/artifact/org.maplibre.gl/android-sdk
- MapLibre newsletters (Android 13.x, Vulkan default): https://maplibre.org/news/2026-03-03-maplibre-newsletter-february-2026/
- maplibre-compose: https://github.com/maplibre/maplibre-compose
- MapLibre PMTiles notes: https://maplibre.org/flutter-maplibre-gl/advanced/pmtiles/
- osmdroid (archived): https://github.com/osmdroid/osmdroid
- Mapsforge: https://github.com/mapsforge/mapsforge ; VTM: https://github.com/mapsforge/vtm
- OSM tile usage policy: https://operations.osmfoundation.org/policies/tiles/
- OpenFreeMap: https://github.com/hyperknot/openfreemap ; ToS: https://openfreemap.org/tos/
- PMTiles: https://github.com/protomaps/PMTiles
- Soundscape offline maps (PMTiles + MapLibre on Android): https://scottish-tech-army.github.io/Soundscape-Android/developers/offline-maps.html

Formats and licences

- Garmin FIT Java SDK: https://github.com/garmin/fit-java-sdk (LICENSE.txt) ; Maven: https://central.sonatype.com/artifact/com.garmin/fit
- FIT licence discussion: https://forums.garmin.com/developer/fit-sdk/f/discussion/439800/redistribution-of-the-garmin-fit-java-library ; https://forums.garmin.com/developer/fit-sdk/b/news-announcements/posts/fit-sdk-license-agreement-updates
- Polar BLE SDK + licence: https://github.com/polarofficial/polar-ble-sdk ; https://github.com/polarofficial/polar-ble-sdk/blob/master/Polar_SDK_License.txt
- GPX 1.1: https://www.topografix.com/GPX/1/1/

Health Connect, backup, GrapheneOS

- Health Connect FAQ: https://developer.android.com/guide/health-and-fitness/health-connect/frequently-asked-questions
- Health Connect Android 14 framework: https://developer.android.com/health-and-fitness/health-connect/migration/android-13-to-14
- Gadgetbridge Health Connect: https://gadgetbridge.org/basics/integrations/health-connect/
- Luma (Health Connect on GrapheneOS without Play, third-party claim): https://codeberg.org/beppi/luma-health
- GrapheneOS forum, Health Connect: https://discuss.grapheneos.org/d/8285-will-health-connect-be-removed-hopefully ; https://discuss.grapheneos.org/d/29562-is-health-connect-able-to-track-steps-in-grapheneos
- Seedvault on GrapheneOS: https://discuss.grapheneos.org/d/2805-gos-backup-status-important-for-duress-feature/20 ; https://blog.matthewbrunelle.com/the-backup-and-restore-experience-on-grapheneos/
- AOSP update ownership: https://source.android.com/docs/setup/create/app-ownership

Obtainium

- Obtainium: https://github.com/ImranR98/Obtainium
- Config site and link formats: https://github.com/ImranR98/apps.obtainium.imranr.dev (BADGING.md, APP_CRITERIA.md)
- Community wiki: https://hamster45105.github.io/Obtainium-Wiki
- Background-update discussion on GrapheneOS: https://discuss.grapheneos.org/d/33858-obtainium-no-auto-update

CI/CD

- actions/attest-build-provenance: https://github.com/actions/attest-build-provenance
- android-emulator-runner: https://github.com/ReactiveCircus/android-emulator-runner
- CycloneDX Gradle plugin: https://github.com/CycloneDX/cyclonedx-gradle-plugin
- gradle/actions: https://github.com/gradle/actions ; softprops/action-gh-release: https://github.com/softprops/action-gh-release
- Renovate: https://github.com/renovatebot/renovate

Reusable apps

- OpenTracks: https://codeberg.org/OpenTracksApp/OpenTracks (GitHub mirror archived: https://github.com/OpenTracksApp/OpenTracks)
- OSMDashboard: https://codeberg.org/OpenTracksApp/OSMDashboard
- FitoTrack: https://codeberg.org/jannis/FitoTrack
- Gadgetbridge: https://codeberg.org/Freeyourgadget/Gadgetbridge
- FatMaxxer: https://github.com/IanPeake/FatMaxxer
- openScale: https://github.com/oliexdev/openScale
- wger: https://github.com/wger-project/wger ; https://github.com/wger-project/flutter
- LiftLog: https://github.com/LiamMorrow/LiftLog
- Flex (Flexify): https://github.com/brandonp2412/Flex
- Massive (archived): https://github.com/brandonp2412/Massive
- free-exercise-db: https://github.com/yuhonas/free-exercise-db
- GoldenCheetah: https://github.com/GoldenCheetah/GoldenCheetah

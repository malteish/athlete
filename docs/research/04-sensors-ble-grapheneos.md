# 04: Sensor connectivity, BLE and platform constraints (Polar H10, Android 17, GrapheneOS)

Status: research input for spec v0.1. Written 2026-12-08.
Scope: how the app talks to sensors (Polar H10 first), what Android and GrapheneOS allow for long screen-off recording, and GPS track quality.
Out of scope: physiology, strength training, overall stack, release pipeline and UI. Those are covered only where a platform fact constrains them.

Legend:
- **[V]**: verified this session against a primary source. The URL is in the Sources section.
- **[K]**: background knowledge that is well established but was not re-checked this session.
- **[UNVERIFIED]**: plausible, but must be tested or confirmed before the spec relies on it.

---

## 0. TL;DR / recommendations

1. **Do not depend on the Polar BLE SDK in the core app.** Its licence is a proprietary custom licence. It limits the purpose, is non-transferable, gives no sublicence right, can be terminated, and allows distribution in object-code form only [V]. That conflicts with GPLv3. It is legally workable with Apache-2.0 but makes the build non-free. The SDK also pulls in Retrofit and Gson and declares `INTERNET` for firmware downloads [V].
   - Build on the **standard GATT Heart Rate Service** (0x180D). It is enough for HR, RR/HRV, DFA-α1 and overnight HRV with *any* strap.
   - Treat Polar-specific features (ECG 130 Hz, ACC, H10 internal recording) as an **optional `PolarExtras` capability behind an interface**. Implement it later, either as a clean-room PMD/PSFTP client or as an opt-in build flavour that links the SDK.
2. **BLE stack:** a coroutine-based library with one serialised GATT queue per device.
   - **Kable** (JuulLabs, Apache-2.0 [K], 0.46.1 dated "07 Dec" [V]; the year is not shown but compileSdk 37.2 implies 2026) or **Nordic Android-BLE-Library** (BSD-3 [K], mature, but "being replaced" [V]).
   - Avoid Nordic's Kotlin-BLE-Library 2.x for now. It is still alpha and "not recommended for production" [V].
3. **Recording engine** = one foreground service started from a user action.
   - Types: `location|connectedDevice|health`. Declare `HIGH_SAMPLING_RATE_SENSORS` so the `health` type works without a body-sensor runtime grant [V].
   - Hold a partial wake lock while recording.
   - Write ahead to SQLite (WAL) every 1–5 s.
   - Use `START_STICKY` plus a "resume active session" path.
   - Ask for the battery optimisation exemption. Use CompanionDeviceManager association to get the strap, background-start exemptions and presence events.
4. **Location:** `LocationManager.GPS_PROVIDER` at 1 Hz, with no Play Services.
   - Optionally use `FUSED_PROVIDER` (AOSP) for a quick first fix.
   - Use the phone barometer (TYPE_PRESSURE) for relative elevation, anchored to GPS or a DEM.
5. **No `INTERNET` permission** in the default build. On GrapheneOS this makes the network toggle moot and the privacy story provable. Map tiles must then be offline files, or come from an optional separate "maps" add-on or flavour.
6. **H10 firmware 4.x (2025–2026) changed BLE security.** Secure pairing and an encrypted-connection "secure mode" are on by default, and secure mode can be switched off in Polar Flow from 4.3.2 (2026-11-18). Training files in sensor memory are only readable by "the person who started the session". 2-device BLE is on by default [V].
   - The app must handle bonding properly.
   - Test with FW 4.3.2 before trusting any older code (FatMaxxer, Gadgetbridge).

---

## 1. Polar H10: capabilities and interfaces

### 1.1 Standard GATT profiles (work with any HR strap)

| Service | UUID | Characteristic | Notes |
|---|---|---|---|
| Heart Rate | 0x180D | HR Measurement 0x2A37 (notify) | Flags byte: bit0 = HR uint8/uint16; bits 1–2 = sensor contact supported/detected; bit3 = Energy Expended present (uint16, kJ); bit4 = RR present. RR values are uint16 in **1/1024 s** and there can be **0..n per notification** (packets come about once per second, so at high HR there are often 2 RR, and sometimes 0 after a dropped beat) [K] |
| | | Body Sensor Location 0x2A38 (read) | "Chest" on H10 [K] |
| | | HR Control Point 0x2A39 (write) | Resets energy expended [K] |
| Battery | 0x180F | Battery Level 0x2A19 (read/notify) | H10 reports coarse steps [K] |
| Device Information | 0x180A | Manufacturer, Model, Serial, FW rev (0x2A26), HW rev | Use FW rev to gate features and warn about known-bad firmware [K] |

Implications:
- **RR conversion:** `rr_ms = raw * 1000 / 1024`. Keep the raw 1/1024 s ticks in the DB as well. This makes the data lossless and allows exact re-analysis.
- **RR timestamps:** HRS gives **no timestamps for RR values**.
  - Reconstruct beat times as a cumulative sum of RR, anchored to the arrival time of the notification.
  - Detect gaps where the RR sum diverges from wall-clock time. Those gaps mean dropped notifications or reconnects.
  - This is critical for DFA-α1 and overnight HRV.
- **Sensor contact bits:** use them to flag "strap not on skin". Dry electrodes in the first minutes cause artefacts.

### 1.2 Polar proprietary services

Sources: Polar SDK docs [V], plus knowledge of the SDK source [K].

**PMD (Polar Measurement Data)** [K]:
- Service `FB005C80-02E7-F387-1CAD-8ACD2D8DF0C8`.
- Control point `FB005C81-…` (write/indicate), data `FB005C82-…` (notify).
- Streams on H10 [V, PolarH10.md]:
  - **ECG**: 130 Hz, µV.
  - **ACC**: 25/50/100/200 Hz, ranges 2/4/8 G, mG per axis.
  - **HR**: through the HRS service. The doc says "HR as bpm and RR in ms, sample rate 1 Hz".
- The H10 has no PPG and no PPI. PPI is for optical sensors such as the Verity Sense and OH1 [K].
- PMD needs an MTU larger than 23 (the SDK negotiates a large MTU) and benefits from `CONNECTION_PRIORITY_HIGH` while streaming ECG or ACC [K].
- Data frames are delta-compressed with a header carrying a 64-bit device timestamp in ns. **Unlike HRS, PMD frames are timestamped by the sensor** [K].

**PSFTP (Polar Simple File Transfer Protocol)** [K]:
- Service 0xFEEE, characteristics `FB005C51/52/53-…`, protobuf payloads.
- Used for:
  - H10 "exercise recording" (start/stop/status/list/fetch/remove)
  - time set
  - factory reset
  - firmware update
- The Polar SDK models this as `FEATURE_POLAR_H10_EXERCISE_RECORDING` [V]:
  - `startRecording(id, exerciseId, interval, sampleType)`, where sampleType is HR or RR [K].
  - The doc says HR uses a 1 s sample time [V].
  - Only **one recording at a time** can be stored [V].
  - Capacity: not documented on the SDK page [V]. The figure of "~65 h HR at 1 s" is **[UNVERIFIED]**.
- **SDK 9.0.0 (26 Nov) fixed a PSFTP bug:** cancelling a transfer left the device-side transaction running [V]. Expect fragility here.
- **FW 4.0.4:** "Only the person who started the training session can access the recorded training file" [V]. How a third-party client is identified, and whether this breaks fetching from our app, is **[UNVERIFIED]** and must be tested.

**SDK mode:** `FEATURE_POLAR_SDK_MODE` exists [V], but the H10 product page lists no SDK mode. SDK mode, which unlocks other sample rates and ranges, is documented for Verity Sense, OH1 and 360 [K]. Treat **SDK mode as not available on H10** [UNVERIFIED].

**"Offline recording" (new API):** the doc lists only Verity Sense, Polar 360 and Loop Gen 2. **The H10 is not listed** [V]. The H10 uses the older "exercise recording" path above.

### 1.3 Connectivity, firmware, battery

- **Transports:** BLE plus ANT+ plus 5 kHz GymLink at the same time [V, Polar manual via Gadgetbridge page].
  - The Pixel 8 Pro has **no ANT+ radio** [K], so for us it is BLE only. ANT+ stays useful for a watch running in parallel.
- **Dual BLE connections:** a "2 Bluetooth devices" setting, **on by default since FW 4.0.4** [V]. So the phone app plus a watch or bike computer works.
  - FatMaxxer documents this ("dual channel mode", one connection must be FatMaxxer) [V].
- **Firmware timeline** [V]:

| FW | Date | Change |
|---|---|---|
| 3.1.1 | 2020-11 | Internal recording improvements |
| 3.2.0 | 2023-04 | Android 13 connectivity fix |
| 3.3.1 | 2024-05 | Pairing persistence across battery change, "BLE addressing change" |
| 4.0.4 | 2025-12 | Secure pairing, training-file access control, settings backup, dual BLE on by default |
| 4.1.10 | 2025-12 | Lower power while searching, "enhanced connectivity with Android 15" |
| 4.2.0 | 2026-03 | "Offline recording issue fixed" |
| 4.3.2 | 2026-11-18 | Toggle for secure mode in Flow app |

  Third-party reports (Zwift, alphaHRV) describe H10s disappearing or failing to pair after 4.x updates [V, forum reports]. Our pairing flow must:
  - (a) bond explicitly with `createBond()` when the strap requests encryption
  - (b) handle `ACTION_BOND_STATE_CHANGED` and Android 17 autonomous re-pairing
  - (c) explain the "secure mode off" fallback in the UI.
- **Battery:** CR2025 coin cell, rated about 400 h [K, Polar spec]. Battery level comes from 0x2A19. Warn when below about 20%.
- **Known RR issues and quirks:**
  - Artefacts in the first minutes with dry electrodes [K].
  - Strap or electrode wear causes noisy RR [K].
  - Static and synthetic shirts cause spikes [K].
  - The Polar SDK notes say "Keep the sensor attached to the strap during data transfer", because the H10 sleeps when unclipped [V].
  - HRS delivers about one packet per second, so a lost notification loses beats. Detect this as a gap and do not interpolate silently [K].
  - Users report that Garmin's ANT+ RR recording is unusable for DFA but BLE RR is fine [V, forum anecdote]. This is irrelevant for us but confirms that **BLE HRS RR from the H10 is the accepted reference input** for DFA-α1.

**Which firmware features matter for us:**
- MVP: HRS (HR+RR), battery, DIS, and correct bonding under FW 4.x.
- Later:
  - ECG stream, for artefact verification and a "beat check" mode.
  - ACC, for cadence or posture during overnight HRV.
  - Internal exercise recording, as a buffer against phone or BLE loss during overnight HRV. This is only worth it if the FW 4.x access control allows it.

---

## 2. Polar BLE SDK for Android vs. own GATT implementation

### 2.1 Facts (github.com/polarofficial/polar-ble-sdk)

- **Latest release:** **9.0.0 (26 Nov)**. Before it: 8.6.0 (13 Nov) and 8.5.0 (23 Oct) [V].
  - 8.6.0 removed the SDK's own `BIND_COMPANION_DEVICE_SERVICE` permission and fixed a "GATT discovery timeout with bonded H10".
  - 8.5.0 added `PolarApiCallGuard` (one FTP call at a time) and fixed auto-connect after disconnect.
  - The releases page shows no year next to the dates. Since 9.0.0 is the newest release listed, **2026 is most likely, but the year is [UNVERIFIED]**.
- **Distribution:** JitPack, `com.github.polarofficial:polar-ble-sdk:<ver>` [V]. JitPack is a weak supply-chain point for reproducible builds.
- **minSdk:** the README says to "set minSdk to 33 or higher" [V]. The library's `build.gradle` says minSdk 26, compileSdk 35, targetSdk 33 [V]. The authoritative value is the README requirement. We will target minSdk ≥ 33 anyway.
- **Dependencies** (library build.gradle) [V]:
  - Kotlin coroutines, plus `kotlinx-coroutines-rx3`, which implies RxJava3 internally or transitively.
  - protobuf-javalite 3.20
  - commons-io
  - **Retrofit 2.9 + Gson**, used for firmware update checks
  - FlatBuffers
  - desugaring
  - **No Google Play Services** [V].
- **Manifest** [V]:
  - `BLUETOOTH_SCAN` (neverForLocation) and `BLUETOOTH_CONNECT`
  - legacy permissions with maxSdk 30
  - **`INTERNET`**, for firmware updates. It would have to be removed with `tools:node="remove"`.
- **API surface** [V/K]:
  - `PolarBleApiDefaultImpl.defaultImplementation(ctx, setOf(FEATURE_HR, FEATURE_POLAR_ONLINE_STREAMING, FEATURE_POLAR_H10_EXERCISE_RECORDING, FEATURE_BATTERY_INFO, FEATURE_DEVICE_INFO, FEATURE_POLAR_SDK_MODE, FEATURE_POLAR_OFFLINE_RECORDING, FEATURE_POLAR_DEVICE_TIME_SETUP))`
  - `connectToDevice` / `autoConnectToDevice` / `searchForDevice`
  - `startHrStreaming`, `startEcgStreaming`, `startAccStreaming`, `startPpiStreaming`
  - `getAvailableOnlineStreamDataTypes`, `requestStreamSettings`
  - `startRecording` / `stopRecording` / `requestRecordingStatus` / `listExercises` / `fetchExercise` / `removeExercise` (H10)
  - `checkFirmwareUpdate`, `shutDown`.
- **Maintenance:** active, with three releases between 23 Oct and 26 Nov [V].

### 2.2 Licence (`Polar_SDK_License.txt`) [V, paraphrased]

The licence is non-exclusive, non-transferable and free of charge. The grant covers "development, testing ... **solely for purpose of enabling Data transfer between POLAR product and Developer Software**".

Restrictions:
- distribution **only in object-code form**, bundled with your software, to end users
- no express sublicensing
- no use of the Polar name or logo as a trademark, and no implied association without written consent
- not for medical or life-critical use, with an indemnity
- confidentiality clauses
- termination on 90 days' notice, after which you must destroy all copies
- Finnish law.

The README summarises it as "use, copy and modify as long as you include the notice", but the licence text itself is more restrictive [V].

Assessment (not legal advice):
- **GPLv3 app:** **incompatible.** GPLv3 §10 and §12 forbid further restrictions on recipients, and the "system library" exception does not apply. A GPLv3 app linking this SDK cannot be lawfully distributed as a combined work. A special exception added by the copyright holder could fix this, but that adds complexity for any third-party contributor code.
- **Apache-2.0 or MIT app:** permissible. Our code stays Apache-2.0 and the APK bundles a third-party binary under Polar's terms. But:
  - the shipped APK is **not fully FOSS**
  - F-Droid's main repo would reject it, or need a flavour without it [K]
  - IzzyOnDroid would flag a non-free dependency [K]
  - Obtainium and GitHub Releases do not care.
- **Practical risk:** the termination clause and the "object code only" wording against a public GitHub source repo make the long-term status unclear.

### 2.3 Alternatives

| Option | Licence | State (Dec 2026) | Pros | Cons |
|---|---|---|---|---|
| Raw `android.bluetooth` GATT | AOSP | n/a | Zero deps, full control | You must build the op queue, timeouts, the 133 retry logic, CCCD writes, MTU and bonding yourself, which means many subtle bugs |
| Nordic **Android-BLE-Library** 2.x | BSD-3-Clause [K] | Mature and widely deployed. README says it is "getting replaced by our new Kotlin BLE Library" [V] | Built-in request queue, retries, bonding helpers, MTU and priority; battle-tested | Java and callback-first (has Kotlin extensions); maintenance winding down |
| Nordic **Kotlin-BLE-Library** 2.0 | BSD-3-Clause [K] | **2.0.0-alpha** releases; "early development ... not recommended for production" [V] | Modern Flow API | Alpha |
| **Kable** (JuulLabs) | Apache-2.0 [K] | **0.46.1 ("07 Dec", year implied 2026)**; compileSdk 37.2; default MTU request of 517 on connect (0.46.0); `refreshGattCache` [V] | Coroutines/Flow-first, KMP, actively maintained, serialises operations | Pre-1.0 API churn; less built-in bonding UX |
| Polar SDK | Proprietary (see above) | 9.0.0 | ECG, ACC and recordings for free, with vendor-tested quirks | Licence, INTERNET, JitPack, RxJava, Polar-only (FatMaxxer: "doesn't support non-Polar sensors" [V]) |

### 2.4 Recommended architecture

```
:core:sensors-api        (pure Kotlin; no Android)
  interface SensorDevice { id, name, capabilities: Set<Capability>, connectionState: StateFlow }
  sealed Capability: HeartRate(rr: Boolean), Battery, DeviceInfo, CyclingSpeedCadence,
                     RunningSpeedCadence, CyclingPower, Ecg(rateHz), Accelerometer(rates, ranges),
                     InternalRecording, Weight, Pressure ...
  data streams as Flow<Sample> with source timestamps (elapsedRealtimeNanos) + raw payload

:ble:transport           (Kable or Nordic BLE lib; single place that touches BluetoothGatt)
  - per-device serial operation queue, timeouts, retry/backoff, bonding, MTU, priority
  - reconnect supervisor (see §5.6)

:ble:profiles-standard   HRS, BAS, DIS, CSC, RSC, CPS, WSS/BCS, ESS, FTMS parsers (pure, unit-tested)

:ble:polar-extras        (optional module) PMD (ECG/ACC) + PSFTP (H10 recording, time set)
   Variant A: clean-room implementation over :ble:transport  (stays FOSS)
   Variant B: adapter around Polar SDK in a separate "polar-sdk" build flavour (non-free)

:recording               foreground service, session state machine, write-ahead DB
```

The **device registry** chooses profile handlers by discovered services. An H10 then reads as `HeartRate(rr=true) + Battery + DeviceInfo`, plus, if `polar-extras` is present and PMD is discovered, `Ecg(130) + Accelerometer(...) + InternalRecording`.

**What we lose without the Polar SDK in MVP:**
- ECG and ACC streams
- H10 internal recording
- firmware updates (users do these in Polar Flow anyway)
- Polar's vendor-tested quirk handling.

**What we gain:**
- licence freedom (GPLv3 or Apache are both possible)
- no INTERNET
- no JitPack or RxJava
- support for any HRS strap (Garmin HRM-Pro, Wahoo TICKR, Coospo, …)
- one reconnect and queue strategy that we control.

Clean-room PMD/PSFTP is feasible. The PMD frame format is documented in Polar's repo, and the SDK source is readable. But reading SDK source and re-expressing it risks a derivative work under Polar's licence [UNVERIFIED legal question]. Prefer published protocol docs, our own packet captures (nRF Connect, btsnoop HCI log) and a separate implementer.

---

## 3. Lessons from FatMaxxer

Repo: github.com/IanPeake/FatMaxxer [V]

- **Licence:** Apache-2.0 for the author's code. The repo also ships `Polar_SDK_License.txt` and the third-party listing [V].
  - So FatMaxxer is itself an "Apache app plus non-free Polar SDK" bundle, which is exactly the pattern discussed in §2.2.
- **Activity:** about 500 commits, 103 stars, 26 forks, 30 open issues [V]. The last dated note says new builds target Android 13 (SDK 33). The project appears to be in maintenance mode [V].
  - It was delisted from Google Play because the developer refused to publish a personal address. It is now distributed as an APK [V].
- **Connection:** Polar SDK only, H10 and maybe H9. H7 and non-Polar straps are not supported [V].
  - The first connected device becomes the preferred device, and an 8-hex-digit device ID can be set manually.
  - Single BLE connection by default.
  - Recommends H10 FW 3.1.1, which is outdated now that 4.x exists [V].
- **DFA-α1 computation** [V]:
  - two-minute rolling RR window, recomputed every 20 s (configurable)
  - artefact filter: drops a beat when it differs from the previous RR by more than a threshold of 5%, 25% or "Auto" (5% when HR > 90 bpm, 25% when HR < 85 bpm)
  - smoothness-priors detrending (Tarvainen et al.)
  - EJML for matrix algebra
  - GraphView for plots
  - polynomial fitting code from Manas Sharma
  - modelled on Marco Altini's Python colab
  - scale range not stated on the README (the usual choice is n = 4…16 [K])
  - output thresholds α1 = 0.75 (VT1/"FatMax") and 0.5 (VT2).
  - Also shows RMSSD, artefact %, and HR.
- **Extras:**
  - audio and wearable-notification feedback
  - H10 "ECG snapshot around each artefact" (developer mode)
  - **replay of RR.csv at up to 60×**, which is very useful for testing the pipeline offline
  - logs in HRV-Logger format (`rr.log`), `artifacts.log`, `features.csv`.
  - Logs are written to external storage, which breaks on new Android, and cached for about a week with no in-app delete [V].

**Reuse vs rewrite.** Apache-2.0 code can be reused with attribution in either an Apache or a GPLv3 project.
- Reuse as a **reference and test oracle**: artefact rule, window and step, detrending choice, and the `rr.log` import/export format (it is HRV-Logger compatible, so it interoperates with Runalyze, Kubios and intervals.icu workflows).
- Rewrite: everything else (UI, storage, Polar-SDK-bound connection code).
- Build the DFA engine as pure Kotlin with golden-file tests against FatMaxxer and Altini outputs on the same RR files. The physiology agent owns the details.

**Others in this space:**
- **alphaHRV** (Garmin Connect IQ data field, v1.0.04 dated 23.11.2026 [V]): rolling 2-min α1. Users reported uncorrected ectopic beats crashing α1 to 0.4. The developer later said this was fixed [V, forum].
- **Runalyze:** post-hoc α1 with artefact correction from uploaded FIT/RR. Its algorithm is not public [V: no source found].
- **TrueAlpha1** (Connect IQ, beta): claims causal median/MAD artefact correction plus a "<3% quality gate" [V listing, claims UNVERIFIED].
- **AI Endurance:** does post-hoc α1 from uploaded files [K, not re-checked].
- Lessons for us:
  - (1) artefact handling dominates the result
  - (2) gate α1 output on artefact % (for example, hide or flag it above 3–5%)
  - (3) keep raw RR so data can be re-analysed post-hoc with better filters.

---

## 4. Lessons from Gadgetbridge

Repo: codeberg.org/Freeyourgadget/Gadgetbridge

- **Licence: AGPL-3.0** (docs too; logo CC BY-SA 4.0) [V].
  - Copying code means our app must be AGPL-3.0 or GPLv3 combined under AGPL §13 terms. AGPLv3 and GPLv3 have explicit mutual-combination clauses, and the combined work's AGPL parts keep the network clause.
  - An Apache-2.0 project **cannot** take Gadgetbridge code.
  - Recommendation: learn from it, do not copy it, unless the project picks GPLv3 or AGPLv3 deliberately.
- **Polar support:** H10 and H9 are "partially supported".
  - Supported: HR readings and settings for ANT+, GymLink, dual connection and HR broadcast. Initial pairing works without Polar Flow.
  - Added in PR #4752 [V].
  - Gadgetbridge also has a "generic HR sensor" path (PR #5124, merge status [UNVERIFIED]) that stores only live HR while connected [V].
  - **No RR/HRV recording, no ECG, no workout sessions** for H10 in Gadgetbridge [V, by the absence of those features from the feature list].
- **BLE architecture** (from source knowledge, [K]): see the table below.

| What Gadgetbridge does | Our take |
|---|---|
| `BtLEQueue` runs one worker thread per device and executes `Transaction`s built with `TransactionBuilder` (`read`, `write`, `notify`, `wait`, `requestMtu`, custom `BtLEAction`s). Each action blocks until its GATT callback arrives | Learn the "transaction of ordered actions" model; implement it with coroutines and a Mutex or Channel instead of threads |
| Per-device `AbstractBTLEDeviceSupport` subclasses, with profile helpers (e.g. `HeartRateProfile`, `BatteryInfoProfile`, `DeviceInfoProfile`) | Learn: reusable profile parsers decoupled from device classes |
| Reconnect logic: `autoConnect` GATT plus a newer background scan-based reconnect service; settings for "auto reconnect" | Learn: combine `autoConnect=true` with scan-triggered direct connects (see §5.6) |
| Activity model: per-minute `ActivitySample` (steps, HR, intensity, kind) plus `BaseActivitySummary` for workouts, in greenDAO | **Avoid**: it is tuned for 24/7 band summaries, not high-rate session data. We need a session → stream → sample model with raw RR |
| GPX export through `GPXExporter` for workouts with GPS tracks from watches | Learn the format details. We will write our own GPX 1.1 + TrackPointExtension (HR, cadence) and FIT/TCX |

  - Gadgetbridge struggles with Android background limits and runs a permanent FGS.
  - Its large device matrix makes its code generic and verbose.

---

## 5. Android platform requirements

### 5.0 Target platform

- **GrapheneOS on Pixel 8 Pro today:** latest **2026120600**, based on **Android 17 QPR2** (initial QPR2 release 2026120400), patch level 2026-12-05. The Pixel 8 Pro is fully supported [V].
- Android 17 = **API 37**. QPR2 is "API 37.2" in Google's new minor-SDK scheme [V, Android 17 behaviour page mentions "API level 37.2"].
- Recommendation: **targetSdk 37, compileSdk 37 (minor 2 if needed), minSdk 33 or 34.**
  - 34 gives typed FGS rules everywhere and simpler code.
  - Single user means minSdk 35 or 36 is also acceptable. Pick ≥ 34.

### 5.1 BLE permissions

```xml
<uses-permission android:name="android.permission.BLUETOOTH_SCAN"
                 android:usesPermissionFlags="neverForLocation" />
<uses-permission android:name="android.permission.BLUETOOTH_CONNECT" />
<uses-feature android:name="android.hardware.bluetooth_le" android:required="true" />
```

- `neverForLocation` removes the location requirement for BLE scans. The trade-off is that some beacon-like advertisements are filtered out [K]. This is irrelevant for HR straps.
- Both permissions sit in the `NEARBY_DEVICES` runtime group [K].
- Android 17's new `ACCESS_LOCAL_NETWORK` (LAN) is **not needed** [V].
- With CompanionDeviceManager, the association dialog itself performs discovery, so `BLUETOOTH_SCAN` is only needed for our own reconnect scans [K].

### 5.2 Foreground service types (verified against the current docs [V])

| Type | Manifest permission | Runtime prerequisite |
|---|---|---|
| `connectedDevice` | `FOREGROUND_SERVICE_CONNECTED_DEVICE` | Granted `BLUETOOTH_CONNECT` (or `BLUETOOTH_SCAN` / `BLUETOOTH_ADVERTISE`), or a manifest `CHANGE_NETWORK_STATE`, `NFC` etc. |
| `location` | `FOREGROUND_SERVICE_LOCATION` | Location services on, plus `ACCESS_FINE_LOCATION` or `ACCESS_COARSE_LOCATION`. **While-in-use restriction**: cannot be started from the background without `ACCESS_BACKGROUND_LOCATION` |
| `health` | `FOREGROUND_SERVICE_HEALTH` | **Either** a manifest `HIGH_SAMPLING_RATE_SENSORS` (a normal install-time permission) **or** one of: `BODY_SENSORS` (≤ API 35), `READ_HEART_RATE`, `READ_SKIN_TEMPERATURE`, `READ_OXYGEN_SATURATION`, `ACTIVITY_RECOGNITION`. Body-sensor reads are while-in-use restricted unless `READ_HEALTH_DATA_IN_BACKGROUND` (API 36) is granted. Description: "long-running use cases to support apps in the fitness category such as exercise trackers" |

Plan:
- Declare `android:foregroundServiceType="location|connectedDevice|health"`.
- Call `startForeground(id, notif, typesSubset)` with only the types the session needs. An HRV-only overnight session uses `connectedDevice|health` with no GPS.
- Declare `HIGH_SAMPLING_RATE_SENSORS`. We will probably also read the barometer, so it is legitimate, and it satisfies the `health` prerequisite without a runtime prompt.
- None of these types has a runtime limit. `dataSync` (6 h/24 h on Android 15+) and `mediaProcessing` do. **Never use `dataSync` for recording** [V].
- **Start the FGS only from a user action** (Start button, notification action, Quick Settings tile, widget). Background FGS starts are blocked except for exemptions, which include CDM-associated apps and battery-optimisation-exempt apps [K].
- Android 15+ forbids several FGS types from `BOOT_COMPLETED` [V]. Do not auto-resume after reboot. Show a "session interrupted, resume?" notification instead.
- **Android 17 background audio hardening:** apps targeting 37 may only play audio (voice cues, HR-zone beeps) while visible, or from an FGS that has while-in-use capability [V]. Our location/health FGS started from the foreground qualifies. Test that TTS cues keep working with the screen off.
- **Android 17 app memory limits** apply to all apps [V]. Do not buffer hours of ECG or ACC in RAM. Stream to disk. Use `ApplicationExitInfo.REASON_MEMORY_LIMITER` (API 37.2) to diagnose kills.
- **Android 17 Safer Native DCL**: native libraries loaded with `System.load()` must be read-only files [V]. This only matters if we ever load native code dynamically. Don't.

### 5.3 Doze, battery optimisation and wake locks

- **An FGS alone keeps the process alive but does not keep the CPU awake** [K]. Both BLE notifications and GPS fixes wake the CPU through their callbacks. Our own timers (1 s tick, autosave, reconnect backoff) do not.
- Hold a **`PARTIAL_WAKE_LOCK` for the whole recording**, as OpenTracks does [K]. The battery cost is minor compared with GPS.
- Request **`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`** with the direct-intent dialog. This is allowed outside Play [K]. It also gives FGS background-start exemptions.
  - On GrapheneOS the "unrestricted" battery mode is user-settable as usual.
- Do not rely on `AlarmManager` or WorkManager during a session. Coroutines in the FGS are enough.

### 5.4 Notification and Live Updates

- `POST_NOTIFICATIONS` (API 33+) is a runtime permission. If it is denied, the FGS still runs but the notification is hidden from the shade. Ask for it.
- Ongoing notification:
  - `setOngoing`, `setUsesChronometer`, `FOREGROUND_SERVICE_IMMEDIATE`
  - actions Pause, Lap, Stop (Stop goes through a confirm screen)
  - update at most about once per second, or better every 5 s, to save battery.
- **Live Updates** (Android 16+; enabled from QPR1) [V]:
  - `Notification.ProgressStyle` / `NotificationCompat` with `requestPromotedOngoing(true)`
  - manifest `POST_PROMOTED_NOTIFICATIONS`
  - check `NotificationManager.canPostPromotedNotifications()`
  - deep-link `Settings.ACTION_MANAGE_APP_PROMOTED_NOTIFICATIONS`.
  - Google says Live Updates fit "ongoing, user-initiated, time-sensitive" activities, which a workout is.
  - Whether GrapheneOS SystemUI shows promoted chips exactly like stock Pixel is **[UNVERIFIED]**. It is AOSP SystemUI, so likely yes.
  - Ship with a graceful fallback.

### 5.5 Process death and session recovery (write-ahead design)

- **Single source of truth is the DB**: SQLite through Room or SQLDelight, in WAL mode, with `synchronous=NORMAL`.
  - `session` row: state = RECORDING, PAUSED or FINISHED; start time; the sensor and GPS config; `last_heartbeat_at`.
  - Append-only sample tables: `rr(session_id, t_ns, rr_1024)`, `hr`, `location(t, lat, lon, alt, acc, speed, bearing, vAcc)`, `pressure`, `event(lap/pause/resume/reconnect/gap)`, and optionally ECG and ACC as blobs per chunk.
  - Batch inserts every 1–5 s from an in-memory ring buffer, in one transaction. Worst-case loss is one batch.
- Use `Service.onStartCommand` → `START_STICKY`.
  - On a restart with a null intent: load the `RECORDING` session, call `startForeground` immediately, reconnect sensors, re-register GPS, and insert a `gap` event covering the missing interval.
  - **Caveat:** after a background restart, the `location` FGS type requires `ACCESS_BACKGROUND_LOCATION` (while-in-use restriction) [V]. Either request background location (OpenTracks requires it [V]) or degrade to `connectedDevice|health` and ask the user to reopen the app.
  - Recommend requesting "Allow all the time" location with a clear explanation, as the robust choice.
- On app start, check for an unfinished session. If its heartbeat is stale, offer Resume or Finish, and finalise the summary from the samples.
- Log `ApplicationExitInfo` on each start into an in-app diagnostics screen.
- Keep derived metrics (distance, α1, zones) **re-computable** from raw samples. Never store them only in memory.

### 5.6 Auto-reconnect strategy and BLE gotchas

1. **Pairing and first connect:**
   - Use a CDM `AssociationRequest` with a `BluetoothLeDeviceFilter` on service UUID 0x180D.
   - Bond if the device needs encryption (H10 FW 4.x secure mode) or if we want address resolution.
   - Persist the address and association ID.
2. **Connect** with `device.connectGatt(ctx, autoConnect=false, cb, TRANSPORT_LE)` for a fast first attempt (about 30 s timeout).
   - Then discover services, request MTU (Kable defaults to 517 [V]), and enable the CCCD on 0x2A37.
   - Also enable PMD when ECG or ACC is needed, with `requestConnectionPriority(HIGH)` while streaming and BALANCED otherwise.
3. **On disconnect during a session:**
   - Record a `disconnect` event and **always `gatt.close()`**. Leaked `BluetoothGatt` objects cause status 133 and client-slot exhaustion [K].
   - Then start **`connectGatt(autoConnect=true)`**. The controller reconnects whenever the strap advertises, with no timeout and low power [K].
   - In parallel, run a filtered low-latency scan for 30 s, then fall back to a balanced scan. Screen-off scans need ScanFilters [K]. On a hit, cancel and connect directly.
   - Use exponential backoff for direct attempts.
   - Surface "sensor lost for N s" in the notification.
4. **Status 133 (GATT_ERROR):** close, wait about 500–1000 ms, retry, with at most N consecutive failures. If it persists, refresh the GATT cache (Kable has `refreshGattCache` [V]) or toggle bonding.
5. **CDM presence:**
   - `startObservingDevicePresence` (API 33+; API 36 adds `ObservingDevicePresenceRequest` [K]) plus a `CompanionDeviceService` gives `onDeviceAppeared` callbacks even when the app is not running.
   - It also allows FGS starts from the background [K].
   - Declare `REQUEST_COMPANION_RUN_IN_BACKGROUND` and `REQUEST_COMPANION_START_FOREGROUND_SERVICES_FROM_BACKGROUND` [K], plus `BIND_COMPANION_DEVICE_SERVICE` on our own service. Polar SDK 8.6.0 removed its own declaration of the latter [V].
   - **Use presence events only to prepare** (for example, show "strap detected — start session?"). **Do not** auto-start recording.
6. **Bonding:**
   - Android 16 tightened bond-loss handling.
   - Android 17 adds **autonomous re-pairing**: the system re-bonds after user consent, adds `EXTRA_PAIRING_CONTEXT`, and sends `ACTION_KEY_MISSING` only if re-pairing fails [V]. Listen for these and do not fight the system dialog.
7. Run **one GATT operation at a time per device**: one outstanding read, write or descriptor op. Notifications can arrive during ops. Use timeouts of 5–10 s per op.
8. Write the CCCD after every reconnect. Subscriptions are not persisted for unbonded devices [K].
9. **Timestamps:** use `SystemClock.elapsedRealtimeNanos()` for every sample from every source. Location has its own `getElapsedRealtimeNanos()`. Wall-clock time can jump.

---

## 6. GrapheneOS specifics

- **No Play Services by default.**
  - `FusedLocationProviderClient` (GMS) is unavailable unless sandboxed Play is installed. Even then, GrapheneOS reroutes Play geolocation to its own reimplementation by default [V].
  - **Use `android.location.LocationManager`:**
    - `GPS_PROVIDER` for tracks (raw GNSS fixes, about 1 Hz).
    - `FUSED_PROVIDER` (API 31+, the AOSP fused provider in the platform [K]), optionally, for a first fix indoors or near buildings.
    - `NETWORK_PROVIDER` is backed by **GrapheneOS's own network location**. It is opt-in under Settings › Location › Location services › Network location, uses Wi-Fi APs (cell towers as fallback), queries Apple's service via a GrapheneOS proxy or directly, and caches results in memory for 15 min [V].
  - Never use network or fused fixes in the recorded track. Use them only for a "warm start" UX.
  - Assisted GNSS: PSDS/XTRA almanac downloads and SUPL go through GrapheneOS servers or a proxy by default [V]. Time to first fix is therefore fine without Google.
- **Network permission:** GrapheneOS adds a toggle that is on by default for user apps. A blocked app sees "network down" [V].
  - **Our plan: declare no `INTERNET` permission at all.** Then the toggle does not even appear, and "no data leaves the device" is provable from the manifest.
  - Consequences:
    - (a) No online map tiles. Use offline vector maps from user-provided files via SAF (MBTiles/PMTiles with MapLibre, or Mapsforge `.map` files), or ship a separate optional "online maps" build or flavour.
    - (b) No DEM downloads. Users import DEM tiles (SRTM/Copernicus GeoTIFF/HGT) manually.
    - (c) Remove `INTERNET` contributed by libraries (Polar SDK, some map SDKs) with `tools:node="remove"` and check the merged manifest in CI.
- **Sensors permission** (GrapheneOS-only): covers accelerometer, gyroscope, compass, **barometer** and thermometer. It is on by default but users can make it off by default for new apps. When off, apps get zeroed data and no events, plus a notification [V].
  - Detect missing pressure events and tell the user to enable "Sensors" for the app.
  - `BODY_SENSORS` and `ACTIVITY_RECOGNITION` are separate permissions [V].
- **Storage Scopes:** apps can always use their own files [V].
  - Use app-private storage for the DB.
  - Export (GPX/FIT/CSV, DB backup) through the **Storage Access Framework** (`ACTION_CREATE_DOCUMENT`, `ACTION_OPEN_DOCUMENT_TREE`).
  - Request no storage permissions. This sidesteps Storage Scopes entirely.
- **Exploit protections:**
  - hardened_malloc, plus hardware memory tagging (MTE) on Pixel 8-class devices [V].
  - Users can enable per-app compatibility toggles after a crash report [V].
  - Forum reports show some third-party apps with native code (e.g. an Organic Maps MTE crash, and OsmAnd native crashes) hitting MTE or hardened_malloc bugs [V, forum]. No MapLibre-specific report was found [V: none found].
  - Guidance:
    - Keep native code minimal.
    - If we use MapLibre Native, test with memory tagging on and hardened_malloc on.
    - Document the compatibility toggle as a fallback.
    - Pure-Kotlin data paths (BLE, DB through the platform SQLite, DFA) are unaffected.
  - Whether MTE is on by default for *user-installed* apps in the current release is **[UNVERIFIED]**. Test it.
- **Bluetooth auto-off timer:** an optional GrapheneOS feature that turns BT off after a timeout [V]. We believe it only triggers when no device is connected [UNVERIFIED]. During a long reconnect window, BT could be switched off.
  - Watch `BluetoothAdapter.ACTION_STATE_CHANGED`.
  - Show "Bluetooth was turned off" in the session notification.
  - Explain the setting in onboarding.
  - (The Wi-Fi auto-off timer is irrelevant.)
- **Health Connect:** on Android 14+ it is a framework or mainline module, part of the OS [V Google docs]. Google's docs still say "requires Google Play services". Reports suggest it works on GrapheneOS without sandboxed Play (e.g. the Luma viewer claims this) [V third party, **UNVERIFIED** first-party].
  - Treat it as **optional export later**, never as storage.
  - Note that the `health` FGS prerequisite `READ_HEART_RATE` is a Health Connect permission. We avoid it by using `HIGH_SAMPLING_RATE_SENSORS`.
- **Barometer:** the Pixel 8 Pro has a pressure sensor [K]. It is accessed through `Sensor.TYPE_PRESSURE` and gated by GrapheneOS's Sensors toggle (above).
- **GNSS on Pixel 8 Pro:**
  - Dual-frequency L1+L5 (E1/E5a) multi-constellation [K, widely reported; **UNVERIFIED** this session]. This gives better urban and tree-cover accuracy.
  - Raw measurements through `GnssMeasurementsEvent` / `GnssStatus` [K]. Use `GnssStatus` for satellite count and C/N0 in the UI.
  - Raw pseudorange or carrier-phase post-processing is **not MVP**. It is a research toy.
  - "Force full GNSS measurements" (a developer option) disables duty cycling but costs battery [K].

---

## 7. GPS track recording quality

**OpenTracks** (Apache-2.0; moved to Codeberg, and the GitHub repo is archived) [V]:
- Fork of Google My Tracks with GMS, Protobuf and ANT+ removed. No Play Services. "Internet is not used".
- Supports BLE HR, CSC, RSC, cycling power and barometric altitude via BLE Environmental Sensing.
- Requires `ACCESS_FINE_LOCATION` and `ACCESS_BACKGROUND_LOCATION`. Exports GPX/KML/KMZ.
- Its Apache code (sensor parsers, track-point filtering) **can be reused with attribution** in Apache or GPLv3 projects.
- Default recording settings [V, settings.xml]:

| Setting | Default | Range |
|---|---|---|
| `recordingDistanceInterval` | **10 m** | 1–100 |
| `maxRecordingDistance` | **200 m** (larger jumps start a new segment) | |
| `recordingGpsAccuracy` | **50 m** (fixes with worse accuracy are dropped) | 10–2000 |
| `idleSpeedDuration` | **10 s** (auto-pause idle detection) | |
| `minRecordingIntervalV2` | 0 (as fast as fixes arrive) | |

**FitoTrack** (codeberg.org/jannis/FitoTrack): **GPL-3.0-or-later** [V]. Its ideas can be studied, but copying its code forces GPLv3. Version 16.x is on F-Droid [V].

Recommended pipeline:
1. **Acquire:** `requestLocationUpdates(GPS_PROVIDER, LocationRequest(intervalMillis=1000, minUpdateDistance=0, quality=HIGH_ACCURACY))`.
   - Store **every raw fix**: lat, lon, alt (WGS84 ellipsoid), `verticalAccuracyMeters`, `accuracy`, `speed` plus `speedAccuracyMetersPerSecond`, `bearing`, elapsedRealtimeNanos, satellites. This costs about 3600 rows/h, which is trivial.
   - Optionally store `getMslAltitudeMeters()` (API 34+).
2. **Filter for stats and display** (derived, re-computable):
   - Drop fixes with horizontal accuracy > 20–30 m, or > 50 m as in OpenTracks.
   - Reject implied speed > sport-specific maximum (outlier jumps).
   - Ignore the first fixes until accuracy has stabilised.
3. **Smooth:** a constant-velocity Kalman filter in a local ENU frame, using `accuracy` as measurement noise and Doppler `speed` as a velocity observation. The simpler alternative is a 5-point moving or median filter.
   - **Doppler speed from GNSS is more accurate than differencing positions.** Use it for pace and auto-pause.
4. **Distance:** sum of haversine segments over the *smoothed* track, counting only segments above a minimum step (about 2–5 m) to suppress jitter. Use Vincenty or an ellipsoid model only if needed.
   - Running at a standstill otherwise accumulates "GPS drift distance". OpenTracks' 10 m distance interval serves the same purpose.
5. **Auto-pause:** Doppler speed below a threshold (walk 0.5 m/s, run 1.0, ride 1.5) for 5–10 s pauses. Above the threshold for 2–3 s resumes. Store pause events; do not delete samples.
6. **Elevation:** GPS altitude is noisy (vertical error about 1.5× horizontal). Fuse with the barometer:
   - Sample pressure at 1–5 Hz and low-pass it.
   - Convert to altitude with the international barometric formula.
   - Calibrate the offset from GPS MSL altitude over the first minutes, weighted by `verticalAccuracy`, or from a DEM lookup at the start point if offline DEM tiles are available.
   - Use a complementary filter (baro for short-term changes, GPS or DEM for slow drift).
   - Compute total ascent with a hysteresis threshold of about 3 m.
   - Weather fronts drift by about 1 hPa ≈ 8 m per hour or so. Long sessions need the slow GPS or DEM correction.
   - DEM-only correction after the session ("elevation correction") is a later feature and needs offline DEM files (no INTERNET).
7. **Export:** GPX 1.1 with Garmin TrackPointExtension v2 (hr, cad, atemp), TCX, and FIT later. Pauses become separate `<trkseg>` elements.

---

## 8. Other sensors later: keep the architecture open

Standard GATT profiles (Bluetooth SIG) and how cheap each is:

| Sensor class | Service | Key characteristic(s) | Cost |
|---|---|---|---|
| Any HR strap / armband | HRS 0x180D | 0x2A37 | MVP |
| Running speed & cadence (footpod, some straps) | RSC 0x1814 | RSC Measurement 0x2A53, Feature 0x2A54 | Low |
| Cycling speed & cadence | CSC 0x1816 | CSC Measurement 0x2A5B (cumulative wheel and crank revs plus 1/1024 s event times; handle wrap-around) | Low |
| Cycling power meter | CPS 0x1818 | CP Measurement 0x2A63 (power plus optional crank/wheel data, pedal balance), Feature 0x2A65, Control Point 0x2A66 | Medium |
| Smart trainers / treadmills / rowers | FTMS 0x1826 | Indoor Bike Data 0x2AD2, Treadmill 0x2ACD, Rower 0x2AD1, Control Point 0x2AD9 | Medium (read), high (control) |
| Scales | Weight Scale 0x181D (0x2A9D), Body Composition 0x181B (0x2A9C), often with User Data 0x181C | Indications, user index | Medium. Many cheap scales are proprietary instead (Gadgetbridge and openScale have parsers; openScale is GPLv3 [K]) |
| BLE barometer / temperature | ESS 0x181A | Pressure 0x2A6D, Temperature 0x2A6E | Low (OpenTracks supports it [V]) |
| Pulse oximeter | PLX 0x1822 | 0x2A5E / 0x2A5F | Low |
| Glucose / CGM | 0x1808 / 0x181F | n/a | Out of scope |

Design rules that keep these cheap:
- Use capability-based device modelling (§2.4).
- Keep profile parsers as pure functions from bytes to typed samples, with test vectors.
- Use one transport queue and one reconnect supervisor for all devices.
- Make the session schema accept N streams with a `source_device_id` and `stream_type`, rather than fixed columns.
- Allow multiple simultaneous connections (e.g. H10 + power meter + footpod). Android handles about 4–7 concurrent LE links comfortably [K].
- ANT+ is impossible without dongle hardware on the Pixel and should not be planned for.

---

## 9. MVP vs later

**MVP:**
- Generic HRS (HR + raw RR in 1/1024 s ticks, contact, energy), BAS, DIS.
- CDM pairing plus bonding that works with H10 FW 4.x.
- Robust reconnect (autoConnect plus scan, 133 handling, gap events).
- FGS `location|connectedDevice|health`, partial wake lock, battery exemption prompt, write-ahead DB, session recovery after process death, ongoing notification (Live Update if available).
- GPS_PROVIDER 1 Hz raw storage, accuracy filter, Doppler-based auto-pause, smoothed distance, barometric elevation with GPS calibration.
- GPX export via SAF. RR export in HRV-Logger-compatible CSV (FatMaxxer- and Runalyze-friendly).
- No INTERNET permission. Diagnostics screen (exit reasons, BT events, sensor gaps).

**Later:**
- Polar extras (ECG and ACC through PMD; H10 internal recording through PSFTP, only if FW 4.x access control permits).
- CSC/RSC/CPS sensors, FTMS, scales.
- Offline maps (MapLibre or Mapsforge from user files), offline DEM elevation correction.
- FIT export, optional Health Connect export.
- GNSS raw-measurement insights, CDM presence-based "strap detected" prompt.

---

## 10. Open questions / to test on the device

1. Does H10 FW 4.3.2 with secure mode **on** stream HRS to an app that does not bond? Does it require `createBond()`? Can a non-Polar app start, stop and fetch internal recordings under the FW 4.0.4 access-control rule?
2. Does the GrapheneOS Bluetooth auto-off timer ever fire while an LE link is up or an autoConnect attempt is pending?
3. Are Live Updates (promoted ongoing notifications) rendered on GrapheneOS Android 17 QPR2?
4. Is MTE enabled by default for user apps, and does MapLibre Native run cleanly under it?
5. Real overnight battery cost with H10 HRS + partial wake lock + no GPS (target < 5%/8 h) [UNVERIFIED].
6. Polar SDK release year labels (9.0.0 "26 Nov") and the README/gradle minSdk mismatch (33 vs 26).

---

## Sources

Polar
- Polar BLE SDK repo/README: https://github.com/polarofficial/polar-ble-sdk
- Releases (9.0.0, 8.6.0, 8.5.0): https://github.com/polarofficial/polar-ble-sdk/releases
- Licence: https://github.com/polarofficial/polar-ble-sdk/blob/master/Polar_SDK_License.txt
- H10 product capabilities: https://github.com/polarofficial/polar-ble-sdk/blob/master/documentation/products/PolarH10.md
- Offline recording doc: https://github.com/polarofficial/polar-ble-sdk/blob/master/documentation/SdkOfflineRecordingExplained.md
- Library build.gradle: https://github.com/polarofficial/polar-ble-sdk/blob/master/sources/Android/android-communications/library/build.gradle
- H10 FW notes: https://support.polar.com/en/updates/polar-h10-firmware-update-311 · https://support.polar.com/en/updates/polar-h10-firmware-update-320 · https://support.polar.com/en/updates/polar-h10-firmware-update-331 · https://support.polar.com/en/updates/polar-h10-firmware-update-404 · https://support.polar.com/en/updates/polar-h10-firmware-update-4110 · https://support.polar.com/en/updates/polar-h10-42-firmware-update · https://support.polar.com/en/updates/polar-h10-43-firmware-update
- Secure mode commentary: https://the5krunner.com/2026/11/21/quick-read-polar-h10-secure-mode/ · https://forums.zwift.com/t/polar-h10-doesn-t-show-heart-rate-over-bluetooth-since-firmware-4-x/667393
- H10 manual (security): https://support.polar.com/e_manuals/h10-heart-rate-sensor/polar-h10-user-manual-english/security.htm

Reference apps
- FatMaxxer: https://github.com/IanPeake/FatMaxxer
- Gadgetbridge Polar page: https://gadgetbridge.org/gadgets/hr-bands/polar/ · generic support: https://gadgetbridge.org/gadgets/generic-support/ · PR #5124: https://codeberg.org/Freeyourgadget/Gadgetbridge/pulls/5124
- OpenTracks: https://github.com/OpenTracksApp/OpenTracks (archived) · settings defaults: https://codeberg.org/OpenTracksApp/OpenTracks/raw/branch/main/src/main/res/values/settings.xml
- FitoTrack: https://f-droid.org/packages/de.tadris.fitness/ · https://wiki.openstreetmap.org/wiki/FitoTrack
- alphaHRV threads: https://forums.garmin.com/developer/connect-iq/f/showcase/285087/alphahrv-datafield-for-real-time-dfa-of-heart-rate-variability · https://forum.intervals.icu/t/alphahrv-update/27239?page=17 · https://forum.intervals.icu/t/hrv-guided-training/3436?page=14

BLE libraries
- Nordic Android-BLE-Library: https://github.com/NordicSemiconductor/Android-BLE-Library
- Nordic Kotlin-BLE-Library: https://github.com/NordicSemiconductor/Kotlin-BLE-Library
- Kable releases: https://github.com/JuulLabs/kable/releases

Android
- FGS types: https://developer.android.com/develop/background-work/services/fgs/service-types
- Android 17 behaviour changes (all apps): https://developer.android.com/about/versions/17/behavior-changes-all
- Android 17 behaviour changes (target 37): https://developer.android.com/about/versions/17/behavior-changes-17
- Live Updates: https://developer.android.com/develop/ui/views/notifications/live-update · https://developer.android.com/about/versions/16/features/progress-centric-notifications
- Companion device pairing: https://developer.android.com/guide/topics/connectivity/companion-device-pairing
- Health Connect availability: https://developer.android.com/health-and-fitness/guides/health-connect/plan/availability

GrapheneOS
- Releases: https://grapheneos.org/releases
- Features: https://grapheneos.org/features
- Android 17 port: https://discuss.grapheneos.org/d/36469-grapheneos-has-been-ported-to-android-17-and-official-releases-are-coming-soon
- Network location: https://discuss.grapheneos.org/d/21244-grapheneos-network-based-location-service-improvements
- MTE app crash discussions: https://discuss.grapheneos.org/d/41712-memory-tagging-on-all-app-crashes-we-need-a-way-to-detect-these · https://discuss.grapheneos.org/d/27759-osmand-crashing
- Health Connect on GrapheneOS: https://discuss.grapheneos.org/d/29562-is-health-connect-able-to-track-steps-in-grapheneos · https://codeberg.org/beppi/luma-health

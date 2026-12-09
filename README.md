<img src="assets/icon.svg" width="64" height="64" alt="">

# Athlete

A local-first Android training companion for strength, endurance and training plans.
No account, no cloud; the app does not request network access.

**Status:** stage 0 of the [specification](docs/SPEC.md) (German). The app currently only proves the
release pipeline: it counts its launches in a local database so that an update can be seen to keep data.
The plan exchange format is implemented and tested as a library (`core/plan`, see
[docs/formats/plan-format.md](docs/formats/plan-format.md)).

## Install and update with Obtainium

Releases are signed APKs for arm64 devices running Android 14 or newer.

| Channel | App ID | Obtainium setup |
|---|---|---|
| Stable | `malteish.athlete` | Add `https://github.com/malteish/athlete`. Leave pre-releases excluded. |
| Nightly | `malteish.athlete.nightly` | Add the same URL as a second app, include pre-releases and filter release titles by `Nightly`. |

Both channels install side by side and keep separate data.

Before the first install, compare the signing certificate (for example with
[AppVerifier](https://github.com/soupslurpr/AppVerifier)) with these SHA-256 fingerprints:

```
Stable   37:D7:83:59:D9:3E:FB:73:0D:05:8A:E6:44:DB:38:C9:92:CB:B6:54:C8:94:B8:3C:2A:8D:ED:D5:D1:CB:6B:2A
Nightly  23:A2:26:16:BD:A2:AF:80:6D:4D:E5:F0:0B:3D:20:3B:F2:5A:29:F8:1C:66:E1:16:67:7F:1B:5F:C5:DC:62:3E
```

## Build

Requires JDK 21 and the Android SDK (`ANDROID_HOME`).

```
./gradlew :core:plan:test :app:testStableDebugUnitTest   # unit tests
./gradlew :app:assembleStableDebug                       # debug APK
```

Releasing is described in [docs/RELEASING.md](docs/RELEASING.md).

## Licence

MIT, see [LICENSE](LICENSE). Released APKs include the Polar BLE SDK under its own licence, see
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

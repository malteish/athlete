# Releasing

## Channels

| | Stable | Nightly |
|---|---|---|
| Trigger | pushing a tag `vX.Y.Z` | daily at 03:17 UTC if `main` changed, or manually |
| App ID | `malteish.athlete` | `malteish.athlete.nightly` |
| Version name | `X.Y.Z` | `0.0.0-<date>-<time>-nightly` |
| Version code | `X·1 000 000 + Y·10 000 + Z·100` | minutes since 1970 |
| GitHub release | normal release, asset `athlete-X.Y.Z.apk` | pre-release titled `Nightly …`, last five kept |

Tags are never moved or reused. Minor and patch numbers stay below 100.

Data moves between the channels only through backup and restore.

## One-time setup (repository admin)

The signing keys are not in the repository. Each release job reads them from the GitHub
environment `release`:

| Secret | Content |
|---|---|
| `ATHLETE_STABLE_KEYSTORE_BASE64` | `base64 -w0 athlete-stable.p12` |
| `ATHLETE_STABLE_KEYSTORE_PASSWORD` | password of that keystore |
| `ATHLETE_NIGHTLY_KEYSTORE_BASE64` | `base64 -w0 athlete-nightly.p12` |
| `ATHLETE_NIGHTLY_KEYSTORE_PASSWORD` | password of that keystore |

Put the four secrets into one file `release.env`, one `NAME=value` line each, and keep it out of
the repository. From the folder that holds the key files:

```
{
  printf 'ATHLETE_STABLE_KEYSTORE_BASE64=%s\n'    "$(base64 -w0 athlete-stable.p12)"
  printf 'ATHLETE_STABLE_KEYSTORE_PASSWORD=%s\n'  "$(tr -d '\n' < athlete-stable.password)"
  printf 'ATHLETE_NIGHTLY_KEYSTORE_BASE64=%s\n'   "$(base64 -w0 athlete-nightly.p12)"
  printf 'ATHLETE_NIGHTLY_KEYSTORE_PASSWORD=%s\n' "$(tr -d '\n' < athlete-nightly.password)"
} > release.env
```

Then create the environment and load all four secrets from that file with the GitHub CLI:

```
gh api --method PUT repos/maltekeil/athlete/environments/release
gh secret set --repo maltekeil/athlete --env release --env-file release.env
gh secret list --repo maltekeil/athlete --env release
```

The first command is safe to repeat; the last one should list the four names. `release.env`
alone is enough to sign updates, so store it like the keystores and delete working copies.

Recommended repository settings: restrict the `release` environment to the `main` branch and
`v*` tags, and add a tag ruleset that forbids deleting or moving `v*` tags.

Keep two offline copies of both keystores and their passwords, and confirm that the copies open
(`keytool -list -keystore athlete-stable.p12`). If the stable key is lost, existing installations
can no longer be updated; users would have to reinstall and restore a backup.

## What the pipeline checks before publishing

`scripts/verify-apk.sh` refuses an APK unless

- its signature verifies and comes from the certificate recorded in `config/signing-certs.properties`,
- its app ID and version name match the channel and tag,
- it requests only the permissions listed in `config/allowed-permissions.txt`
  (network access is not among them; libraries cannot add it unnoticed).

Each published APK carries a GitHub build provenance attestation:
`gh attestation verify athlete-X.Y.Z.apk --repo maltekeil/athlete`.

## Making a release

```
git tag v0.1.0
git push origin v0.1.0
```

## Stage-0 acceptance on the device

1. Install the stable release through Obtainium and open it a few times; note the launch counter.
2. Publish a higher version, let Obtainium update, open the app: the counter continues and
   "first launch" is unchanged.
3. Add the nightly channel as a second Obtainium app: it installs next to the stable app with its
   own counter, and the stable entry never offers a nightly build.

#!/usr/bin/env bash
# Verifies a release APK before it is published:
#   signature, signing certificate, application ID, version name and requested permissions.
# Usage: verify-apk.sh <apk> <channel: stable|nightly> [expected-version-name]
# With VERIFY_PERMISSIONS_ONLY=1 the signing checks are skipped (for unsigned or debug-signed CI builds).
set -euo pipefail

apk="$1"
channel="$2"
expected_version="${3:-}"
root="$(cd "$(dirname "$0")/.." && pwd)"

: "${ANDROID_HOME:?ANDROID_HOME must point to the Android SDK}"
build_tools="$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)"
apksigner="$build_tools/apksigner"
aapt2="$build_tools/aapt2"

fail() { echo "verify-apk: $*" >&2; exit 1; }

case "$channel" in
  stable) expected_id="malteish.athlete" ;;
  nightly) expected_id="malteish.athlete.nightly" ;;
  *) fail "unknown channel '$channel'" ;;
esac

expected_cert="$(grep "^$channel=" "$root/config/signing-certs.properties" | cut -d= -f2 | tr -d ':' | tr 'A-F' 'a-f')"
[ -n "$expected_cert" ] || fail "no expected certificate for channel '$channel'"

if [ "${VERIFY_PERMISSIONS_ONLY:-0}" != 1 ]; then
signer_info="$("$apksigner" verify --verbose --print-certs "$apk")" || fail "signature does not verify"
signer_count="$(grep -c 'certificate SHA-256 digest' <<<"$signer_info")"
[ "$signer_count" = 1 ] || fail "expected exactly one signer, found $signer_count"
actual_cert="$(grep 'certificate SHA-256 digest' <<<"$signer_info" | awk '{print $NF}')"
[ "$actual_cert" = "$expected_cert" ] || fail "signed with unexpected certificate $actual_cert"
else
actual_cert="(not checked)"
fi

badging="$("$aapt2" dump badging "$apk")"
actual_id="$(sed -n "s/^package: name='\([^']*\)'.*/\1/p" <<<"$badging")"
actual_version="$(sed -n "s/^package: .*versionName='\([^']*\)'.*/\1/p" <<<"$badging")"
actual_code="$(sed -n "s/^package: .*versionCode='\([^']*\)'.*/\1/p" <<<"$badging")"
[ "$actual_id" = "$expected_id" ] || fail "application ID is '$actual_id', expected '$expected_id'"
if [ -n "$expected_version" ]; then
  [ "$actual_version" = "$expected_version" ] || fail "version name is '$actual_version', expected '$expected_version'"
fi

allowed="$(grep -v '^#' "$root/config/allowed-permissions.txt" | sed '/^$/d' | sort -u)"
# The platform adds this app-private permission itself; it grants nothing outside the app.
requested="$(sed -n "s/^uses-permission[^:]*: name='\([^']*\)'.*/\1/p" <<<"$badging" \
  | grep -v "^$actual_id\.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION$" | sort -u || true)"
unexpected="$(comm -23 <(echo "$requested") <(echo "$allowed"))"
[ -z "$unexpected" ] || fail "unexpected permissions: $(tr '\n' ' ' <<<"$unexpected")"

echo "verify-apk: OK  $actual_id  $actual_version ($actual_code)  cert $actual_cert"
echo "verify-apk: permissions: $(tr '\n' ' ' <<<"$requested")"

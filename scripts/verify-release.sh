#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
apk="${1:?Usage: scripts/verify-release.sh path/to/app.apk}"
android_sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
build_tools="${android_sdk:?Set ANDROID_HOME}/build-tools/35.0.0"
verification="$("$build_tools/apksigner" verify --verbose --print-certs "$apk")"
printf '%s\n' "$verification"
expected="$(tr -d '[:space:]' < docs/release-certificate.sha256)"
actual="$(awk -F ': ' '/Signer #1 certificate SHA-256 digest:/{print $2}' <<<"$verification")"
[[ "$actual" == "$expected" ]]
grep -Fq "Verified using v2 scheme (APK Signature Scheme v2): true" <<<"$verification"
"$build_tools/zipalign" -c -P 16 4 "$apk"
permissions="$("$build_tools/aapt" dump permissions "$apk")"
printf '%s\n' "$permissions"
if grep -Eq '(android.permission.INTERNET|android.permission.ACCESS_NETWORK_STATE|android.permission.MANAGE_EXTERNAL_STORAGE|READ_MEDIA_|_EXTERNAL_STORAGE)' <<<"$permissions"; then
  printf '%s\n' "APK requests a network or broad-storage permission" >&2
  exit 1
fi
if unzip -Z1 "$apk" | grep -E '^lib/[^/]+/.+\.so$'; then
  printf '%s\n' "Native libraries require separate ELF alignment and ABI verification" >&2
  exit 1
fi
sha256sum "$apk"

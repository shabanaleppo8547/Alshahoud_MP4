#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
apk="${1:?Usage: scripts/verify-release.sh path/to/app.apk}"
android_sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
build_tools="$(ls -d "${android_sdk:?Set ANDROID_HOME}"/build-tools/* | sort -V | tail -1)"
verification="$("$build_tools/apksigner" verify --verbose --print-certs "$apk")"
printf '%s\n' "$verification"
expected="$(tr -d '[:space:]' < docs/release-certificate.sha256)"
actual="$(awk -F ': ' '/Signer #1 certificate SHA-256 digest:/{print $2}' <<<"$verification")"
[[ "$actual" == "$expected" ]]
grep -Fq "Verified using v2 scheme (APK Signature Scheme v2): true" <<<"$verification"
"$build_tools/zipalign" -c -P 16 4 "$apk"
# Media3 loads these at run time; without them every hardware export fails on the phone.
unzip -Z1 "$apk" | grep -qx 'assets/shaders/vertex_shader_transformation_es2.glsl'
permissions="$("$build_tools/aapt" dump permissions "$apk")"
printf '%s\n' "$permissions"
if grep -Eq '(android.permission.INTERNET|android.permission.ACCESS_NETWORK_STATE|android.permission.MANAGE_EXTERNAL_STORAGE|READ_MEDIA_|_EXTERNAL_STORAGE)' <<<"$permissions"; then
  printf '%s\n' "APK requests a network or broad-storage permission" >&2
  exit 1
fi
# Every processor folder carries the encoder and its launcher, aligned for 16 KB pages.
libs="$(mktemp -d)"
trap 'rm -rf "$libs"' EXIT
unzip -q "$apk" 'lib/*' -d "$libs"
for abi in "$libs"/lib/*/; do
  for name in libffmpeg.so libspawn.so; do
    test -f "$abi$name"
    if readelf -lW "$abi$name" | awk '$1 == "LOAD" { print $NF }' | grep -qv '^0x4000$'; then
      printf '%s\n' "$abi$name is not aligned to 16 KB pages" >&2
      exit 1
    fi
  done
done
sha256sum "$apk"

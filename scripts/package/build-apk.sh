#!/usr/bin/env bash
# Builds unsigned release APKs from Maven artifacts with aapt2 and D8, without the Android Gradle
# plugin. This is how the published APKs are built where Gradle has no network; CI runs the device
# tests against this package too, because it can differ from what Gradle makes.
#
# Needs: ANDROID_JAR, AAPT2, D8 (command), JAVA_HOME, NATIVE (folder of ABI folders). Optional: OUT.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/../.." && pwd); HERE=$ROOT/scripts/package; A=$ROOT/app/src/main
OUT=${OUT:-$ROOT/build/package}
: "${ANDROID_JAR:?}" "${AAPT2:?}" "${D8:?}" "${JAVA_HOME:?}" "${NATIVE:?}"
unset JAVA_TOOL_OPTIONS
rm -rf "$OUT/work" "$OUT/unsigned"; W=$OUT/work
mkdir -p "$W"/{res,gen,classes,dex,libjars,aar} "$OUT/unsigned" "$OUT/deps"
python3 "$HERE/fetch.py" "$OUT/deps" >/dev/null

code=$(sed -n 's/^ *versionCode \([0-9]*\).*/\1/p' "$ROOT/app/build.gradle")
name=$(sed -n "s/^ *versionName '\([^']*\)'.*/\1/p" "$ROOT/app/build.gradle")
[[ -n $code && -n $name ]]

# Libraries: classes, resources and assets out of the AARs. A library's assets (Media3's picture
# shaders) must be in the app, or it fails only once it runs on a phone.
reslibs=(); assets=(-A "$A/assets"); packages=()
for f in "$OUT"/deps/*.aar; do
  n=$(basename "$f" .aar); mkdir -p "$W/aar/$n"; unzip -qo "$f" -d "$W/aar/$n"
  cp "$W/aar/$n/classes.jar" "$W/libjars/$n.jar"
  if [[ -n $(find "$W/aar/$n/res" -type f 2>/dev/null) ]]; then
    "$AAPT2" compile --dir "$W/aar/$n/res" -o "$W/res/$n.zip"; reslibs+=("$W/res/$n.zip")
    packages+=(--extra-packages "$(sed -n 's/.*package="\([^"]*\)".*/\1/p' "$W/aar/$n/AndroidManifest.xml" | head -1)")
  fi
  if [[ -d $W/aar/$n/assets ]]; then assets+=(-A "$W/aar/$n/assets"); fi
  for j in "$W/aar/$n"/libs/*.jar; do [[ -e $j ]] && cp "$j" "$W/libjars/$n-$(basename "$j")"; done
done
cp "$OUT"/deps/*.jar "$W/libjars/"

# The manifest as the Gradle plugin would emit it.
python3 - "$A/AndroidManifest.xml" "$W/AndroidManifest.xml" "$code" "$name" <<'P'
import re, sys
s = open(sys.argv[1], encoding="utf-8").read()
s = re.sub(r'\s*<uses-permission[^>]*tools:node="remove"\s*/>', '', s)
s = s.replace('xmlns:tools="http://schemas.android.com/tools"', '')
s = s.replace('<manifest ', '<manifest package="org.lecturecompressor" android:versionCode="%s" android:versionName="%s" ' % (sys.argv[3], sys.argv[4]), 1)
s = s.replace('<application ', '<application android:extractNativeLibs="true" ', 1)
open(sys.argv[2], "w", encoding="utf-8").write(s)
P
"$AAPT2" compile --dir "$A/res" -o "$W/res/app.zip"
"$AAPT2" link -I "$ANDROID_JAR" --manifest "$W/AndroidManifest.xml" --min-sdk-version 29 \
  --target-sdk-version 36 --compile-sdk-version-code 36 --compile-sdk-version-name 16 \
  --auto-add-overlay "${packages[@]}" "${assets[@]}" --java "$W/gen" -o "$W/base.apk" \
  "${reslibs[@]}" "$W/res/app.zip"

CP=$(ls "$W"/libjars/*.jar | tr '\n' ':')
"$JAVA_HOME/bin/javac" -encoding UTF-8 --release 17 -proc:none -nowarn -cp "$ANDROID_JAR:$CP" -d "$W/classes" \
  $(find "$A/java" "$W/gen" -name '*.java') 2>&1 | { grep -v "class file for\|Cannot find annotation\|unknown enum" || true; }
[[ -f $W/classes/org/lecturecompressor/MainActivity.class ]]
(cd "$W/classes" && "$JAVA_HOME/bin/jar" cf ../app-classes.jar .)
$D8 --release --min-api 29 --lib "$ANDROID_JAR" --lib "$JAVA_HOME" --output "$W/dex" \
  "$W/app-classes.jar" "$W"/libjars/*.jar 2>&1 | { grep -v "^Warning in\|Invalid signature" || true; }

for v in "arm64-v8a:arm64-v8a" "armeabi-v7a:armeabi-v7a" "universal:arm64-v8a,armeabi-v7a,x86_64"; do
  apk=$OUT/unsigned/lecture-compressor-$name-${v%:*}.apk
  python3 "$HERE/package.py" "$W/base.apk" "$apk" "$W/dex" "$NATIVE" "${v#*:}"
  python3 "$HERE/check-apk.py" "$apk" "$OUT/deps" "$A/assets" "${v#*:}"
done
echo "Built version $name ($code) in $OUT/unsigned"

#!/usr/bin/env bash
# Installs the debug app and its tests, runs one test class and pulls what it left in files/results.
set -uo pipefail
class="${1:?Usage: ci/device-tests.sh TEST_CLASS}"
export PATH="${ANDROID_HOME:?}/platform-tools:$PATH"
mkdir -p device-results
apk() { find app/build/outputs/apk -name "$1" | head -1; }
app_apk=${APP_APK:-$(apk 'app-x86_64-debug.apk')}; [[ -n $app_apk ]] || app_apk=$(apk 'app-debug.apk')
test_apk=${TEST_APK:-$(apk '*androidTest.apk')}
adb install -r -g "$app_apk" || exit 1
adb install -r -g -t "$test_apk" || exit 1
adb logcat -c
adb shell am instrument -w -r -e class "$class" \
  org.lecturecompressor.test/androidx.test.runner.AndroidJUnitRunner 2>&1 | tee device-results/instrumentation.txt
adb logcat -d >device-results/logcat.txt
adb shell getprop ro.build.version.sdk >device-results/sdk.txt
adb exec-out run-as org.lecturecompressor tar -C files -c results >device-results/results.tar || true
tar -C device-results -xf device-results/results.tar && rm device-results/results.tar
# The job log is readable without downloading artifacts: show measurements and any failed export.
cat device-results/results/*.jsonl 2>/dev/null
grep -E -A12 ' [WE] (LectureExport|LectureQueue|AndroidRuntime)' device-results/logcat.txt | head -150
grep -E '^OK \(' device-results/instrumentation.txt || { echo "device tests failed"; exit 1; }

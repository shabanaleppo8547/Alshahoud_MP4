#!/usr/bin/env bash
# Boots a headless x86_64 emulator of the given API level on a CI runner with KVM.
set -euo pipefail
api="${1:?Usage: ci/emulator.sh API}"
echo 'KERNEL=="kvm", GROUP="kvm", MODE="0666", OPTIONS+="static_node=kvm"' |
  sudo tee /etc/udev/rules.d/99-lecture-kvm.rules >/dev/null
sudo udevadm control --reload-rules
sudo udevadm trigger --name-match=kvm
sdk="${ANDROID_HOME:?}"
export PATH="$sdk/cmdline-tools/latest/bin:$sdk/emulator:$sdk/platform-tools:$PATH"
image="system-images;android-$api;google_apis;x86_64"
sdkmanager "emulator" "platform-tools" "$image" >/dev/null
# Newer runner images keep virtual devices under XDG_CONFIG_HOME unless told otherwise.
export ANDROID_AVD_HOME="$HOME/.android/avd"
mkdir -p "$ANDROID_AVD_HOME"
echo no | avdmanager create avd --name lecture --package "$image" --device pixel_6 --force
config="$ANDROID_AVD_HOME/lecture.avd/config.ini"
printf 'hw.ramSize=4096\ndisk.dataPartition.size=8G\nhw.cpu.ncore=4\n' >>"$config"
nohup emulator -avd lecture -no-window -no-audio -no-boot-anim -no-snapshot -no-metrics \
  -gpu swiftshader_indirect >"${RUNNER_TEMP:-/tmp}/emulator.log" 2>&1 &
adb wait-for-device
timeout 600 bash -c 'until [[ "$(adb shell getprop sys.boot_completed | tr -d "\r")" == "1" ]]; do sleep 5; done'
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell settings put global animator_duration_scale 0
adb shell svc power stayon true

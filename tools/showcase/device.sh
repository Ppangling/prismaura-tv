#!/usr/bin/env bash
set -euo pipefail
run=$1
port=${PRISM_PORT:-5580}
avd=${PRISM_AVD:-prism_tv_api33}
serial="emulator-$port"
if adb devices | grep -q "^$serial[[:space:]]"; then echo "$serial in use" >&2; exit 1; fi
"$ANDROID_HOME/emulator/emulator" -avd "$avd" -port "$port" -read-only -no-window -no-audio -no-snapshot -no-boot-anim -data "$run/userdata.img" > "$run/emulator.log" 2>&1 &
pid=$!
trap 'kill "$pid" 2>/dev/null || true' EXIT
device() { adb -s "$serial" "$@"; }
for ((i=0; i<120; i++)); do
  kill -0 "$pid" || { tail "$run/emulator.log"; exit 1; }
  if [[ $(device shell getprop sys.boot_completed 2>/dev/null) == 1 ]]; then break; fi
  sleep 1
done
[[ $(device shell getprop sys.boot_completed) == 1 ]]
apk=$run/build/app/build/outputs/apk
device install -r -t "$apk/debug/app-debug.apk"
device install -r -t "$apk/androidTest/debug/app-debug-androidTest.apk"
device shell wm size 1920x1080
device shell wm density 320
device shell am instrument -w -e class tv.prism.ViewportMatrixContractTest#captureShowcase tv.prism.test/androidx.test.runner.AndroidJUnitRunner | tee "$run/capture.log"

grep -q "^OK (1 test)" "$run/capture.log"
for file in $(device shell run-as tv.prism ls cache/showcase); do
  [[ "$file" =~ ^[a-z-]+\.webp$ ]] || exit 1
  device exec-out run-as tv.prism cat "cache/showcase/$file" > "$run/images/$file"
done
for name in quiet vinyl listen verse; do
  device exec-out cat "/data/local/tmp/$name.mp4" > "$run/images/$name.mp4"
  if [[ "$name" == listen || "$name" == verse ]]; then continue; fi
  ffmpeg -nostdin -loglevel error -i "$run/images/$name.mp4" -an -vf fps=24 -c:v libvpx-vp9 -crf 28 -b:v 0 -row-mt 1 -threads 4 -y "$run/images/$name.webm"
done

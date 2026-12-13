#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
export PATH="$ANDROID_HOME/platform-tools:$PATH"
run=$(mktemp -d "${TMPDIR:-/tmp}/prism-capture.XXXXXXXX")
echo "Capture workspace: $run"
build=$run/build
mkdir -p "$build" "$run/images"
git ls-files --cached --others --exclude-standard -z app gradle gradle.properties gradlew build.gradle.kts settings.gradle.kts release-smoke | tar -cf - --null -T - | tar -xf - -C "$build"
node tools/showcase/prepare.mjs "$build"
(cd "$build" && ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest --console=plain)
bash tools/showcase/device.sh "$run"
node tools/showcase/render.mjs "$run/images"

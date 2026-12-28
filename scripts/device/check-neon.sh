#!/usr/bin/env bash
# Run against the exact arm64 library packaged by Gradle.
set -euo pipefail
serial=${1:?Usage: check-neon.sh DEVICE_SERIAL [APK]}
apk=${2:-app/build/outputs/apk/store/debug/app-store-debug.apk}
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}
d8=$(find "$sdk/build-tools" -name d8 -type f | sort -V | tail -1)
tmp=$(mktemp -d)
device=(adb -s "$serial")
remote=$("${device[@]}" shell mktemp -d /data/local/tmp/lens-neon.XXXXXXXX)
trap 'rm -rf "$tmp"; "${device[@]}" shell rm -rf "$remote"' EXIT
unzip -p "$apk" lib/arm64-v8a/liblenscast_rotation.so > "$tmp/rotation.so"
javac --release 8 -d "$tmp" "$(dirname "$0")/NeonRotation.java"
"$d8" --min-api 23 --output "$tmp/probe.jar" "$tmp/com/raulshma/lenscast/core/NeonRotation.class"
"${device[@]}" push "$tmp/probe.jar" "$tmp/rotation.so" "$remote/"
"${device[@]}" shell "CLASSPATH=$remote/probe.jar app_process64 / com.raulshma.lenscast.core.NeonRotation $remote/rotation.so"

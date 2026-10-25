#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
command -v kotlinc >/dev/null || { echo 'SKIP: kotlinc unavailable'; exit 2; }
command -v java >/dev/null || { echo 'SKIP: java unavailable'; exit 2; }
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
kotlinc \
  "$root/app/src/main/java/io/jarvis/mobile/agent/Action.kt" \
  "$root/app/src/main/java/io/jarvis/mobile/agent/ActionSafetyPolicy.kt" \
  "$root/tests/kotlin/CameraObservedTapGateTest.kt" \
  -include-runtime -d "$tmp/camera-observed-tap.jar"
java -jar "$tmp/camera-observed-tap.jar"

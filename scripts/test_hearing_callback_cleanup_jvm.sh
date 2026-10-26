#!/usr/bin/env bash
set -euo pipefail
repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
command -v kotlinc >/dev/null || { echo 'BLOCKED: missing kotlinc' >&2; exit 2; }
command -v kotlin >/dev/null || { echo 'BLOCKED: missing kotlin' >&2; exit 2; }
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
kotlinc \
  "$repo_root/app/src/main/java/io/jarvis/mobile/hearing/PcmRing.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/hearing/EnergySegments.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/hearing/PcmCapture.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/hearing/HearingEngine.kt" \
  "$repo_root/tests/kotlin/HearingCallbackCleanupTest.kt" \
  -d "$tmp/test.jar"
kotlin -classpath "$tmp/test.jar" HearingCallbackCleanupTestKt

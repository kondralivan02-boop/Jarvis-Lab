#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
command -v kotlinc >/dev/null || { echo "BLOCKED: kotlinc unavailable"; exit 2; }
command -v java >/dev/null || { echo "BLOCKED: java unavailable"; exit 2; }
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
kotlinc \
  "$root/app/src/main/java/io/jarvis/mobile/agent/DeviceLockActionPolicy.kt" \
  "$root/tests/kotlin/DeviceLockActionPolicyTest.kt" \
  -include-runtime -d "$tmp/device-lock-test.jar"
java -jar "$tmp/device-lock-test.jar"

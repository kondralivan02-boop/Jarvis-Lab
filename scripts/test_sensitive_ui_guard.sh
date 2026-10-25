#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
command -v kotlinc >/dev/null || { echo "BLOCKED: kotlinc unavailable"; exit 2; }
command -v java >/dev/null || { echo "BLOCKED: java unavailable"; exit 2; }
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
kotlinc \
  "$root/app/src/main/java/io/jarvis/mobile/agent/Action.kt" \
  "$root/app/src/main/java/io/jarvis/mobile/agent/SensitiveUiActionPolicy.kt" \
  "$root/tests/kotlin/SensitiveUiActionPolicyTest.kt" \
  -include-runtime -d "$tmp/sensitive-ui-guard.jar"
java -jar "$tmp/sensitive-ui-guard.jar"

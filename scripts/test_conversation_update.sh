#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
command -v kotlinc >/dev/null
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
kotlinc "$root/app/src/main/java/io/jarvis/mobile/storage/ConversationUpdateGate.kt" \
  "$root/tests/kotlin/ConversationUpdateGateTest.kt" -include-runtime -d "$tmp/test.jar"
java -jar "$tmp/test.jar"

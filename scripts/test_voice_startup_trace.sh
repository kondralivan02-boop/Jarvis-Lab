#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
command -v kotlinc >/dev/null || { echo "kotlinc unavailable" >&2; exit 2; }
command -v java >/dev/null || { echo "java unavailable" >&2; exit 2; }
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
kotlinc "$root/app/src/main/java/io/jarvis/mobile/voice/VoiceStartupTrace.kt" \
  "$root/tests/kotlin/VoiceStartupTraceTest.kt" -include-runtime -d "$tmp/voice-startup.jar"
java -jar "$tmp/voice-startup.jar"

#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
command -v kotlinc >/dev/null || { echo "kotlinc is required" >&2; exit 2; }
command -v java >/dev/null || { echo "java is required" >&2; exit 2; }

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

kotlinc \
  "$repo_root/app/src/main/java/io/jarvis/mobile/voice/VoiceWakePhrase.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/voice/VoiceStopPhrases.kt" \
  "$repo_root/tests/kotlin/VoiceWakePhraseTest.kt" \
  -include-runtime -d "$tmp/voice-wake-tests.jar"
java -jar "$tmp/voice-wake-tests.jar"

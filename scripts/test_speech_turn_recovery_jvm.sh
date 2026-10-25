#!/usr/bin/env bash
set -euo pipefail
repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
command -v kotlinc >/dev/null || { echo 'BLOCKED: missing kotlinc' >&2; exit 2; }
command -v java >/dev/null || { echo 'BLOCKED: missing java' >&2; exit 2; }
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
kotlinc \
  "$repo_root/app/src/main/java/io/jarvis/mobile/voice/SpeechTurnRecoveryGate.kt" \
  "$repo_root/tests/kotlin/SpeechTurnRecoveryGateTest.kt" \
  -include-runtime -d "$tmp/speech-turn-recovery.jar"
java -jar "$tmp/speech-turn-recovery.jar"

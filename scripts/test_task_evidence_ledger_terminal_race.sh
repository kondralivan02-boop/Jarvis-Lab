#!/usr/bin/env bash
set -euo pipefail
repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
command -v kotlinc >/dev/null || { echo 'BLOCKED: missing kotlinc' >&2; exit 2; }
command -v java >/dev/null || { echo 'BLOCKED: missing java' >&2; exit 2; }
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
kotlinc \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/Action.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/diagnostics/VoiceTaskTrace.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/diagnostics/LocalActionEvidence.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/runtime/TaskEvidenceLedger.kt" \
  "$repo_root/tests/kotlin/TaskEvidenceLedgerTerminalRaceTest.kt" \
  -include-runtime -d "$tmp/ledger-terminal-race.jar"
java -jar "$tmp/ledger-terminal-race.jar"

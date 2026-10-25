#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
command -v kotlinc >/dev/null || { echo "kotlinc is required" >&2; exit 2; }
command -v java >/dev/null || { echo "java is required" >&2; exit 2; }

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
kotlinc \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/Action.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/ActionSafetyPolicy.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/AgentCommandCancellation.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/ConfirmationTicketGate.kt" \
  "$repo_root/tests/kotlin/ConfirmationTicketGateTest.kt" \
  -include-runtime -d "$tmp/confirmation-ticket-tests.jar"
java -jar "$tmp/confirmation-ticket-tests.jar"

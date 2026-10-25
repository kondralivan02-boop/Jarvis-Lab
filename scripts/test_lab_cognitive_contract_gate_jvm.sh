#!/usr/bin/env bash
set -euo pipefail
repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
command -v kotlinc >/dev/null || { echo 'BLOCKED: kotlinc unavailable' >&2; exit 2; }
command -v java >/dev/null || { echo 'BLOCKED: java unavailable' >&2; exit 2; }
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
kotlinc \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/Action.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/ConfirmationTicketGate.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/AgentCommandCancellation.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/runtime/TaskContext.kt" \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/GoalReasoningCore.kt" \
  "$repo_root/tests/kotlin/LabCognitiveCycleContractTest.kt" \
  -include-runtime -d "$tmp/lab-cognitive-contract-gate.jar"
java -jar "$tmp/lab-cognitive-contract-gate.jar"

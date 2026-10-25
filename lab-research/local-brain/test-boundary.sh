#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "$0")/../.." && pwd)"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
kotlinc \
 "$root/app/src/lab/java/io/jarvis/mobile/localbrain/LocalBrainContract.kt" \
 "$root/app/src/lab/java/io/jarvis/mobile/localbrain/LocalBrainGoalAdapter.kt" \
 "$root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/GoalReasoningCore.kt" \
 "$root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/CognitiveStepHandoff.kt" \
 "$root/app/src/main/java/io/jarvis/mobile/agent/Action.kt" \
 "$root/app/src/main/java/io/jarvis/mobile/agent/AgentCommandCancellation.kt" \
 "$root/app/src/main/java/io/jarvis/mobile/agent/ConfirmationTicketGate.kt" \
 "$root/app/src/main/java/io/jarvis/mobile/agent/runtime/TaskContext.kt" \
 "$root/app/src/main/java/io/jarvis/mobile/agent/runtime/LocalBrainShadowObserver.kt" \
 "$root/lab-research/local-brain/LocalBrainBoundaryTest.kt" -include-runtime -d "$tmp/boundary.jar"
java -jar "$tmp/boundary.jar"

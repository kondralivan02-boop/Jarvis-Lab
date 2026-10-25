#!/usr/bin/env bash
set -euo pipefail
repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
command -v kotlinc >/dev/null || { echo 'BLOCKED: missing kotlinc' >&2; exit 2; }
command -v java >/dev/null || { echo 'BLOCKED: missing java' >&2; exit 2; }
bridge="$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/TaskContinuityBridge.kt"
if grep -E -n 'ActionEngine|OwnerGate|AgentRuntime|TaskContext|LocalBrain|TaskFlowCoordinator|CellStore|JarvisCell' "$bridge"; then
  echo 'BLOCKED: continuity bridge references a protected owner or executor' >&2
  exit 1
fi
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
kotlinc \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/Action.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/diagnostics/VoiceTaskTrace.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/diagnostics/LocalActionEvidence.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/runtime/CompletionVerifier.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/runtime/TaskEvidenceLedger.kt" \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/GoalReasoningCore.kt" \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/CognitiveAttentionGate.kt" \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/CognitiveStepHandoff.kt" \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/CognitiveEvidenceReview.kt" \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/TaskOwnershipContract.kt" \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/CognitiveVolumeMeaningPort.kt" \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/TaskOwnedReasoningGate.kt" \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/IsolatedCognitiveCycle.kt" \
  "$bridge" \
  "$repo_root/tests/kotlin/TaskContinuityBridgeTest.kt" \
  "$repo_root/tests/kotlin/TaskContinuityReceiptBoundaryTest.kt" \
  "$repo_root/tests/kotlin/TaskContinuityTemporalBoundaryTest.kt" \
  "$repo_root/tests/kotlin/TaskContinuityStatusEvidenceContractTest.kt" \
  "$repo_root/tests/kotlin/TaskContinuityOrphanEvidenceContractTest.kt" \
  "$repo_root/tests/kotlin/TaskContinuityUnknownRouteContractTest.kt" \
  -include-runtime -d "$tmp/cognitive-task-continuity.jar"
java -cp "$tmp/cognitive-task-continuity.jar" io.jarvis.mobile.agent.runtime.cognitive.TaskContinuityBridgeTestKt
java -cp "$tmp/cognitive-task-continuity.jar" io.jarvis.mobile.agent.runtime.cognitive.TaskContinuityReceiptBoundaryTestKt
java -cp "$tmp/cognitive-task-continuity.jar" io.jarvis.mobile.agent.runtime.cognitive.TaskContinuityTemporalBoundaryTestKt
java -cp "$tmp/cognitive-task-continuity.jar" io.jarvis.mobile.agent.runtime.cognitive.TaskContinuityStatusEvidenceContractTestKt
java -cp "$tmp/cognitive-task-continuity.jar" io.jarvis.mobile.agent.runtime.cognitive.TaskContinuityOrphanEvidenceContractTestKt
java -cp "$tmp/cognitive-task-continuity.jar" io.jarvis.mobile.agent.runtime.cognitive.TaskContinuityUnknownRouteContractTestKt

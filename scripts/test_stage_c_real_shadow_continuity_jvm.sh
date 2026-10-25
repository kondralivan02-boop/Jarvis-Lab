#!/usr/bin/env bash
set -euo pipefail
repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
command -v git >/dev/null || { echo "BLOCKED: git is required" >&2; exit 2; }
command -v kotlinc >/dev/null || { echo "BLOCKED: kotlinc is required" >&2; exit 2; }
command -v java >/dev/null || { echo "BLOCKED: java is required" >&2; exit 2; }
shadow_commit=778af13155108e2600795cd54cacfead420d5f61
shadow_path=app/src/main/java/io/jarvis/mobile/agent/runtime/TaskContext.kt
shadow_blob=ee8a6ff8d9034970f7473bba5e86faa5324ab0d3
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
# Original historical blob retained locally; no old repository or Git commit required.
cp "$repo_root/tests/fixtures/stage-c/TaskContext.pinned.kt" "$tmp/TaskContext.kt"
actual_blob="$(git hash-object "$tmp/TaskContext.kt")"
if [[ "$actual_blob" != "$shadow_blob" ]]; then
  echo "BLOCKED: TaskContext source changed: $actual_blob" >&2
  exit 2
fi
bridge="$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/TaskContinuityBridge.kt"
owner="$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/TaskOwnershipContract.kt"
gate="$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/TaskOwnedReasoningGate.kt"
meaning="$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/CognitiveVolumeMeaningPort.kt"
# Validate BOTH the historical pinned fixture and the CURRENT TaskContext.
# A PASS for the historical source alone does not prove compatibility with current code.
for task_context_source in "$tmp/TaskContext.kt" "$repo_root/$shadow_path"; do
  if [[ "$task_context_source" == "$tmp/TaskContext.kt" ]]; then
    source_label="pinned"
  else
    source_label="current"
  fi
  echo "STAGE_C_TASK_CONTEXT_SOURCE=$source_label"
kotlinc \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/Action.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/ConfirmationTicketGate.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/AgentCommandCancellation.kt" \
  "$task_context_source" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/diagnostics/VoiceTaskTrace.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/diagnostics/LocalActionEvidence.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/runtime/CompletionVerifier.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/runtime/TaskEvidenceLedger.kt" \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/GoalReasoningCore.kt" \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/CognitiveAttentionGate.kt" \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/CognitiveStepHandoff.kt" \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/CognitiveEvidenceReview.kt" \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/IsolatedCognitiveCycle.kt" \
  "$bridge" \
  "$owner" \
  "$meaning" \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/CognitiveMeaningSnapshotBridge.kt" \
  "$gate" \
  "$repo_root/tests/kotlin/TaskContinuityRealTaskContextTest.kt" \
  "$repo_root/tests/kotlin/StageCVerticalSignalFlowTest.kt" \
  "$repo_root/tests/kotlin/CognitiveVolumeMeaningPortTest.kt" \
  "$repo_root/tests/kotlin/CognitiveVolumeSnapshotRegressionTest.kt" \
  "$repo_root/tests/kotlin/CognitiveMeaningSnapshotBridgeTest.kt" \
  "$repo_root/tests/kotlin/TaskOwnedReasoningGateTest.kt" \
  "$repo_root/tests/kotlin/StageCHardeningAuditTest.kt" \
  "$repo_root/tests/kotlin/StageCResidualHardeningTest.kt" \
  -include-runtime -d "$tmp/task-continuity-$source_label.jar"
java -cp "$tmp/task-continuity-$source_label.jar" io.jarvis.mobile.agent.runtime.cognitive.TaskContinuityRealTaskContextTestKt
java -cp "$tmp/task-continuity-$source_label.jar" io.jarvis.mobile.agent.runtime.cognitive.StageCVerticalSignalFlowTestKt
java -cp "$tmp/task-continuity-$source_label.jar" io.jarvis.mobile.agent.runtime.cognitive.CognitiveVolumeMeaningPortTestKt
java -cp "$tmp/task-continuity-$source_label.jar" io.jarvis.mobile.agent.runtime.cognitive.CognitiveVolumeSnapshotRegressionTestKt
java -cp "$tmp/task-continuity-$source_label.jar" io.jarvis.mobile.agent.runtime.cognitive.CognitiveMeaningSnapshotBridgeTestKt
java -cp "$tmp/task-continuity-$source_label.jar" io.jarvis.mobile.agent.runtime.cognitive.TaskOwnedReasoningGateTestKt
java -cp "$tmp/task-continuity-$source_label.jar" io.jarvis.mobile.agent.runtime.cognitive.StageCHardeningAuditTestKt
java -cp "$tmp/task-continuity-$source_label.jar" io.jarvis.mobile.agent.runtime.cognitive.StageCResidualHardeningTestKt
done
kotlinc "$owner" \
  "$repo_root/tests/kotlin/TaskOwnershipContractTest.kt" \
  "$repo_root/tests/kotlin/TaskOwnershipContractAuditTest.kt" \
  -include-runtime -d "$tmp/task-ownership-contract.jar"
java -cp "$tmp/task-ownership-contract.jar" io.jarvis.mobile.agent.runtime.cognitive.TaskOwnershipContractTestKt
java -cp "$tmp/task-ownership-contract.jar" io.jarvis.mobile.agent.runtime.cognitive.TaskOwnershipContractAuditTestKt

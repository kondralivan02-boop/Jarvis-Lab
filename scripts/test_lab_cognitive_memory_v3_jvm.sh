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
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/runtime/CompletionVerifier.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/runtime/TaskEvidenceLedger.kt" \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/GoalReasoningCore.kt" \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/CognitiveAttentionGate.kt" \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/CognitiveStepHandoff.kt" \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/CognitiveEvidenceReview.kt" \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/IsolatedCognitiveCycle.kt" \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/TaskOwnershipContract.kt" \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/TaskContinuityBridge.kt" \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/CognitiveVolumeMeaningPort.kt" \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/TaskOwnedReasoningGate.kt" \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/LabCognitiveDiagnostics.kt" \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/LabCognitiveDiagnosticRunLock.kt" \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/LabCognitiveStressRunner.kt" \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/LabCognitiveMemoryV3Runner.kt" \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/LabCognitiveReportBuilder.kt" \
  "$repo_root/tests/kotlin/LabCognitiveMemoryV3RunnerTest.kt" \
  -include-runtime -d "$tmp/lab-cognitive-memory-v3.jar"
java -jar "$tmp/lab-cognitive-memory-v3.jar"

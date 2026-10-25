#!/usr/bin/env bash
set -euo pipefail
repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
command -v kotlinc >/dev/null || { echo 'BLOCKED: missing kotlinc' >&2; exit 2; }
command -v java >/dev/null || { echo 'BLOCKED: missing java' >&2; exit 2; }
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
kotlinc \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/Action.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/AgentCommandCancellation.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/ConfirmationTicketGate.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/runtime/TaskContext.kt" \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/GoalReasoningCore.kt" \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/MeaningGoalConnector.kt" \
  "$repo_root/tests/kotlin/ClarificationMeaningTest.kt" \
  -include-runtime -d "$tmp/clarification.jar"
java -jar "$tmp/clarification.jar"
kotlinc \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/AgentExecutionPolicy.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/CognitivePlanSource.kt" \
  "$repo_root/tests/fixtures/android-volume/Context.kt" \
  "$repo_root/tests/fixtures/android-volume/AudioManager.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/Action.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/runtime/CognitiveShadowPort.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/runtime/AgentRuntime.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/runtime/TaskContext.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/runtime/LocalBrainShadowObserver.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/runtime/TaskFlowCoordinator.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/runtime/CompletionVerifier.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/diagnostics/LocalActionEvidence.kt" \
  "$repo_root"/tests/fixtures/runtime/{agent,build,core,diagnostics,openai,storage,ui}/*.kt \
  "$repo_root/tests/kotlin/AgentRuntimeMeaningHostTest.kt" \
  -include-runtime -d "$tmp/runtime-meaning.jar"
java -jar "$tmp/runtime-meaning.jar"

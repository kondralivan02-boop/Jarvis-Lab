#!/usr/bin/env bash
set -euo pipefail
repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
command -v kotlinc >/dev/null || { echo 'BLOCKED: missing kotlinc' >&2; exit 2; }
command -v java >/dev/null || { echo 'BLOCKED: missing java' >&2; exit 2; }
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
kotlinc \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/AgentExecutionPolicy.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/CognitivePlanSource.kt" \
  "$repo_root/tests/fixtures/runtime/core/CognitiveRuntimeFeature.kt" \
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
  "$repo_root/tests/fixtures/runtime/agent/Stubs.kt" \
  "$repo_root/tests/fixtures/runtime/build/BuildConfig.kt" \
  "$repo_root/tests/fixtures/runtime/core/Stubs.kt" \
  "$repo_root/tests/fixtures/runtime/diagnostics/Stubs.kt" \
  "$repo_root/tests/fixtures/runtime/openai/OpenAiSession.kt" \
  "$repo_root/tests/fixtures/runtime/storage/ConversationStore.kt" \
  "$repo_root/tests/fixtures/runtime/ui/RuntimePresentation.kt" \
  "$repo_root/tests/kotlin/AgentRuntimePipelineHostTest.kt" \
  -include-runtime -d "$tmp/agent-runtime-task-flow.jar"
java -jar "$tmp/agent-runtime-task-flow.jar"

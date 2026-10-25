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
  "$repo_root/app/src/main/java/io/jarvis/mobile/voice/VoiceClarificationShadow.kt" \
  "$repo_root"/tests/fixtures/runtime/{agent,build,core,diagnostics,openai,storage,ui}/*.kt \
  "$repo_root/tests/kotlin/VoiceClarificationShadowTest.kt" \
  -include-runtime -d "$tmp/voice-clarification-shadow.jar"
java -jar "$tmp/voice-clarification-shadow.jar"

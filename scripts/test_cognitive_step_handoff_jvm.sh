#!/usr/bin/env bash
set -euo pipefail
repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
command -v kotlinc >/dev/null || { echo 'BLOCKED: missing kotlinc' >&2; exit 2; }
command -v java >/dev/null || { echo 'BLOCKED: missing java' >&2; exit 2; }
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
kotlinc \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/GoalReasoningCore.kt" \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/CognitiveStepHandoff.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/Action.kt" \
  "$repo_root/tests/kotlin/CognitiveStepHandoffTest.kt" \
  "$repo_root/tests/kotlin/CognitiveProvenanceBoundaryTest.kt" \
  -include-runtime -d "$tmp/cognitive-step-handoff.jar"
java -cp "$tmp/cognitive-step-handoff.jar" io.jarvis.mobile.agent.runtime.cognitive.CognitiveStepHandoffTestKt
java -cp "$tmp/cognitive-step-handoff.jar" io.jarvis.mobile.agent.runtime.cognitive.CognitiveProvenanceBoundaryTestKt

#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
for cmd in kotlinc kotlin; do
  if ! command -v "$cmd" >/dev/null 2>&1; then
    echo "Missing $cmd" >&2
    exit 2
  fi
done
out="$(mktemp -d)"
trap 'rm -rf "$out"' EXIT
kotlinc \
  app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/GoalReasoningCore.kt \
  app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/CognitiveClosedLoop.kt \
  tests/kotlin/CognitiveClosedLoopTest.kt \
  tests/kotlin/CognitiveClosedLoopCoreIntegrationTest.kt \
  -d "$out"
kotlin -classpath "$out" io.jarvis.mobile.agent.runtime.cognitive.CognitiveClosedLoopTestKt
kotlin -classpath "$out" io.jarvis.mobile.agent.runtime.cognitive.CognitiveClosedLoopCoreIntegrationTestKt

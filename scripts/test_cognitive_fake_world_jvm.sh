#!/usr/bin/env bash
set -euo pipefail
repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
command -v kotlinc >/dev/null || { echo 'BLOCKED: missing kotlinc' >&2; exit 2; }
command -v java >/dev/null || { echo 'BLOCKED: missing java' >&2; exit 2; }
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
kotlinc \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/GoalReasoningCore.kt" \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/FakeWorldReasoningCycle.kt" \
  "$repo_root/tests/kotlin/FakeWorldReasoningCycleTest.kt" \
  -include-runtime -d "$tmp/cognitive-fake-world.jar"
java -jar "$tmp/cognitive-fake-world.jar"
# Fixed security regressions: state invalidation, time drift and stale epochs.
kotlinc \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/GoalReasoningCore.kt" \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/FakeWorldReasoningCycle.kt" \
  "$repo_root/tests/kotlin/CognitiveSafetyRegressionsTest.kt" \
  -include-runtime -d "$tmp/cognitive-safety-regressions.jar"
java -jar "$tmp/cognitive-safety-regressions.jar"
# Independent review follow-up: epoch consistency before fake dispatch.
kotlinc \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/GoalReasoningCore.kt" \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/FakeWorldReasoningCycle.kt" \
  "$repo_root/tests/kotlin/CognitiveEpochConsistencyTest.kt" \
  -include-runtime -d "$tmp/cognitive-epoch-consistency.jar"
java -jar "$tmp/cognitive-epoch-consistency.jar"

#!/usr/bin/env bash
set -euo pipefail
repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
command -v kotlinc >/dev/null || { echo 'BLOCKED: missing kotlinc' >&2; exit 2; }
command -v java >/dev/null || { echo 'BLOCKED: missing java' >&2; exit 2; }
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
kotlinc \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/GoalReasoningCore.kt" \
  "$repo_root/tests/kotlin/GoalReasoningCoreTest.kt" \
  "$repo_root/tests/kotlin/GoalReasoningCoreStateTransitionContractTest.kt" \
  "$repo_root/tests/kotlin/GoalReasoningCoreProvenanceTimeContractTest.kt" \
  "$repo_root/tests/kotlin/GoalReasoningCoreMutableCapabilityContractTest.kt" \
  "$repo_root/tests/kotlin/GoalReasoningCoreMutableInputsContractTest.kt" \
  "$repo_root/tests/kotlin/GoalReasoningCorePlanImmutabilityContractTest.kt" \
  "$repo_root/tests/kotlin/GoalReasoningCoreKeySetBoundsContractTest.kt" \
  -include-runtime -d "$tmp/cognitive-goal-core.jar"
java -cp "$tmp/cognitive-goal-core.jar" io.jarvis.mobile.agent.runtime.cognitive.GoalReasoningCoreTestKt
java -cp "$tmp/cognitive-goal-core.jar" io.jarvis.mobile.agent.runtime.cognitive.GoalReasoningCoreStateTransitionContractTestKt
java -cp "$tmp/cognitive-goal-core.jar" io.jarvis.mobile.agent.runtime.cognitive.GoalReasoningCoreProvenanceTimeContractTestKt
java -cp "$tmp/cognitive-goal-core.jar" io.jarvis.mobile.agent.runtime.cognitive.GoalReasoningCoreMutableCapabilityContractTestKt
java -cp "$tmp/cognitive-goal-core.jar" io.jarvis.mobile.agent.runtime.cognitive.GoalReasoningCoreMutableInputsContractTestKt
java -cp "$tmp/cognitive-goal-core.jar" io.jarvis.mobile.agent.runtime.cognitive.GoalReasoningCorePlanImmutabilityContractTestKt
java -cp "$tmp/cognitive-goal-core.jar" io.jarvis.mobile.agent.runtime.cognitive.GoalReasoningCoreKeySetBoundsContractTestKt

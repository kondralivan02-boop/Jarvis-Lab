#!/usr/bin/env bash
set -euo pipefail
repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
command -v kotlinc >/dev/null || { echo 'BLOCKED: kotlinc unavailable' >&2; exit 2; }
command -v java >/dev/null || { echo 'BLOCKED: Java unavailable' >&2; exit 2; }
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
kotlinc \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/intent/CommandIntent.kt" \
  "$repo_root/lab-research/shadow-intent/src/ShadowIntentEvaluator.kt" \
  "$repo_root/lab-research/shadow-intent/tests/ShadowIntentEvaluatorTest.kt" \
  -include-runtime -d "$tmp/shadow-intent.jar"
java -jar "$tmp/shadow-intent.jar"
# Labelled synthetic corpus only; no device transcripts, model predictions or user data.
kotlinc \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/intent/CommandIntent.kt" \
  "$repo_root/lab-research/shadow-intent/src/ShadowIntentEvaluator.kt" \
  "$repo_root/lab-research/shadow-intent/src/LogicalIntentCandidate.kt" \
  "$repo_root/lab-research/shadow-intent/tests/SyntheticIntentCorpusTest.kt" \
  -include-runtime -d "$tmp/shadow-corpus.jar"
java -jar "$tmp/shadow-corpus.jar"
# Speech-act routing and safety-negative controls (not Android authorization).
kotlinc \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/intent/CommandIntent.kt" \
  "$repo_root/lab-research/shadow-intent/src/LogicalIntentCandidate.kt" \
  "$repo_root/lab-research/shadow-intent/tests/LogicalIntentDecisionTest.kt" \
  -include-runtime -d "$tmp/logical-intent.jar"
java -jar "$tmp/logical-intent.jar"
# Typed, immutable task context and evidence-review lifecycle; no Android execution.
kotlinc \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/intent/CommandIntent.kt" \
  "$repo_root/lab-research/shadow-intent/src/LogicalIntentCandidate.kt" \
  "$repo_root/lab-research/shadow-intent/src/ReasonedTaskContext.kt" \
  "$repo_root/lab-research/shadow-intent/tests/ReasonedTaskContextTest.kt" \
  -include-runtime -d "$tmp/task-context.jar"
java -jar "$tmp/task-context.jar"

#!/usr/bin/env bash
set -euo pipefail
repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
command -v kotlinc >/dev/null || { echo 'BLOCKED: missing kotlinc' >&2; exit 2; }
command -v java >/dev/null || { echo 'BLOCKED: missing java' >&2; exit 2; }
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
kotlinc \
  "$repo_root/tests/fixtures/shadow-epoch/AgentCommandCancellation.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/runtime/TaskContext.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/runtime/LocalBrainShadowObserver.kt" \
  "$repo_root/tests/kotlin/LocalBrainShadowPrecheckRaceTest.kt" \
  -include-runtime -d "$tmp/localbrain-shadow-precheck-race.jar"
java -jar "$tmp/localbrain-shadow-precheck-race.jar"

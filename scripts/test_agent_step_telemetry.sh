#!/usr/bin/env bash
set -euo pipefail
repo_root="$(cd "$(dirname "$0")/.." && pwd)"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
kotlinc "$repo_root/app/src/main/java/io/jarvis/mobile/diagnostics/AgentStepTelemetry.kt" \
  "$repo_root/tests/kotlin/AgentStepTelemetryTest.kt" \
  -include-runtime -d "$tmp/agent-step-telemetry.jar"
java -jar "$tmp/agent-step-telemetry.jar"

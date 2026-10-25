#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
kotlinc app/src/main/java/io/jarvis/mobile/agent/Action.kt \
  app/src/main/java/io/jarvis/mobile/agent/AgentExecutionPolicy.kt \
  tests/kotlin/AgentExecutionPolicyTest.kt -include-runtime -d "$work/policy.jar"
java -jar "$work/policy.jar"

#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
test_dir=$(mktemp -d)
trap 'rm -rf "$test_dir"' EXIT
kotlinc app/src/main/java/io/jarvis/mobile/agent/Action.kt \
 app/src/main/java/io/jarvis/mobile/agent/ConfirmationTicketGate.kt \
 app/src/main/java/io/jarvis/mobile/agent/AgentCommandCancellation.kt \
 tests/kotlin/OperationAuthorityTest.kt -include-runtime -d "$test_dir/tests.jar"
java -jar "$test_dir/tests.jar"

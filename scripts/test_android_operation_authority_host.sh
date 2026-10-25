#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
test_dir=$(mktemp -d)
trap 'rm -rf "$test_dir"' EXIT
src=app/src/main/java/io/jarvis/mobile/agent
kotlinc tests/fixtures/operation-authority/*.kt "$src/Action.kt" "$src/ActionSafetyPolicy.kt" \
 "$src/AgentCommandCancellation.kt" "$src/ConfirmationTicketGate.kt" "$src/AndroidOperationAuthority.kt" \
 tests/kotlin/AndroidOperationAuthorityHostTest.kt -nowarn -include-runtime -d "$test_dir/tests.jar"
java -jar "$test_dir/tests.jar"

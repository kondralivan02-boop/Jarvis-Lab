#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
probe_dir=$(mktemp -d)
trap 'rm -rf "$probe_dir"' EXIT
kotlinc app/src/main/java/io/jarvis/mobile/agent/Action.kt \
 app/src/main/java/io/jarvis/mobile/agent/AgentCommandCancellation.kt \
 app/src/main/java/io/jarvis/mobile/agent/ConfirmationTicketGate.kt \
 tests/kotlin/MasterAuthorityGapProbe.kt -include-runtime -d "$probe_dir/probe.jar"
java -jar "$probe_dir/probe.jar"

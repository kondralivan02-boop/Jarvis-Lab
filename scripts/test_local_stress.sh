#!/usr/bin/env bash
set -euo pipefail
root="$(git rev-parse --show-toplevel)"
source_root="${JARVIS_STRESS_SOURCE:-$root}"
tmp="$(mktemp -d)";trap 'rm -rf "$tmp"' EXIT
files=()
for name in Action ActionSafetyPolicy ActionTrustPolicyV2 AgentCommandCancellation ConfirmationTicketGate;do files+=("$source_root/app/src/main/java/io/jarvis/mobile/agent/$name.kt");done
kotlinc "${files[@]}" "$source_root/app/src/main/java/io/jarvis/mobile/voice/VoiceWakePhrase.kt" "$source_root/app/src/main/java/io/jarvis/mobile/voice/VoiceStopPhrases.kt" "$source_root/app/src/main/java/io/jarvis/mobile/security/OwnerGate.kt" "$root"/tests/local-stress/*.kt -include-runtime -d "$tmp/stress.jar"
java -jar "$tmp/stress.jar"

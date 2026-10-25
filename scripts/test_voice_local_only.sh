#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
kotlinc app/src/main/java/io/jarvis/mobile/agent/Action.kt \
    app/src/main/java/io/jarvis/mobile/agent/LocalCommandRouter.kt \
    app/src/main/java/io/jarvis/mobile/voice/VoiceWakePhrase.kt \
    tests/kotlin/LocalOfflineCommandsTest.kt -include-runtime -d "$tmp/local-offline.jar"
java -jar "$tmp/local-offline.jar"
python3 scripts/validate_voice_local_only.py

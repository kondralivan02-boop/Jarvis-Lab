#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
test_dir=$(mktemp -d)
trap 'rm -rf "$test_dir"' EXIT
kotlinc tests/wake-name/android/Context.kt tests/wake-name/BuildConfig.kt \
 app/src/main/java/io/jarvis/mobile/voice/VoiceWakeNameStore.kt \
 app/src/main/java/io/jarvis/mobile/voice/VoiceWakePhrase.kt \
 app/src/main/java/io/jarvis/mobile/voice/VoiceStopPhrases.kt \
 tests/wake-name/WakeNameStoreTest.kt -include-runtime -d "$test_dir/test.jar"
java -jar "$test_dir/test.jar"

#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
kotlinc app/src/main/java/io/jarvis/mobile/openai/OpenAiStreamFailure.kt tests/kotlin/OpenAiStreamFailureJvmTest.kt -include-runtime -d "$tmp/test.jar"
java -jar "$tmp/test.jar"

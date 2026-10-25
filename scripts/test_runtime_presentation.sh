#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
kotlinc app/src/main/java/io/jarvis/mobile/diagnostics/VoiceTaskTrace.kt \
  app/src/main/java/io/jarvis/mobile/ui/RuntimePresentation.kt \
  tests/kotlin/RuntimePresentationTest.kt -include-runtime -d "$tmp/test.jar"
java -jar "$tmp/test.jar"
kotlinc app/src/main/java/io/jarvis/mobile/diagnostics/VoiceTaskTrace.kt \
  app/src/main/java/io/jarvis/mobile/ui/RuntimePresentation.kt \
  tests/kotlin/RuntimePresentationActivityObserverTest.kt -include-runtime -d "$tmp/observer.jar"
java -jar "$tmp/observer.jar"

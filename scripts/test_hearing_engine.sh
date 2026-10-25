#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
kotlinc app/src/main/java/io/jarvis/mobile/hearing/{PcmRing,PcmCapture,EnergySegments,NeuralSpeechSegments,HearingEngine}.kt app/src/lab/java/io/jarvis/mobile/hearing/HearingModelIntegrity.kt tests/kotlin/HearingEngineTest.kt -include-runtime -d "$tmp/test.jar"
java -jar "$tmp/test.jar"

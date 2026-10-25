#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
out="$(mktemp -d)"
trap 'rm -rf "$out"' EXIT
kotlinc tests/fixtures/speech-playback/*.kt \
  lab-research/speech-engine/kotlin/src/*.kt \
  app/src/main/java/io/jarvis/mobile/hearing/{HearingEngine,PcmRing,PcmCapture,EnergySegments,NeuralSpeechSegments}.kt \
  app/src/lab/java/io/jarvis/mobile/lab/speech/*.kt \
  tests/kotlin/{AndroidSpeechPlaybackHostTest,LabSpeechAdapterHostTest}.kt -nowarn -include-runtime -d "$out/playback.jar"
java -cp "$out/playback.jar" io.jarvis.mobile.lab.speech.AndroidSpeechPlaybackHostTestKt
java -cp "$out/playback.jar" io.jarvis.mobile.lab.speech.LabSpeechAdapterHostTestKt

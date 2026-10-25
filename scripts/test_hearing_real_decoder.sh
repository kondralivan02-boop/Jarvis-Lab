#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
root=$PWD
: "${SHERPA_HOST_LIB:?Set official sherpa-onnx 1.12.14 host lib directory}"
(( $# > 0 )) || { echo 'Provide labelled test WAV paths'; exit 2; }
python3 scripts/prepare_hearing_models.py
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
unzip -p .local/hearing/sherpa.aar classes.jar > "$tmp/sherpa.jar"
kotlinc -cp "$tmp/sherpa.jar" tests/hearing-host-stubs/android/content/res/AssetManager.kt tests/hearing-host-stubs/android/content/Context.kt app/src/main/java/io/jarvis/mobile/hearing/{PcmRing,PcmCapture,EnergySegments,NeuralSpeechSegments,HearingEngine}.kt app/src/lab/java/io/jarvis/mobile/hearing/{LabHearingBackend,HearingModelIntegrity}.kt app/src/main/java/io/jarvis/mobile/voice/{VoiceWakePhrase,VoiceStopPhrases}.kt tests/kotlin/HearingRealDecoderTest.kt -include-runtime -d "$tmp/test.jar"
cd "$root/.local/hearing/assets"
LD_LIBRARY_PATH="$SHERPA_HOST_LIB${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}" java -Djava.library.path="$SHERPA_HOST_LIB" -cp "$tmp/test.jar:$tmp/sherpa.jar" HearingRealDecoderTestKt "$@"

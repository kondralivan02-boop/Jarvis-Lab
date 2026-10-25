#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "$0")/../../.." && pwd)"
out="$(mktemp -d)"
trap 'rm -rf "$out"' EXIT
cd "$root"
kotlinc \
  app/src/main/java/io/jarvis/mobile/hearing/{PcmRing,PcmCapture,EnergySegments,NeuralSpeechSegments,HearingEngine}.kt \
  app/src/lab/java/io/jarvis/mobile/lab/speech/HearingSpeechAsr.kt \
  lab-research/speech-engine/kotlin/src/*.kt \
  lab-research/speech-engine/kotlin/tests/HearingReleaseProbe.kt \
  lab-research/speech-engine/kotlin/tests/HearingTurnReleaseFenceTest.kt \
  lab-research/speech-engine/kotlin/tests/HearingSpeechAdapterProbe.kt \
  -jvm-target 1.8 -include-runtime -d "$out/hearing-release-probe.jar"
for scenario in normal close early; do
  java -cp "$out/hearing-release-probe.jar" io.jarvis.mobile.lab.speech.HearingReleaseProbeKt "$scenario"
done
java -cp "$out/hearing-release-probe.jar" io.jarvis.mobile.hearing.HearingTurnReleaseFenceTestKt
java -cp "$out/hearing-release-probe.jar" io.jarvis.mobile.lab.speech.HearingSpeechAdapterProbeKt

#!/usr/bin/env bash
set -euo pipefail
root="$(git rev-parse --show-toplevel)";tmp="$(mktemp -d)";trap 'rm -rf "$tmp"' EXIT
kotlinc "$root/app/src/main/java/io/jarvis/mobile/hearing/PcmRing.kt" "$root/app/src/main/java/io/jarvis/mobile/hearing/PcmCapture.kt" "$root/app/src/main/java/io/jarvis/mobile/hearing/EnergySegments.kt" "$root/tests/kotlin/HearingCaptureTest.kt" -include-runtime -d "$tmp/hearing.jar"
java -jar "$tmp/hearing.jar"

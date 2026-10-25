#!/usr/bin/env bash
set -euo pipefail
repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
command -v kotlinc >/dev/null || { echo 'BLOCKED: missing kotlinc' >&2; exit 2; }
command -v java >/dev/null || { echo 'BLOCKED: missing java' >&2; exit 2; }
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
kotlinc \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/Action.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/AgentCommandCancellation.kt" \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/GoalReasoningCore.kt" \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/CognitiveStepHandoff.kt" \
  "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/CognitiveAndroidVolumeObservation.kt" \
  "$repo_root/tests/fixtures/cognitive-native/android/content/Context.kt" \
  "$repo_root/tests/fixtures/cognitive-native/android/media/AudioManager.kt" \
  "$repo_root/tests/fixtures/cognitive-native/android/app/KeyguardManager.kt" \
  "$repo_root/tests/fixtures/cognitive-native/android/hardware/camera2/CameraManager.kt" \
  "$repo_root/tests/fixtures/cognitive-native/android/os/Handler.kt" \
  "$repo_root/tests/fixtures/cognitive-native/android/os/SystemClock.kt" \
  "$repo_root/tests/fixtures/cognitive-native/io/jarvis/mobile/BuildConfig.kt" \
  "$repo_root/tests/fixtures/cognitive-native/io/jarvis/mobile/agent/AuthorityStub.kt" \
  "$repo_root/tests/kotlin/CognitiveAndroidVolumeObservationTest.kt" \
  -include-runtime -d "$tmp/cognitive-android-volume.jar"
java -jar "$tmp/cognitive-android-volume.jar"

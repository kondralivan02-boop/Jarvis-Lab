#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
json_jar=${JARVIS_TEST_JSON_JAR:-/workspace/.jarvis-tools/downloads/json-20240303.jar}
test -f "$json_jar" || { echo 'BLOCKED: org.json 20240303 host test jar required (JARVIS_TEST_JSON_JAR)' >&2; exit 2; }
echo '3cf6cd6892e32e2b4c1c39e0f52f5248a2f5b37646fdfbb79a66b46b618414ed  '"$json_jar" | sha256sum -c -
src=app/src/main/java/io/jarvis/mobile
lab=app/src/lab/java/io/jarvis/mobile/agent/runtime
kotlinc "$src/agent/Action.kt" "$src/agent/AgentCommandCancellation.kt" \
  "$src/agent/AgentExecutionGate.kt" "$src/agent/ConfirmationTicketGate.kt" \
  "$src/agent/AgentExecutionPolicy.kt" "$src/agent/CognitivePlanSource.kt" \
  "$src/agent/AgentOrchestrator.kt" "$src/agent/OperationPreflight.kt" \
  "$src/agent/CloudNoActionReply.kt" "$src/agent/LocalCommandRouter.kt" \
  "$src/agent/intent/CommandIntent.kt" "$src/agent/intent/IntentActionGuard.kt" \
  "$src/agent/runtime/AgentRuntime.kt" "$src/agent/runtime/AgentEvent.kt" \
  "$src/agent/runtime/AgentState.kt" "$src/agent/runtime/CompletionVerifier.kt" \
  "$src/agent/runtime/TaskEvidenceLedger.kt" "$src/agent/runtime/TaskFlowCoordinator.kt" \
  "$src/agent/runtime/TaskContext.kt" "$src/agent/runtime/LocalBrainShadowObserver.kt" \
  "$src/agent/runtime/CognitiveShadowPort.kt" \
  "$src/diagnostics/LocalActionEvidence.kt" "$src/diagnostics/VoiceTaskTrace.kt" \
  "$src/diagnostics/AgentStepTelemetry.kt" \
  "$lab/CognitiveRuntimeFeature.kt" "$lab/cognitive/GoalReasoningCore.kt" \
  "$lab/cognitive/CognitiveStepHandoff.kt" "$lab/cognitive/CognitiveClosedLoop.kt" \
  "$lab/cognitive/CognitiveAndroidVolumeObservation.kt" \
  tests/fixtures/cognitive-native/android/{content/Context,media/AudioManager,app/KeyguardManager,hardware/camera2/CameraManager,os/Handler,os/SystemClock}.kt \
  tests/fixtures/runtime/{storage/ConversationStore,openai/OpenAiSession,ui/RuntimePresentation}.kt \
  tests/fixtures/cg05/{Engine,Client,Diagnostic}.kt \
  tests/fixtures/runtime/build/BuildConfig.kt \
  tests/kotlin/CognitiveRuntimeIntegrationTest.kt -cp "$json_jar" -include-runtime -d "$work/test.jar"
java -cp "$work/test.jar:$json_jar" io.jarvis.mobile.agent.runtime.CognitiveRuntimeIntegrationTestKt

#!/usr/bin/env bash
set -euo pipefail
repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
command -v kotlinc >/dev/null || { echo 'BLOCKED: missing kotlinc' >&2; exit 2; }
command -v java >/dev/null || { echo 'BLOCKED: missing java' >&2; exit 2; }
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

src="$repo_root/app/src/main/java/io/jarvis/mobile"
lab="$repo_root/app/src/lab/java/io/jarvis/mobile"

cat > "$tmp/BuildConfigStub.kt" <<'KOTLIN'
package io.jarvis.mobile
object BuildConfig {
    const val APPLICATION_ID = "io.jarvis.mobile.lab"
    const val TASK_FLOW_ENABLED = false
}
KOTLIN

cat > "$tmp/OrchestratorStub.kt" <<'KOTLIN'
package io.jarvis.mobile.agent
import io.jarvis.mobile.openai.OpenAiSession
class AgentOrchestrator {
    var calls = 0
    var lastDiagnosticVoiceTaskId: Long? = null
    var lastCameraCaptureConfirmed = false
    data class Outcome(val reply: String = "", val results: List<String> = emptyList(), val openAiRequestCount: Int = 0,
        val pendingConfirmation: Action? = null, val confirmationText: String? = null)
    fun executeConfirmed(action: Action, allowAndroidActions: Boolean, cameraCaptureConfirmed: Boolean = false,
                         confirmationTicket: ConfirmationTicketGate.Ticket? = null,
                         expectedEpoch: Long = AgentCommandCancellation.snapshot()): Result<String> {
        calls++
        lastCameraCaptureConfirmed = cameraCaptureConfirmed
        if (!allowAndroidActions) return Result.failure(SecurityException("blocked"))
        return Result.success("ok")
    }
    @Suppress("UNUSED_PARAMETER")
    fun run(session: OpenAiSession?, model: String, userText: String,
            conversation: List<Pair<String, String>> = emptyList(), allowAndroidActions: Boolean = true,
            attachmentName: String? = null, attachmentText: String? = null, attachmentImageDataUrls: List<String> = emptyList(),
            diagnosticVoiceTaskId: Long? = null, executionPolicy: AgentExecutionPolicy = AgentExecutionPolicy.stable(), stepSource: CognitivePlanSource? = null,
            shouldContinue: () -> Boolean): Outcome {
        lastDiagnosticVoiceTaskId = diagnosticVoiceTaskId
        return Outcome()
    }
}
KOTLIN

cat > "$tmp/MetricsStub.kt" <<'KOTLIN'
package io.jarvis.mobile.diagnostics
object OpenAiCommandMetrics {
    var calls = 0
    @Suppress("UNUSED_PARAMETER")
    fun record(requestCount: Int, rateLimited: Boolean) { calls++ }
}
KOTLIN

cat > "$tmp/OpenAiSessionStub.kt" <<'KOTLIN'
package io.jarvis.mobile.openai
class OpenAiSession
KOTLIN

cat > "$tmp/ConversationStoreStub.kt" <<'KOTLIN'
package io.jarvis.mobile.storage
class ConversationStore {
    val entries = mutableListOf<Pair<String, String>>()
    fun append(role: String, text: String) { entries += role to text }
    fun asPairs(limit: Int): List<Pair<String, String>> = entries.takeLast(limit)
}
KOTLIN

kotlinc \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/AgentExecutionPolicy.kt" \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/CognitivePlanSource.kt" \
  "$repo_root/tests/fixtures/runtime/core/CognitiveRuntimeFeature.kt" \
  "$repo_root/tests/fixtures/android-volume/Context.kt" \
  "$repo_root/tests/fixtures/android-volume/AudioManager.kt" \
  "$src/agent/Action.kt" \
  "$src/agent/AgentCommandCancellation.kt" \
  "$src/agent/ConfirmationTicketGate.kt" \
  "$src/agent/LocalCommandRouter.kt" \
  "$src/agent/runtime/CognitiveShadowPort.kt" \
  "$lab/agent/runtime/AndroidVolumeSampler.kt" \
  "$src/agent/runtime/AgentRuntime.kt" \
  "$src/agent/runtime/TaskContext.kt" \
  "$src/agent/runtime/LocalBrainShadowObserver.kt" \
  "$src/agent/runtime/TaskFlowCoordinator.kt" \
  "$src/agent/runtime/AgentEvent.kt" \
  "$src/agent/runtime/AgentState.kt" \
  "$src/agent/runtime/CompletionVerifier.kt" \
  "$src/agent/runtime/TaskEvidenceLedger.kt" \
  "$src/diagnostics/VoiceTaskTrace.kt" \
  "$src/diagnostics/LocalActionEvidence.kt" \
  "$src/ui/RuntimePresentation.kt" \
  "$tmp/BuildConfigStub.kt" \
  "$tmp/OrchestratorStub.kt" \
  "$tmp/MetricsStub.kt" \
  "$tmp/OpenAiSessionStub.kt" \
  "$tmp/ConversationStoreStub.kt" \
  "$lab/agent/runtime/cognitive/GoalReasoningCore.kt" \
  "$lab/agent/runtime/cognitive/CognitiveAttentionGate.kt" \
  "$lab/agent/runtime/cognitive/CognitiveStepHandoff.kt" \
  "$lab/agent/runtime/cognitive/CognitiveEvidenceReview.kt" \
  "$lab/agent/runtime/cognitive/IsolatedCognitiveCycle.kt" \
  "$lab/agent/runtime/cognitive/TaskOwnershipContract.kt" \
  "$lab/agent/runtime/cognitive/TaskContinuityBridge.kt" \
  "$lab/agent/runtime/cognitive/CognitiveVolumeMeaningPort.kt" \
  "$lab/agent/runtime/cognitive/TaskOwnedReasoningGate.kt" \
  "$lab/agent/runtime/cognitive/CognitiveCoreRuntimeContract.kt" \
  "$lab/agent/runtime/cognitive/CognitiveShadowLabAdapter.kt" \
  "$lab/agent/runtime/cognitive/LabCognitiveDiagnostics.kt" \
  "$lab/agent/runtime/cognitive/LabCognitiveDiagnosticRunLock.kt" \
  "$lab/agent/runtime/cognitive/LabCognitiveStressRunner.kt" \
  "$lab/agent/runtime/cognitive/LabCognitiveMemoryV3Runner.kt" \
  "$lab/agent/runtime/cognitive/LabCognitiveReportBuilder.kt" \
  "$lab/agent/runtime/cognitive/LabCognitiveShadowRunner.kt" \
  "$repo_root/tests/fixtures/cognitive-shadow/io/jarvis/mobile/agent/runtime/cognitive/CognitiveShadowJvmFixtures.kt" \
  "$repo_root/tests/fixtures/cognitive-shadow/io/jarvis/mobile/agent/runtime/cognitive/InstrumentedOwnershipStore.kt" \
  "$repo_root/tests/kotlin/CognitiveShadowRuntimeTest.kt" \
  -include-runtime -d "$tmp/cognitive-shadow.jar"
java -jar "$tmp/cognitive-shadow.jar"

# Friend access also exposes Kotlin internal declarations. These attacks must
# fail at compilation, not merely be hidden from an external Kotlin module.
for attack in RegisterLambda BindLambda ConstructReader; do
  case "$attack" in
    RegisterLambda) body='CognitiveShadowPort.registerRuntimeOwnedAndroidVolumeRead { 9 to 15 }'; expected='unresolved reference.*registerRuntimeOwnedAndroidVolumeRead' ;;
    BindLambda) body='CognitiveShadowPort.bindAndroidVolume { 9 to 15 }'; expected='type mismatch|argument type mismatch' ;;
    ConstructReader) body='CognitiveShadowPort.AndroidVolumeRead(android.content.Context())'; expected="cannot access.*AndroidVolumeRead" ;;
  esac
  printf 'import io.jarvis.mobile.agent.runtime.CognitiveShadowPort\nfun attack() { %s }\n' "$body" > "$tmp/$attack.kt"
  if kotlinc -classpath "$tmp/cognitive-shadow.jar" -Xfriend-paths="$tmp/cognitive-shadow.jar" \
      "$tmp/$attack.kt" -d "$tmp/attack.jar" > "$tmp/attack.log" 2>&1; then
    echo "G2_NEGATIVE_FAIL $attack compiled" >&2
    exit 1
  fi
  if ! grep -Ei "$expected" "$tmp/attack.log" >/dev/null; then
    cat "$tmp/attack.log" >&2
    echo "G2_NEGATIVE_FAIL $attack failed for an unexpected reason" >&2
    exit 1
  fi
  echo "G2_NEGATIVE_PASS $attack rejected by compiler"
done

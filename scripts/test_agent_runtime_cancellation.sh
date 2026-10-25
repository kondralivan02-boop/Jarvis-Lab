#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "$0")/.." && pwd)"
command -v kotlinc >/dev/null || { echo "kotlinc required" >&2; exit 2; }
command -v java >/dev/null || { echo "java required" >&2; exit 2; }
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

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
        return when (action) {
            is Action.SetFlashlight -> Result.success(if (action.enabled) "Flashlight on confirmed" else "Flashlight off confirmed")
            else -> Result.success("Home OK")
        }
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
src="$repo_root/app/src/main/java/io/jarvis/mobile"
cat > "$tmp/BuildConfigStub.kt" <<'KOTLIN'
package io.jarvis.mobile
object BuildConfig {
    const val APPLICATION_ID = "io.jarvis.mobile.lab"
    // Original cancellation contract checks the default legacy path.
    // The coordinator-ON path is covered by test_agent_runtime_task_flow_host.sh.
    const val TASK_FLOW_ENABLED = false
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
  "$src/agent/runtime/AgentRuntime.kt" \
  "$src/agent/runtime/TaskContext.kt" \
  "$src/agent/runtime/LocalBrainShadowObserver.kt" \
  "$src/agent/runtime/TaskFlowCoordinator.kt" \
  "$tmp/BuildConfigStub.kt" \
  "$src/agent/runtime/AgentEvent.kt" \
  "$src/agent/runtime/AgentState.kt" \
  "$src/agent/runtime/CompletionVerifier.kt" \
  "$src/diagnostics/VoiceTaskTrace.kt" \
  "$src/diagnostics/LocalActionEvidence.kt" \
  "$src/ui/RuntimePresentation.kt" \
  "$tmp/OrchestratorStub.kt" \
  "$tmp/MetricsStub.kt" \
  "$tmp/OpenAiSessionStub.kt" \
  "$tmp/ConversationStoreStub.kt" \
  "$repo_root/tests/kotlin/AgentRuntimeCancellationTest.kt" \
  -include-runtime -d "$tmp/agent-runtime-cancellation.jar"
java -jar "$tmp/agent-runtime-cancellation.jar"

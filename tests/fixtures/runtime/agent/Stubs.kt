package io.jarvis.mobile.agent

import io.jarvis.mobile.openai.OpenAiSession

object AgentCommandCancellation {
    var epoch: Long = 7
    fun snapshot() = epoch
    fun isActive(value: Long) = epoch == value
}
object ConfirmationTicketGate {
    data class Ticket(val cancellationEpoch: Long, val cameraCaptureAuthorized: Boolean)
}
object LocalCommandRouter {
    data class Match(val action: Action, val successReply: String, val cognitiveGeneration: Long? = null)
    fun match(command: String): Match? = if (command == "фонарик") Match(Action.SetFlashlight(true), "Включено") else null
}
class AgentOrchestrator {
    data class Outcome(
        val reply: String,
        val results: List<String>,
        val pendingConfirmation: Action? = null,
        val confirmationText: String? = null,
        val openAiRequestCount: Int = 0
    )
    var localCalls = 0
    var planCalls = 0
    var onLocal: (() -> Unit)? = null
    var onPlan: (() -> Unit)? = null
    var localReturn: Result<String> = Result.success("Flashlight on confirmed")
    var cloudReturn = Outcome("Ответ", emptyList())
    fun executeConfirmed(action: Action, allowAndroidActions: Boolean,
        cameraCaptureConfirmed: Boolean = false,
        confirmationTicket: ConfirmationTicketGate.Ticket? = null,
        expectedEpoch: Long = AgentCommandCancellation.snapshot()
    ): Result<String> {
        localCalls++
        onLocal?.invoke()
        return if (!allowAndroidActions) Result.failure(SecurityException("OwnerGate denied")) else localReturn
    }
    fun run(session: OpenAiSession?, model: String, userText: String,
        conversation: List<Pair<String, String>> = emptyList(),
        allowAndroidActions: Boolean = true, attachmentName: String? = null,
        attachmentText: String? = null, attachmentImageDataUrls: List<String> = emptyList(),
        executionPolicy: AgentExecutionPolicy = AgentExecutionPolicy.stable(), stepSource: CognitivePlanSource? = null, shouldContinue: () -> Boolean = {true}, diagnosticVoiceTaskId: Long? = null
    ): Outcome { planCalls++; onPlan?.invoke(); return cloudReturn }
}

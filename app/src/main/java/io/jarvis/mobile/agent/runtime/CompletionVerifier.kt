package io.jarvis.mobile.agent.runtime

import io.jarvis.mobile.agent.Action
import io.jarvis.mobile.diagnostics.LocalActionEvidence
import io.jarvis.mobile.diagnostics.VoiceTaskTrace

/**
 * First completion gate for local commands. A successful Android dispatch is not
 * evidence that the requested screen or device state actually changed.
 *
 * Uses the SAME evidence classifier as TaskEvidenceLedger, so text and voice
 * return an honest, identical user-facing verdict.
 * No model reply or raw user text is accepted as proof.
 */
object CompletionVerifier {
    data class Verdict(
        val evidence: VoiceTaskTrace.Evidence,
        val reply: String
    )

    fun local(action: Action, execution: Result<String>, confirmedReply: String): Verdict {
        val evidence = LocalActionEvidence.classify(action, execution)
        val reply = when (evidence) {
            VoiceTaskTrace.Evidence.STATE_CONFIRMED -> confirmedReply
            VoiceTaskTrace.Evidence.RETURNED_UNVERIFIED ->
                "Команда отправлена, но результат не подтверждён."
            VoiceTaskTrace.Evidence.BLOCKED -> "Действие заблокировано."
            VoiceTaskTrace.Evidence.FAILED -> "Не удалось выполнить действие."
            VoiceTaskTrace.Evidence.CANCELLED -> "Команда отменена."
            VoiceTaskTrace.Evidence.NONE -> "Результат действия не подтверждён."
        }
        return Verdict(evidence, reply)
    }
}

package io.jarvis.mobile.diagnostics

import io.jarvis.mobile.agent.Action

/** Whitelist verified readbacks. Never infer state success from Result.isSuccess alone. */
object LocalActionEvidence {
    fun classify(action: Action, result: Result<String>): VoiceTaskTrace.Evidence {
        if (result.isFailure) return when (result.exceptionOrNull()) {
            is java.util.concurrent.CancellationException -> VoiceTaskTrace.Evidence.CANCELLED
            is SecurityException -> VoiceTaskTrace.Evidence.BLOCKED
            else -> VoiceTaskTrace.Evidence.FAILED
        }
        val value = result.getOrNull().orEmpty()
        val confirmed = when (action) {
            is Action.SetFlashlight ->
                value == if (action.enabled) "Flashlight on confirmed" else "Flashlight off confirmed"
            is Action.SetVolume ->
                Regex("Media volume (?:100|[1-9]?[0-9])% confirmed").matches(value)
            else -> false
        }
        return if (confirmed) VoiceTaskTrace.Evidence.STATE_CONFIRMED
        else VoiceTaskTrace.Evidence.RETURNED_UNVERIFIED
    }
}

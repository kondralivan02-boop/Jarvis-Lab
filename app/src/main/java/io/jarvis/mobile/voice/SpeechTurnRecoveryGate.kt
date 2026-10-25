package io.jarvis.mobile.voice

/**
 * Stateless decisions for resuming an already-running microphone foreground service
 * after TTS terminates or its expected terminal callback is lost.
 * Never creates a service, grants permissions, retries commands or restores STOP.
 */
internal object SpeechTurnRecoveryGate {
    private const val MAX_IDLE_CHECKS = 2

    fun matchesActiveReply(
        running: Boolean,
        shuttingDown: Boolean,
        activeUtteranceId: String?,
        callbackUtteranceId: String?
    ): Boolean = running && !shuttingDown &&
        activeUtteranceId != null && activeUtteranceId == callbackUtteranceId

    fun nextIdleChecks(previousChecks: Int, ttsSpeaking: Boolean): Int =
        if (ttsSpeaking) 0 else (previousChecks.coerceAtLeast(0) + 1).coerceAtMost(MAX_IDLE_CHECKS)

    fun idleTerminalDetected(idleChecks: Int): Boolean = idleChecks >= MAX_IDLE_CHECKS
}

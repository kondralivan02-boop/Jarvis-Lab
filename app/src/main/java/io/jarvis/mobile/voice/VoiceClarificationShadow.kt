package io.jarvis.mobile.voice

import io.jarvis.mobile.BuildConfig
import io.jarvis.mobile.agent.AgentCommandCancellation
import io.jarvis.mobile.agent.runtime.AgentRuntime
import io.jarvis.mobile.agent.runtime.LocalBrainShadowObserver
import io.jarvis.mobile.agent.runtime.TaskContext
import java.util.Locale

/** Read-only Lab shadow. Called only for commands accepted by the existing wake gate. */
object VoiceClarificationShadow {
    private const val WINDOW_MS = 10_000L
    private val firstTurns = setOf("убавь громкость", "уменьши громкость", "сделай громкость тише")
    private val quantity = Regex(
        """^на (одно|два|две|три|четыре|пять|шесть|семь|восемь|девять|десять|10|[1-9]) делени(?:е|я|й)$"""
    )
    private val words = mapOf(
        "одно" to 1, "два" to 2, "две" to 2, "три" to 3, "четыре" to 4,
        "пять" to 5, "шесть" to 6, "семь" to 7, "восемь" to 8,
        "девять" to 9, "десять" to 10
    )
    private data class Pending(val token: TaskContext.MeaningToken, val startedMs: Long, val untilMs: Long,
        val firstText: String)
    private var pending: Pending? = null
    private var ownedToken: TaskContext.MeaningToken? = null

    private fun forget() {
        pending = null
        val token = ownedToken
        ownedToken = null
        val task = TaskContext.current()
        if (token != null && task?.taskId == token.taskId &&
            task.requestGeneration == token.generation) TaskContext.cancel(task)
    }

    /** STOP and service destruction clear only the owned shadow context. */
    @Synchronized fun reset() = forget()

    /**
     * Non-null means only that a strict two-turn shadow meaning was observed.
     * Never returns routing decisions, Android authority or device evidence.
     */
    @Synchronized
    fun observeAccepted(command: String, turnId: String, nowMs: Long): TaskContext.MeaningSnapshot? {
        if (!BuildConfig.APPLICATION_ID.endsWith(".lab") || !BuildConfig.LOCAL_BRAIN_SHADOW_ENABLED ||
            !LocalBrainShadowObserver.enabled() || command.length !in 1..128 ||
            turnId.length !in 1..128 || turnId.isBlank() ||
            nowMs < 0L || nowMs > Long.MAX_VALUE - WINDOW_MS) {
            forget()
            return null
        }
        val normalized = command.trim().lowercase(Locale.ROOT).replace('ё', 'е')
        val epoch = AgentCommandCancellation.snapshot()
        val current = pending
        if (current != null && nowMs in current.startedMs..current.untilMs &&
            AgentCommandCancellation.isActive(current.token.epoch) && epoch == current.token.epoch) {
            val match = quantity.matchEntire(normalized)
            if (match != null) {
                val word = match.groupValues[1]
                val steps = word.toIntOrNull() ?: words[word]
                pending = null
                val filled = steps?.let {
                    AgentRuntime.clarifyShadowMeaning(
                        current.token, it, TaskContext.Turn(turnId, TaskContext.Origin.USER_TURN)
                    )
                }
                if (filled == null) {
                    forget()
                } else {
                    ownedToken = filled.token
                    // The model observes the already-accepted task; it MUST NOT
                    // reopen/close TaskContext or influence the Android route.
                    LocalBrainShadowObserver.observeAcceptedMeaning(current.firstText, filled)
                }
                return filled
            }
        }
        // No inheritance after unrelated, stale, reversed-time or expired turns.
        forget()
        if (normalized !in firstTurns || !AgentCommandCancellation.isActive(epoch)) return null
        val task = TaskContext.begin(epoch)
        val first = AgentRuntime.beginShadowMeaning(
            task, TaskContext.Meaning(), TaskContext.Turn(turnId, TaskContext.Origin.USER_TURN)
        )
        if (first == null) {
            TaskContext.cancel(task)
            return null
        }
        ownedToken = first.token
        pending = Pending(first.token, nowMs, nowMs + WINDOW_MS, normalized)
        return first
    }
}

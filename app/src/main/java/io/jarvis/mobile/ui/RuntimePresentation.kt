package io.jarvis.mobile.ui

import io.jarvis.mobile.diagnostics.VoiceTaskTrace.Evidence

/** Ephemeral, bounded display projection. It neither authorizes nor executes actions. */
object RuntimePresentation {
    enum class Phase { IDLE, LISTENING, RECOGNIZING, THINKING, EXECUTING, COMPLETED, ERROR }
    data class State(
        val phase: Phase = Phase.IDLE,
        val userSpeaking: Boolean = false,
        val ttsSpeaking: Boolean = false,
        val command: String = "",
        val action: String = "",
        val result: String = "",
        val confirmed: Boolean = false
    )
    private var state = State()
    private var taskOpen = false
    private var taskEpoch: Long? = null
    private var actionFailed = false
    private var actionBlocked = false
    // Only the connected AccessibilityService observes phase changes.
    // Callback must post to UI; it must not operate on windows under this lock.
    @Volatile private var activityObserver: (() -> Unit)? = null
    @Synchronized fun observeActivity(callback: () -> Unit) {
        activityObserver = callback
        callback()
    }
    @Synchronized fun stopObservingActivity(callback: () -> Unit) {
        if (activityObserver === callback) activityObserver = null
    }
    private fun activityChanged() { activityObserver?.invoke() }
    @Synchronized fun snapshot(): State = state
    @Synchronized fun reset() { state = State(); taskOpen = false; taskEpoch = null; actionFailed = false; actionBlocked = false; activityChanged() }
    @Synchronized fun listening() {
        if (state.phase !in listOf(Phase.THINKING, Phase.EXECUTING)) {
            state = state.copy(phase = Phase.LISTENING, userSpeaking = false)
            activityChanged()
        }
    }
    @Synchronized fun userSpeech(active: Boolean) {
        state = state.copy(userSpeaking = active && !state.ttsSpeaking)
    }
    @Synchronized fun recognizing() {
        state = state.copy(userSpeaking = false,
            phase = if (state.phase in listOf(Phase.THINKING, Phase.EXECUTING)) state.phase else Phase.RECOGNIZING)
        activityChanged()
    }
    @Synchronized fun command(text: String, epoch: Long = 0L, isActive: () -> Boolean = { true }) {
        // Validate inside the same lock as STOP, not in a separate caller check.
        if (!isActive()) return
        taskOpen = true
        taskEpoch = epoch
        actionFailed = false
        actionBlocked = false
        state = state.copy(phase = Phase.THINKING, command = text.take(240), action = "",
            result = "", confirmed = false, userSpeaking = false)
        activityChanged()
    }
    @Synchronized fun recognized(text: String) {
        state = state.copy(userSpeaking = false,
            command = if (state.phase in listOf(Phase.THINKING, Phase.EXECUTING)) state.command else text.take(240))
    }
    @Synchronized fun executing(action: String, epoch: Long? = taskEpoch) {
        if (!taskOpen || epoch != taskEpoch) return
        state = state.copy(phase = Phase.EXECUTING, action = action.take(160), confirmed = false)
        activityChanged()
    }
    @Synchronized fun thinking(epoch: Long? = taskEpoch) {
        if (taskOpen && epoch == taskEpoch) {
            state = state.copy(phase = Phase.THINKING)
            activityChanged()
        }
    }
    @Synchronized fun actionReturned(evidence: Evidence, epoch: Long? = taskEpoch) {
        if (!taskOpen || epoch != taskEpoch) return
        actionFailed = actionFailed || evidence == Evidence.FAILED
        actionBlocked = actionBlocked || evidence == Evidence.BLOCKED
    }
    @Synchronized fun cloudResult(reply: String, results: List<String> = emptyList(), epoch: Long? = taskEpoch) {
        if (!taskOpen || epoch != taskEpoch) return
        // These are canonical runtime result codes, never keywords in model/user prose.
        val failed = results.any { it.startsWith("ERROR:") || it.startsWith("PREFLIGHT_ERROR:") }
        val blocked = results.any { line -> listOf("ACTIONS_DISABLED:", "SEMANTIC_MISMATCH:",
            "OPENAI_RATE_LIMIT:", "STOPPED:", "INTENT_AMBIGUOUS:").any { line.startsWith(it) } }
        when {
            results.any { it.startsWith("CANCELLED:") } -> result(Evidence.CANCELLED, "Команда отменена.", epoch)
            actionFailed || failed -> result(Evidence.FAILED, "Не удалось выполнить одно из действий.", epoch)
            actionBlocked || blocked -> result(Evidence.BLOCKED, reply, epoch)
            else -> result(Evidence.RETURNED_UNVERIFIED, reply, epoch)
        }
    }
    @Synchronized fun error(message: String) {
        state = state.copy(phase = Phase.ERROR, result = message.take(320), userSpeaking = false, confirmed = false)
        activityChanged()
    }
    @Synchronized fun result(evidence: Evidence, text: String, epoch: Long? = taskEpoch) {
        if (!taskOpen || epoch != taskEpoch) return
        state = state.copy(
            phase = when (evidence) {
                Evidence.FAILED, Evidence.BLOCKED -> Phase.ERROR
                Evidence.CANCELLED -> Phase.IDLE
                else -> Phase.COMPLETED
            },
            result = when (evidence) {
                Evidence.RETURNED_UNVERIFIED, Evidence.NONE -> "Результат действия не подтверждён. " + text.take(240)
                else -> text.take(320)
            }, confirmed = evidence == Evidence.STATE_CONFIRMED, userSpeaking = false
        )
        activityChanged()
    }
    @Synchronized fun response(text: String, epoch: Long? = taskEpoch) {
        if (!taskOpen || epoch != taskEpoch) return
        state = state.copy(phase = Phase.COMPLETED, result = text.take(320), userSpeaking = false, confirmed = false)
        activityChanged()
    }
    @Synchronized fun tts(active: Boolean) {
        state = state.copy(ttsSpeaking = active, userSpeaking = if (active) false else state.userSpeaking)
    }
    @Synchronized fun stop() {
        taskOpen = false
        taskEpoch = null
        state = state.copy(phase = Phase.IDLE, userSpeaking = false, ttsSpeaking = false,
            result = "Остановлено. Уже отправленное действие нельзя отозвать.", confirmed = false)
        activityChanged()
    }
}

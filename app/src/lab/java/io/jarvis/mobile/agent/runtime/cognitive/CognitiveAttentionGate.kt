package io.jarvis.mobile.agent.runtime.cognitive

/**
 * Stage C: stateless, read-only attention decision boundary for Lab experiments.
 * It consumes bounded caller-declared metadata, NEVER raw speech or screen data.
 * Source labels and confidence are NOT proof of origin, identity or authority.
 * Nothing here starts a microphone, calls a model, cancels a real task, or dispatches Android actions.
 * No production caller is attached: the experiment remains OFF by default.
 */
object CognitiveAttentionGate {
    private const val MAX_EVENT_AGE_MS = 2_000L
    private const val DECISION_TTL_MS = 1_000L
    private const val MAX_PAYLOAD_BYTES = 1_024
    private const val MIN_SPEECH_CONFIDENCE = 80

    enum class Source { USER_CONTROL, LOCAL_ASR, ANDROID_SENSOR, MODEL, MEMORY, TTS_OUTPUT }
    enum class Kind { STOP, WAKE, UTTERANCE, AMBIENT_SPEECH, DEVICE_OBSERVATION, TTS_ECHO }
    enum class MeaningHint { UNKNOWN, INCOMPLETE, QUESTION, COMMAND }
    enum class Microphone { OFF, LISTENING, SPEAKING }
    enum class Attention { IGNORE, OBSERVE, DELIBERATE }
    enum class Behavior { WAIT, LISTEN, RESPOND, ASK_CLARIFICATION, CANCEL }
    enum class Reason {
        STALE_GENERATION, STALE_EVENT, AGENT_DISABLED, INVALID_SOURCE,
        MICROPHONE_DISABLED, SPEECH_OUTPUT_ACTIVE, AMBIENT_OR_ECHO,
        LOW_CONFIDENCE, RESOURCE_BUDGET, STOP_SIGNAL, WAKE_SIGNAL,
        OBSERVATION_ONLY, INCOMPLETE_MEANING, ADDRESSED_QUESTION, NEEDS_REASONING
    }

    data class Event(
        val eventId: Long,
        val generation: Long,
        val observedAtMs: Long,
        val source: Source,
        val kind: Kind,
        val confidencePercent: Int = 100,
        val addressed: Boolean = false,
        val payloadBytes: Int = 0,
        val meaningHint: MeaningHint = MeaningHint.UNKNOWN
    ) {
        init {
            require(eventId > 0L && generation >= 0 && observedAtMs >= 0) { "INVALID_EVENT_IDENTITY" }
            require(confidencePercent in 0..100) { "INVALID_CONFIDENCE" }
            require(payloadBytes >= 0) { "INVALID_PAYLOAD_LENGTH" }
        }
    }

    data class State(
        val generation: Long,
        val nowMs: Long,
        val agentEnabled: Boolean,
        val microphone: Microphone,
        val hasActiveTurn: Boolean,
        val awaitingClarification: Boolean,
        val deliberationBudgetAvailable: Boolean
    ) {
        init { require(generation >= 0 && nowMs >= 0) { "INVALID_ATTENTION_STATE" } }
    }

    /** Only a proposal; independent runtime gates own every state transition. */
    data class Decision(
        val sourceEventId: Long,
        val generation: Long,
        val attention: Attention,
        val proposedBehavior: Behavior,
        val reason: Reason,
        val expiresAtMs: Long
    ) {
        val authorityGranted: Boolean = false
        val deviceEffectVerified: Boolean = false
    }

    fun inspect(event: Event, state: State): Decision {
        fun answer(attention: Attention, behavior: Behavior, reason: Reason) = Decision(
            event.eventId, state.generation, attention, behavior, reason,
            if (state.nowMs > Long.MAX_VALUE - DECISION_TTL_MS) Long.MAX_VALUE
            else state.nowMs + DECISION_TTL_MS
        )
        fun ignore(reason: Reason) = answer(Attention.IGNORE, Behavior.WAIT, reason)
        fun observe(reason: Reason, behavior: Behavior = Behavior.WAIT) =
            answer(Attention.OBSERVE, behavior, reason)

        if (event.generation != state.generation) return ignore(Reason.STALE_GENERATION)
        if (event.observedAtMs > state.nowMs ||
            state.nowMs - event.observedAtMs > MAX_EVENT_AGE_MS) return ignore(Reason.STALE_EVENT)
        if (event.payloadBytes > MAX_PAYLOAD_BYTES) return ignore(Reason.INVALID_SOURCE)

        // Real STOP is owned by the existing UI/voice cancellation path. This
        // proposal does not cancel anything. Model/memory/TTS STOP is ignored.
        if (event.kind == Kind.STOP) {
            if (event.source == Source.USER_CONTROL ||
                (event.source == Source.LOCAL_ASR && state.microphone == Microphone.LISTENING)) {
                return answer(Attention.DELIBERATE, Behavior.CANCEL, Reason.STOP_SIGNAL)
            }
            return ignore(Reason.INVALID_SOURCE)
        }
        if (!state.agentEnabled) return ignore(Reason.AGENT_DISABLED)
        if (event.kind == Kind.TTS_ECHO || event.source == Source.TTS_OUTPUT ||
            event.kind == Kind.AMBIENT_SPEECH) return ignore(Reason.AMBIENT_OR_ECHO)
        if (event.kind == Kind.DEVICE_OBSERVATION) {
            return if (event.source == Source.ANDROID_SENSOR) observe(Reason.OBSERVATION_ONLY)
            else ignore(Reason.INVALID_SOURCE)
        }
        if (event.source != Source.LOCAL_ASR) return ignore(Reason.INVALID_SOURCE)
        if (state.microphone == Microphone.OFF) return ignore(Reason.MICROPHONE_DISABLED)
        if (state.microphone == Microphone.SPEAKING) return ignore(Reason.SPEECH_OUTPUT_ACTIVE)
        if (!event.addressed) return ignore(Reason.AMBIENT_OR_ECHO)
        if (event.confidencePercent < MIN_SPEECH_CONFIDENCE) return observe(Reason.LOW_CONFIDENCE)
        if (event.kind == Kind.WAKE) return observe(Reason.WAKE_SIGNAL, Behavior.LISTEN)
        if (event.kind != Kind.UTTERANCE) return ignore(Reason.INVALID_SOURCE)
        if (!state.deliberationBudgetAvailable) return observe(Reason.RESOURCE_BUDGET)
        if (event.meaningHint == MeaningHint.INCOMPLETE ||
            (state.awaitingClarification && event.meaningHint == MeaningHint.UNKNOWN)) {
            return answer(Attention.DELIBERATE, Behavior.ASK_CLARIFICATION, Reason.INCOMPLETE_MEANING)
        }
        if (event.meaningHint == MeaningHint.QUESTION) {
            return answer(Attention.DELIBERATE, Behavior.RESPOND, Reason.ADDRESSED_QUESTION)
        }
        // A command is a request to reason, not permission to execute.
        // Existing OwnerGate/ActionEngine are never reached from this object.
        return answer(Attention.DELIBERATE, Behavior.WAIT, Reason.NEEDS_REASONING)
    }
}

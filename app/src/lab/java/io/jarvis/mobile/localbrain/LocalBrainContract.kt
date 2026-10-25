package io.jarvis.mobile.localbrain

/** Historical/model hypotheses only. No dispatch, authority or completion state. */
object LocalBrainContract {
    enum class SpeechAct { COMMAND, QUESTION, EXPLANATION, PROHIBITION, QUOTE_OR_REPORTED_SPEECH, AMBIGUOUS, UNKNOWN }
    enum class Capability { FLASHLIGHT_ON, FLASHLIGHT_OFF, HOME, BACK, RECENTS, NOTIFICATIONS, OPEN_SETTINGS, VOLUME_UP, VOLUME_DOWN, MEDIA_PLAY, MEDIA_PAUSE }
    enum class Decision { CANDIDATE_ONLY, CLARIFY, ABSTAIN, DEFER_TO_USER_APPROVED_CLOUD }
    enum class Direction { UP, DOWN }
    enum class MediaState { PLAYING, PAUSED }
    data class Slots(val enabled: Boolean? = null, val direction: Direction? = null,
                     val relativeSteps: Int? = null, val mediaState: MediaState? = null)
    data class Proposal internal constructor(
        val speechAct: SpeechAct,
        val capability: Capability?,
        val decision: Decision,
        val slots: Slots = Slots(),
        val constraints: Set<String> = emptySet(),
        val missingSlots: Set<String> = emptySet(),
        val score: Double = 0.0,
        val margin: Double = 0.0
    ) {
        init {
            require((decision == Decision.CANDIDATE_ONLY) == (capability != null))
            require(capability == null || speechAct == SpeechAct.COMMAND)
        }
        val authorityGranted: Boolean = false
        val deviceEffectVerified: Boolean = false
        val calibratedProbability: Boolean = false
        val goal: String? get() = capability?.name
    }
}

package io.jarvis.mobile.voice

import java.util.Locale

/** Exact whole-utterance stop commands, not substring matches in user requests. */
object VoiceStopPhrases {
    private val separators = Regex("[^\\p{L}\\p{N}]+")
    private val commands = setOf(
        "стоп", "остановить", "отмена", "отмени", "прекрати",
        "джарвис стоп", "стоп джарвис",
        "джарвис остановить", "джарвис отмени", "джарвис отмена",
        "джарвис прекрати",
        "jarvis stop", "stop jarvis", "cancel"
    )

    private val BARE_STOP_COMMANDS = setOf(
        "стоп", "остановить", "отмена", "отмени", "прекрати", "stop", "cancel"
    )

    fun matches(raw: String, customName: String? = null): Boolean {
        val phrase = raw.lowercase(Locale.ROOT)
            .replace('ё', 'е')
            .replace(separators, " ")
            .trim()
        if (phrase in commands) return true
        // Optional greeting must use the same strict wake grammar as normal commands.
        // Cancel only when the entire remainder is a recognized stop request.
        val command = VoiceWakePhrase.commandAfterWake(raw, customName) ?: return false
        val normalizedCommand = command.lowercase(Locale.ROOT)
            .replace('ё', 'е')
            .replace(separators, " ")
            .trim()
        return normalizedCommand in BARE_STOP_COMMANDS
    }
}

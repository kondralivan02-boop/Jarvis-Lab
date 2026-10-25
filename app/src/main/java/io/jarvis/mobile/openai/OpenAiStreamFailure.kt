package io.jarvis.mobile.openai

/** Safe, fixed categories only. Never include server response bodies or messages in diagnostics. */
enum class OpenAiStreamFailureKind { RESPONSE_FAILED, RESPONSE_INCOMPLETE, ERROR_EVENT }

class OpenAiStreamException(val kind: OpenAiStreamFailureKind) :
    IllegalStateException("OpenAI stream failure: ${kind.name}")

object OpenAiStreamFailureDiagnostic {
    fun safeMarker(error: Throwable): String {
        val failure = generateSequence(error) { it.cause }
            .take(3)
            .filterIsInstance<OpenAiStreamException>()
            .firstOrNull() ?: return ""
        return " stream=${failure.kind.name}"
    }
}

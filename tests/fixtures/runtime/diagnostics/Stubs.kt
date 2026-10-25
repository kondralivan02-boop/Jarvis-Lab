package io.jarvis.mobile.diagnostics
object OpenAiCommandMetrics {
    var records = 0
    fun record(requestCount: Int, rateLimited: Boolean) { records++ }
}
object VoiceTaskTrace {
    enum class Evidence { NONE, STATE_CONFIRMED, RETURNED_UNVERIFIED, BLOCKED, FAILED, CANCELLED }
}

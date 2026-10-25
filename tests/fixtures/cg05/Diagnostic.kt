package io.jarvis.mobile.diagnostics

object VoiceDiagnosticSession {
    enum class Stage { PLANNER_ROUND, PLANNER_FINISHED, ACTION_DISPATCH, ACTION_RESULT }
    fun recordStage(stage: Stage, text: String) = Unit
}
object OpenAiCommandMetrics {
    fun record(requestCount: Int, rateLimited: Boolean) = Unit
}

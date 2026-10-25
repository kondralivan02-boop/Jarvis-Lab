package io.jarvis.mobile.openai

class OpenAiHttpException(val statusCode: Int, val retryAfterMillis: Long? = null) : RuntimeException()
class OpenAiClient {
    var calls = 0
    var stepCount = 0
    var repeatSame = false
    var onAttempt: (() -> Unit)? = null
    fun askForActionPlan(session: OpenAiSession, model: String, userText: String,
        screenSummary: String, conversation: List<Pair<String, String>>,
        screenImageJpegBase64: String? = null, attachmentName: String? = null,
        attachmentText: String? = null, attachmentImageDataUrls: List<String> = emptyList(),
        onHttpAttempt: (() -> Unit)? = null): String {
        onHttpAttempt?.invoke(); calls++; onAttempt?.invoke()
        return if (calls > stepCount) """{"reply":"Готово","actions":[]}"""
        else """{"reply":"","actions":[{"type":"set_volume","percent":${if (repeatSame) 10 else calls}}]}"""
    }
}

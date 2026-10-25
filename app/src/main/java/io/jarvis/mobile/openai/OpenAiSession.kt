package io.jarvis.mobile.openai

data class OpenAiSession(
    val subject: String,
    val clientId: String,
    val accessToken: String,
    val refreshToken: String?,
    val idToken: String,
    val scope: String,
    val expiresAtEpochSeconds: Long
) {
    fun canUseChatGptPlan(): Boolean =
        scope.split(' ').contains("chatgpt.tokens.use.direct")
}

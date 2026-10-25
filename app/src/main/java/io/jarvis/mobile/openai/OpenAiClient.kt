package io.jarvis.mobile.openai

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL
import java.time.Duration
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.ceil
import kotlin.random.Random

class OpenAiHttpException(
    val statusCode: Int,
    val tokenExpired: Boolean,
    val oauthError: String? = null,
    val errorCode: String? = null,
    val errorType: String? = null,
    val retryAfterMillis: Long? = null
) : java.io.IOException("OpenAI HTTP $statusCode") {
    fun isRetryableRateLimit(): Boolean {
        if (statusCode != 429) return false
        if (
            errorCode != null &&
            errorCode in NON_RETRYABLE_RATE_LIMIT_CODES
        ) {
            return false
        }
        if (
            errorType != null &&
            errorType in NON_RETRYABLE_RATE_LIMIT_TYPES
        ) {
            return false
        }
        return true
    }

    companion object {
        private val NON_RETRYABLE_RATE_LIMIT_CODES = setOf(
            "credit_balance_exhausted",
            "organization_usage_limit_exceeded",
            "organization_spend_limit_exceeded",
            "project_spend_limit_exceeded",
            "insufficient_quota"
        )

        private val NON_RETRYABLE_RATE_LIMIT_TYPES = setOf(
            "insufficient_quota"
        )
    }
}

class OpenAiClient(private val auth: OpenAiAuthManager) {

    private val activeConnections = ActiveHttpConnections()

    fun cancelRequestsFor(worker: Thread) = activeConnections.cancel(worker)

    fun listModels(session: OpenAiSession): List<Pair<String, String>> =
        auth.withFreshSession(session) { active -> listModels(active.accessToken) }

    private fun httpFailure(
        status: Int,
        body: String,
        retryAfterMillis: Long? = null
    ): OpenAiHttpException {
        val parsed = runCatching { JSONObject(body) }.getOrNull()
        val error = parsed?.optJSONObject("error") ?: parsed
        val errorCode =
            error?.optString("code")
                ?.takeIf { it.isNotBlank() }
        val errorType =
            error?.optString("type")
                ?.takeIf { it.isNotBlank() }
        val expired =
            errorCode == "token_expired" ||
                errorType == "token_expired"

        return OpenAiHttpException(
            statusCode = status,
            tokenExpired = expired,
            errorCode = errorCode,
            errorType = errorType,
            retryAfterMillis = retryAfterMillis
        )
    }

    private fun listModels(accessToken: String): List<Pair<String, String>> {
        val conn = URL("https://api.openai.com/v1/models").openConnection() as HttpURLConnection
        val worker = activeConnections.register(conn)
        try {
            conn.requestMethod = "GET"
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.setRequestProperty("Authorization", "Bearer $accessToken")
            val body = readBody(conn)
            if (conn.responseCode !in 200..299) throw httpFailure(conn.responseCode, body)
            val root = runCatching { JSONObject(body) }.getOrElse { error("Invalid OpenAI model response") }
            val models = root.optJSONArray("models") ?: JSONArray()
            return buildList {
                for (i in 0 until models.length()) {
                    val item = models.optJSONObject(i) ?: continue
                    if (item.optString("visibility") != "list") continue
                    val slug = item.optString("slug")
                    if (slug.isBlank()) continue
                    add(slug to item.optString("display_name", slug))
                }
            }
        } finally {
            activeConnections.close(worker, conn)
        }
    }

    fun askForActionPlan(
        session: OpenAiSession,
        model: String,
        userText: String,
        screenSummary: String,
        conversation: List<Pair<String, String>> = emptyList(),
        screenImageJpegBase64: String? = null,
        attachmentName: String? = null,
        attachmentText: String? = null,
        attachmentImageDataUrls: List<String> = emptyList(),
        onHttpAttempt: (() -> Unit)? = null
    ): String {
        val input = JSONArray()
        conversation.takeLast(8).forEach { (role, text) ->
            input.put(JSONObject().put("role", role).put("content", text))
        }
        val userPrompt = buildString {
            append(userText)
            append("\n\nDEVICE_LOCAL_TIME: ")
            append(ZonedDateTime.now().toString())
            if (screenSummary.isNotBlank()) {
                append("\n\nCURRENT_ANDROID_SCREEN:\n")
                append(screenSummary.take(12_000))
            }
            if (!attachmentName.isNullOrBlank()) {
                append("\n\nUSER_ATTACHMENT_NAME: ")
                append(attachmentName.take(240))
            }
            if (!attachmentText.isNullOrBlank()) {
                append("\n\nUSER_ATTACHMENT_TEXT:\n")
                append(attachmentText.take(MAX_ATTACHMENT_TEXT_CHARS))
            }
        }

        val userContent = JSONArray()
            .put(
                JSONObject()
                    .put("type", "input_text")
                    .put("text", userPrompt)
            )

        screenImageJpegBase64
            ?.takeIf { it.isNotBlank() }
            ?.let { image ->
                userContent.put(
                    JSONObject()
                        .put("type", "input_image")
                        .put(
                            "image_url",
                            "data:image/jpeg;base64," + image
                        )
                        .put("detail", "auto")
                )
            }

        attachmentImageDataUrls
            .take(MAX_ATTACHMENT_IMAGES)
            .filter { it.isNotBlank() }
            .forEach { imageUrl ->
                userContent.put(
                    JSONObject()
                        .put("type", "input_image")
                        .put("image_url", imageUrl)
                        .put("detail", "auto")
                )
            }

        input.put(
            JSONObject()
                .put("role", "user")
                .put("content", userContent)
        )

        val body = JSONObject()
            .put("model", model)
            .put("store", false)
            .put("stream", true)
            .put("instructions", ACTION_INSTRUCTIONS)
            .put("text", JSONObject().put("format", actionPlanFormat()))
            .put("input", input)
            .toString()

        return auth.withFreshSession(session) { active ->
            postActionPlan(
                body = body,
                accessToken = active.accessToken,
                onHttpAttempt = onHttpAttempt
            )
        }
    }

    private fun postActionPlan(
        body: String,
        accessToken: String,
        onHttpAttempt: (() -> Unit)?
    ): String {
        var rateLimitRetries = 0
        var totalWaitMillis = 0L

        while (true) {
            onHttpAttempt?.invoke()

            try {
                return postActionPlanOnce(
                    body = body,
                    accessToken = accessToken
                )
            } catch (error: OpenAiHttpException) {
                if (
                    !error.isRetryableRateLimit() ||
                    rateLimitRetries >= MAX_RATE_LIMIT_RETRIES
                ) {
                    throw error
                }

                val retryDelay =
                    error.retryAfterMillis
                        ?: rateLimitBackoffMillis(
                            rateLimitRetries
                        )

                if (
                    retryDelay <= 0L ||
                    retryDelay > MAX_SINGLE_RATE_LIMIT_DELAY_MS ||
                    totalWaitMillis + retryDelay >
                        MAX_RATE_LIMIT_TOTAL_WAIT_MS
                ) {
                    throw error
                }

                Thread.sleep(retryDelay)
                totalWaitMillis += retryDelay
                rateLimitRetries += 1
            }
        }
    }

    private fun postActionPlanOnce(
        body: String,
        accessToken: String
    ): String {
        val conn =
            URL("https://api.openai.com/v1/responses")
                .openConnection() as HttpURLConnection
        val worker = activeConnections.register(conn)
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 20_000
            conn.readTimeout = 120_000
            conn.setRequestProperty(
                "Authorization",
                "Bearer $accessToken"
            )
            conn.setRequestProperty(
                "Content-Type",
                "application/json"
            )
            conn.outputStream.use {
                it.write(
                    body.toByteArray(Charsets.UTF_8)
                )
            }

            if (conn.responseCode !in 200..299) {
                val errorBody =
                    conn.errorStream
                        ?.bufferedReader()
                        ?.use { it.readText() }
                        .orEmpty()

                val retryAfterMillis =
                    parseRetryAfterMillis(
                        conn.getHeaderField("Retry-After")
                    )

                conn.getHeaderField("x-request-id")

                throw httpFailure(
                    status = conn.responseCode,
                    body = errorBody,
                    retryAfterMillis =
                        retryAfterMillis
                )
            }

            return readSseText(
                conn.inputStream.bufferedReader()
            )
        } finally {
            activeConnections.close(worker, conn)
        }
    }

    private fun parseRetryAfterMillis(
        raw: String?
    ): Long? {
        val value = raw?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: return null

        value.toDoubleOrNull()
            ?.takeIf { it >= 0.0 }
            ?.let {
                return ceil(it * 1_000.0)
                    .toLong()
            }

        return runCatching {
            val target =
                ZonedDateTime.parse(
                    value,
                    DateTimeFormatter.RFC_1123_DATE_TIME
                )
                    .toInstant()

            Duration.between(
                Instant.now(),
                target
            )
                .toMillis()
                .coerceAtLeast(0L)
        }.getOrNull()
    }

    private fun rateLimitBackoffMillis(
        retryIndex: Int
    ): Long {
        val exponential =
            RATE_LIMIT_BACKOFF_BASE_MS *
                (1L shl retryIndex.coerceAtMost(4))
        val jitter =
            Random.nextLong(
                0L,
                RATE_LIMIT_BACKOFF_JITTER_MS + 1L
            )

        return (exponential + jitter)
            .coerceAtMost(
                MAX_SINGLE_RATE_LIMIT_DELAY_MS
            )
    }

    private fun readSseText(reader: BufferedReader): String {
        val out = StringBuilder()
        var completed = false
        reader.useLines { lines ->
            for (line in lines) {
                if (!line.startsWith("data:")) continue
                val data = line.removePrefix("data:").trim()
                if (data.isBlank() || data == "[DONE]") continue
                val event = runCatching { JSONObject(data) }.getOrNull() ?: continue
                when (event.optString("type")) {
                    "response.output_text.delta" ->
                        out.append(event.optString("delta"))
                    "response.completed" -> {
                        completed = true
                        return@useLines
                    }
                    "response.failed" ->
                        throw OpenAiStreamException(OpenAiStreamFailureKind.RESPONSE_FAILED)
                    "response.incomplete" ->
                        throw OpenAiStreamException(OpenAiStreamFailureKind.RESPONSE_INCOMPLETE)
                    "error" ->
                        throw OpenAiStreamException(OpenAiStreamFailureKind.ERROR_EVENT)
                }
            }
        }
        require(completed) { "OpenAI stream ended before response.completed" }
        return out.toString().trim()
    }

    private fun readBody(conn: HttpURLConnection): String =
        (if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader()?.use { it.readText() }.orEmpty()

    private fun actionPlanFormat(): JSONObject {
        val variants = JSONArray()

        fun add(type: String, vararg fields: Pair<String, String>) {
            val properties = JSONObject()
                .put(
                    "type",
                    JSONObject()
                        .put("type", "string")
                        .put("enum", JSONArray().put(type))
                )
            val required = JSONArray().put("type")

            fields.forEach { (name, jsonType) ->
                properties.put(name, JSONObject().put("type", jsonType))
                required.put(name)
            }

            variants.put(
                JSONObject()
                    .put("type", "object")
                    .put("properties", properties)
                    .put("required", required)
                    .put("additionalProperties", false)
            )
        }

        add("open_app", "app" to "string")
        add("home")
        add("back")
        add("recents")
        add("notifications")
        add("read_notifications")
        add("open_notification", "query" to "string")
        add("dismiss_notification", "query" to "string")
        add("notification_access_settings")
        add("quick_settings")
        add("lock_screen")
        add("power_dialog")
        add("system_screenshot")
        add("internet_settings")
        add("bluetooth_settings")
        add("display_settings")
        add("sound_settings")
        add("tap", "x" to "number", "y" to "number")
        add(
            "swipe",
            "fromX" to "number",
            "fromY" to "number",
            "toX" to "number",
            "toY" to "number",
            "durationMs" to "integer"
        )
        add("click_text", "text" to "string")
        add("click_view_id", "viewId" to "string")
        add("type_text", "text" to "string")
        add("type_view_id", "viewId" to "string", "text" to "string")
        add("scroll_forward")
        add("scroll_backward")
        add("read_clipboard")
        add("set_clipboard", "text" to "string")
        add("set_volume", "percent" to "integer")
        add("set_flashlight", "enabled" to "boolean")
        add("set_alarm", "hour" to "integer", "minute" to "integer", "message" to "string")
        add("set_timer", "seconds" to "integer", "message" to "string")
        add("show_alarms")
        add("show_timers")
        add("open_calendar")
        add(
            "create_calendar_event",
            "title" to "string",
            "startLocal" to "string",
            "durationMinutes" to "integer",
            "location" to "string",
            "description" to "string"
        )
        add("media_play_app", "app" to "string")
        add("media_play_pause")
        add("media_next")
        add("media_previous")
        add("compose_sms_contact", "name" to "string", "text" to "string")
        add("compose_sms_number", "number" to "string", "text" to "string")
        add("call_contact", "name" to "string")
        add("call_number", "number" to "string")

        val schema = JSONObject()
            .put("type", "object")
            .put(
                "properties",
                JSONObject()
                    .put("reply", JSONObject().put("type", "string"))
                    .put(
                        "actions",
                        JSONObject()
                            .put("type", "array")
                            .put("items", JSONObject().put("anyOf", variants))
                    )
            )
            .put("required", JSONArray().put("reply").put("actions"))
            .put("additionalProperties", false)

        return JSONObject()
            .put("type", "json_schema")
            .put("name", "android_action_plan")
            .put("description", "One safe Android action plan and a short spoken reply")
            .put("strict", true)
            .put("schema", schema)
    }

    companion object {
        private const val MAX_ATTACHMENT_TEXT_CHARS = 300_000
        private const val MAX_ATTACHMENT_IMAGES = 4

        private const val MAX_RATE_LIMIT_RETRIES = 2
        private const val RATE_LIMIT_BACKOFF_BASE_MS = 750L
        private const val RATE_LIMIT_BACKOFF_JITTER_MS = 250L
        private const val MAX_SINGLE_RATE_LIMIT_DELAY_MS = 8_000L
        private const val MAX_RATE_LIMIT_TOTAL_WAIT_MS = 12_000L

        private const val ACTION_INSTRUCTIONS = """
You are the decision engine for an Android assistant. Return ONLY one compact JSON object, no markdown.
Schema:
{"reply":"short spoken reply","actions":[...]}.
Return at most ONE Android action per response. The app will execute it, observe the screen again, and ask you to continue if needed. A screen image may be attached only when Accessibility data is insufficient; use it together with CURRENT_ANDROID_SCREEN when present.
Allowed actions:
{"type":"open_app","app":"name"}
{"type":"home"}
{"type":"back"}
{"type":"recents"}
{"type":"notifications"}
{"type":"read_notifications"}
{"type":"open_notification","query":"title, app or text fragment"}
{"type":"dismiss_notification","query":"title, app or text fragment"}
{"type":"notification_access_settings"}
{"type":"quick_settings"}
{"type":"lock_screen"}
{"type":"power_dialog"}
{"type":"system_screenshot"}
{"type":"internet_settings"}
{"type":"bluetooth_settings"}
{"type":"display_settings"}
{"type":"sound_settings"}
{"type":"tap","x":123,"y":456}
{"type":"swipe","fromX":500,"fromY":1500,"toX":500,"toY":400,"durationMs":450}
{"type":"click_text","text":"visible label"}
{"type":"click_view_id","viewId":"package:id/name"}
{"type":"type_text","text":"text"}
{"type":"type_view_id","viewId":"package:id/input","text":"text"}
{"type":"scroll_forward"}
{"type":"scroll_backward"}
{"type":"read_clipboard"}
{"type":"set_clipboard","text":"text"}
{"type":"set_volume","percent":50}
{"type":"set_flashlight","enabled":true}
{"type":"set_alarm","hour":7,"minute":30,"message":"Подъём"}
{"type":"set_timer","seconds":300,"message":"Чай"}
{"type":"show_alarms"}
{"type":"show_timers"}
{"type":"open_calendar"}
{"type":"create_calendar_event","title":"Встреча","startLocal":"2026-10-03T18:30","durationMinutes":60,"location":"","description":""}
{"type":"media_play_app","app":"VK X"}
{"type":"media_play_pause"}
{"type":"media_next"}
{"type":"media_previous"}
{"type":"compose_sms_contact","name":"Иван","text":"Буду через 10 минут"}
{"type":"compose_sms_number","number":"+123","text":"Буду через 10 минут"}
{"type":"call_contact","name":"Иван"}
{"type":"call_number","number":"+123"}
Use read_clipboard only when the user explicitly asks to read, inspect, paste, summarize, or otherwise use the current clipboard. For create_calendar_event, startLocal must use ISO local date-time format such as 2026-10-03T18:30 and should be based on DEVICE_LOCAL_TIME. Use read_notifications only when the user explicitly asks to inspect/read/check notifications. Notification summaries include clearable=true/false; do not ask to dismiss a non-clearable notification. Use open_notification only when the user explicitly asks to open a notification and the target can be identified uniquely from the notification summary. A successful open_notification result only confirms that Android accepted the notification content intent; inspect CURRENT_ANDROID_SCREEN before claiming the notification itself opened successfully. Use dismiss_notification only for a notification the user specifically asked to clear; Android will require a separate confirmation, and success is reported only after the notification key disappears from the active notification set. If notification access is unavailable, use notification_access_settings. Never invent an Android action outside this allow-list. When the user asks to start or resume music in a named app, prefer media_play_app for that app instead of merely opening the app or blindly toggling play/pause. media_play_app verifies that the target app exposes a MediaSession and reaches PLAYING; if verification fails, do not claim playback succeeded. Never claim an Android action has succeeded until a Previous Android action result confirms it; before execution, use neutral wording such as «Выполняю». Results beginning with Open request sent or Calendar event editor request sent confirm only intent dispatch; inspect CURRENT_ANDROID_SCREEN before claiming the target screen actually opened. For set_alarm and set_timer, a result saying the setup/start request was sent confirms only Android intent dispatch; do not claim that the alarm or timer was actually created or started unless later device evidence confirms it. An open_app result only confirms that Android accepted the launch request. Treat the app as opened only when CURRENT_ANDROID_SCREEN shows the target package. Do not request open_app for the same app again when that target package is already observed. If a successful Tap result includes target= with a camera shutter, capture, take-photo, take-picture, or equivalent Russian camera-capture label, treat the requested single photo as already taken and do not request another tap unless the user explicitly asked for multiple photos. Prefer semantic actions in this order when possible: media_play_app, open_app, click_view_id/type_view_id, click_text/type_text, scroll_forward/scroll_backward. Use raw tap/swipe coordinates only as a last fallback, using CURRENT_ANDROID_SCREEN bounds.
For SMS, use compose_sms_contact when the user names a saved contact and compose_sms_number when a number is given. These actions only prepare the message; sending it requires a later UI click, which the Android safety gate may require the user to confirm. For a phone call, prefer call_contact when the user names a saved contact; use call_number only when the user provides a number. Never claim the call was placed. A Call request sent result confirms only that Android accepted the ACTION_CALL dispatch; do not claim an active/connected call without later device evidence. The Android app will require a separate explicit user confirmation before executing it. For any other irreversible or high-impact action not represented in the allow-list, return no action and explain that confirmation or a dedicated safe action is required.
"""
    }
}

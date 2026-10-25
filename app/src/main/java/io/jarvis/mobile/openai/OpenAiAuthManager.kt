package io.jarvis.mobile.openai

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import io.jarvis.mobile.storage.TokenVault
import org.json.JSONObject
import java.net.HttpURLConnection
import java.io.InterruptedIOException
import java.net.URL
import java.net.URLEncoder
import java.util.UUID

class OpenAiAuthManager(private val context: Context) {
    private companion object {
        const val EXPIRY_SAFETY_SECONDS = 60L
        val REFRESH_LOCK = Any()
    }
    private val vault = TokenVault(context)
    private val activeConnections = ActiveHttpConnections()

    fun cancelRequestsFor(worker: Thread) = activeConnections.cancel(worker)
    private val hostPrefs = context.getSharedPreferences("jarvis_openai_host", Context.MODE_PRIVATE)

    fun existingSession(): OpenAiSession? = vault.load()

    fun signOut() = vault.clear()

    fun beginSignIn(onComplete: (Result<OpenAiSession>) -> Unit) {
        Thread {
            runCatching {
                LoopbackCallbackServer().use { callbackServer ->
                    val verifier = Pkce.randomUrlSafe(48)
                    val state = Pkce.randomUrlSafe(24)
                    val nonce = Pkce.randomUrlSafe(24)
                    val existing = vault.load()
                    val requestedClientId = existing?.clientId ?: "dynamic_agent_client"
                    val hostId = getOrCreateHostId()

                    val query = linkedMapOf(
                        "client_id" to requestedClientId,
                        "ext_agent_host_id" to hostId,
                        "response_type" to "code",
                        "redirect_uri" to callbackServer.redirectUri,
                        "scope" to "openid profile email offline_access resource.invoke chatgpt.tokens.use.direct",
                        "resource" to "https://api.openai.com/v1",
                        "state" to state,
                        "nonce" to nonce,
                        "code_challenge_method" to "S256",
                        "code_challenge" to Pkce.challenge(verifier)
                    ).apply {
                        if (existing == null) put("agent_name_hint", "Jarvis Mobile")
                        existing?.idToken?.takeIf { it.isNotBlank() }?.let { put("id_token_hint", it) }
                    }

                    val authorizeUrl = "https://auth.openai.com/api/accounts/authorize?" +
                        query.entries.joinToString("&") { (k, v) -> "${enc(k)}=${enc(v)}" }

                    context.startActivity(
                        Intent(Intent.ACTION_VIEW, Uri.parse(authorizeUrl))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )

                    val callback = callbackServer.awaitCallback()
                    require(callback["state"] == state) { "OAuth state mismatch" }
                    callback["error"]?.let { error("OpenAI sign-in failed: $it") }
                    val code = callback["code"] ?: error("Authorization code missing")
                    val issuedClientId = callback["client_id"] ?: existing?.clientId
                        ?: error("Issued OpenAI client ID missing")
                    if (existing != null) {
                        require(issuedClientId == existing.clientId) { "OpenAI client ID changed unexpectedly" }
                    }

                    val tokenJson = exchangeCode(
                        clientId = issuedClientId,
                        code = code,
                        verifier = verifier,
                        redirectUri = callbackServer.redirectUri
                    )
                    val scope = tokenJson.optString("scope")
                    require(scope.split(' ').contains("chatgpt.tokens.use.direct")) {
                        "ChatGPT plan usage permission was not granted"
                    }

                    val idToken = tokenJson.getString("id_token")
                    val claims = JwksValidator.validateIdToken(idToken, issuedClientId, nonce)
                    val subject = claims.getString("sub")
                    if (existing != null) {
                        require(subject == existing.subject) {
                            "OpenAI account identity changed unexpectedly"
                        }
                    }

                    val session = OpenAiSession(
                        subject = subject,
                        clientId = issuedClientId,
                        accessToken = tokenJson.getString("access_token"),
                        refreshToken = tokenJson.optString("refresh_token").takeIf { it.isNotBlank() },
                        idToken = idToken,
                        scope = scope,
                        expiresAtEpochSeconds = System.currentTimeMillis() / 1000L + tokenJson.optLong("expires_in", 3600L)
                    )
                    vault.save(session)
                    session
                }
            }.also(onComplete)
        }.start()
    }

    private fun exchangeCode(clientId: String, code: String, verifier: String, redirectUri: String): JSONObject {
        val body = form(
            "grant_type" to "authorization_code",
            "client_id" to clientId,
            "code" to code,
            "code_verifier" to verifier,
            "redirect_uri" to redirectUri,
            "resource" to "https://api.openai.com/v1"
        )
        return postForm("https://auth.openai.com/api/accounts/oauth/token", body)
    }

    fun <T> withFreshSession(session: OpenAiSession, request: (OpenAiSession) -> T): T {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("OpenAI session cancelled")
        if (!hasNetwork()) throw NetworkUnavailableException()
        var active = currentSession(session)
        var refreshAttempted = false
        if (active.expiresAtEpochSeconds <= System.currentTimeMillis() / 1000L + EXPIRY_SAFETY_SECONDS) {
            active = refresh(active)
            refreshAttempted = true
        }
        try {
            return request(active)
        } catch (error: Exception) {
            if (
                error is OpenAiHttpException &&
                error.statusCode == 429
            ) {
                throw error
            }
            if (error !is OpenAiHttpException || error.statusCode != 401 || !error.tokenExpired) {
                if (refreshAttempted) throw OpenAiRequestAfterRefreshException(error)
                throw error
            }
            if (refreshAttempted) {
                throw AuthAfterRefreshException()
            }
        }
        // Retry only this HTTP request, never the Android action loop.
        active = refresh(active)
        try {
            return request(active)
        } catch (error: Exception) {
            if (
                error is OpenAiHttpException &&
                error.statusCode == 429
            ) {
                throw error
            }
            if (error is OpenAiHttpException && error.statusCode == 401 && error.tokenExpired) {
                throw AuthAfterRefreshException()
            }
            throw OpenAiRequestAfterRefreshException(error)
        }
    }

    private fun hasNetwork(): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val network = manager.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun currentSession(session: OpenAiSession): OpenAiSession = synchronized(TokenVault.SESSION_LOCK) {
        val current = vault.load() ?: throw reauthRequired()
        if (current.subject != session.subject || current.clientId != session.clientId) throw reauthRequired()
        current
    }

    fun refresh(session: OpenAiSession): OpenAiSession = synchronized(REFRESH_LOCK) {
        val current = currentSession(session)
        if (current.accessToken != session.accessToken &&
            current.expiresAtEpochSeconds > System.currentTimeMillis() / 1000L + EXPIRY_SAFETY_SECONDS) {
            return@synchronized current
        }
        val refreshToken = current.refreshToken?.takeIf { it.isNotBlank() } ?: run {
            invalidateRefresh(current)
            throw reauthRequired()
        }
        val tokenJson = try {
            postForm(
                "https://auth.openai.com/api/accounts/oauth/token",
                form(
                    "grant_type" to "refresh_token",
                    "client_id" to session.clientId,
                    "refresh_token" to refreshToken,
                    "resource" to "https://api.openai.com/v1"
                )
            )
        } catch (error: OpenAiHttpException) {
            if (error.oauthError == "invalid_grant" || error.oauthError == "revoked") {
                invalidateRefresh(current)
                throw reauthRequired()
            }
            if (error.statusCode in 400..499 && error.statusCode != 408 && error.statusCode != 429)
                throw AuthProtocolException()
            throw SessionRefreshException()
        } catch (_: Exception) {
            throw SessionRefreshException()
        }
        val idToken = if (tokenJson.isNull("id_token")) null else
            tokenJson.optString("id_token").takeIf { it.isNotBlank() }
        if (idToken != null) {
            try {
                JwksValidator.validateRefreshedIdToken(
                    idToken, expectedAudience = session.clientId, expectedSubject = session.subject
                )
            } catch (_: JwksFetchException) {
                throw SessionRefreshException()
            } catch (_: Exception) {
                invalidateRefresh(current)
                throw reauthRequired()
            }
        }
        if ((tokenJson.has("sub") && tokenJson.optString("sub") != session.subject) ||
            (tokenJson.has("client_id") && tokenJson.optString("client_id") != session.clientId)) {
            invalidateRefresh(current)
            throw reauthRequired()
        }
        val updated = try {
            require(!tokenJson.isNull("access_token"))
            val updated = current.copy(
                accessToken = tokenJson.getString("access_token"),
                refreshToken = (if (tokenJson.isNull("refresh_token")) null else
                    tokenJson.optString("refresh_token").takeIf { it.isNotBlank() }) ?: refreshToken,
                idToken = idToken ?: current.idToken,
                scope = tokenJson.optString("scope").takeIf { it.isNotBlank() } ?: current.scope,
                expiresAtEpochSeconds = System.currentTimeMillis() / 1000L + tokenJson.optLong("expires_in", 3600L)
            )
            require(updated.accessToken.isNotBlank() && updated.canUseChatGptPlan())
            require(updated.expiresAtEpochSeconds > System.currentTimeMillis() / 1000L)
            updated
        } catch (_: Exception) {
            throw AuthProtocolException()
        }
        synchronized(TokenVault.SESSION_LOCK) sessionCommit@ {
            val latest =
                vault.load()
                    ?: throw reauthRequired()

            if (
                latest.subject != current.subject ||
                latest.clientId != current.clientId
            ) {
                throw reauthRequired()
            }

            if (latest.accessToken != current.accessToken) {
                if (
                    latest.expiresAtEpochSeconds >
                    System.currentTimeMillis() / 1000L +
                        EXPIRY_SAFETY_SECONDS
                ) {
                    return@sessionCommit latest
                }
                throw SessionRefreshException()
            }

            try {
                vault.save(updated)
            } catch (_: Exception) {
                throw SessionRefreshException()
            }
            updated
        }
    }

    private fun invalidateRefresh(session: OpenAiSession) = synchronized(TokenVault.SESSION_LOCK) {
        val current = vault.load()
        if (current != null && current.accessToken == session.accessToken) {
            vault.save(current.copy(refreshToken = null, expiresAtEpochSeconds = 0L))
        }
    }

    private fun reauthRequired() = ReauthRequiredException()

    private fun postForm(endpoint: String, body: String): JSONObject {
        val conn = URL(endpoint).openConnection() as HttpURLConnection
        val worker = activeConnections.register(conn)
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val text = (if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (conn.responseCode !in 200..299) {
                val oauthError = runCatching { JSONObject(text).optString("error").takeIf { it.isNotBlank() } }.getOrNull()
                throw OpenAiHttpException(conn.responseCode, false, oauthError)
            }
            return runCatching { JSONObject(text) }.getOrElse { error("Invalid OpenAI token response") }
        } finally {
            activeConnections.close(worker, conn)
        }
    }

    private fun form(vararg pairs: Pair<String, String>): String =
        pairs.joinToString("&") { (k, v) -> "${enc(k)}=${enc(v)}" }

    private fun enc(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name())

    private fun getOrCreateHostId(): String {
        hostPrefs.getString("ext_agent_host_id", null)?.let { return it }
        val id = "urn:uuid:${UUID.randomUUID()}"
        hostPrefs.edit().putString("ext_agent_host_id", id).apply()
        return id
    }
}

class NetworkUnavailableException : java.io.IOException("Нет подключения к интернету")
class ReauthRequiredException : IllegalStateException("Требуется ручной вход в ChatGPT: сессия не может быть обновлена")
class SessionRefreshException : java.io.IOException("Не удалось обновить сессию OpenAI; повторите запрос позже")
class AuthProtocolException : java.io.IOException("OpenAI refresh protocol/auth error; session preserved")
class AuthAfterRefreshException : java.io.IOException("OpenAI rejected the refreshed access token; session preserved")
class OpenAiRequestAfterRefreshException(cause: Exception) : java.io.IOException("OpenAI request failed after session refresh", cause)

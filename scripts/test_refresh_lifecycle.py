#!/usr/bin/env python3
"""Run production refresh/request methods on the JVM with fake vault/OAuth/JWKS.

Uses kotlinc from PATH; no fixed Gradle dependency cache is required. No real credentials,
network requests, Android actions, or device-runtime claims.
"""
from pathlib import Path
import os
import subprocess
import shutil
import tempfile

root = Path(__file__).resolve().parents[1]
compiler = shutil.which('kotlinc')
if compiler is None:
    raise SystemExit('BLOCKED: kotlinc required for refresh JVM tests')
base = root / 'app/src/main/java/io/jarvis/mobile/openai'
auth = (base / 'OpenAiAuthManager.kt').read_text()
start = auth.index('    fun <T> withFreshSession(')
end = auth.index('    private fun postForm(', start)
methods = auth[start:end]
network_start = methods.index('    private fun hasNetwork(): Boolean {')
network_end = methods.index('    private fun currentSession(', network_start)
methods = methods[:network_start] + '    private fun hasNetwork(): Boolean = true\n\n' + methods[network_end:]
companion_start = auth.index('    private companion object {')
companion_end = auth.index('\n    }', companion_start) + len('\n    }')
companion = auth[companion_start:companion_end]
session = (base / 'OpenAiSession.kt').read_text().split('\n', 1)[1]

stubs = r'''
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.io.InterruptedIOException

const val EXPIRY_SAFETY_SECONDS = 60L

class OpenAiHttpException(val statusCode: Int, val tokenExpired: Boolean, val oauthError: String? = null): Exception()
class ReauthRequiredException: Exception()
class SessionRefreshException: Exception()
class OpenAiRequestAfterRefreshException(cause: Exception): Exception(cause)
class AuthProtocolException: Exception()
class AuthAfterRefreshException: Exception()
class JwksFetchException: Exception()
class NetworkUnavailableException: Exception()
class JSONObject(private val values: Map<String, Any>) {
    fun optString(key: String) = values[key] as? String ?: ""
    fun getString(key: String) = values[key] as String
    fun optLong(key: String, fallback: Long) = values[key] as? Long ?: fallback
    fun isNull(key: String) = values[key] == null
    fun has(key: String) = values.containsKey(key)
}
class TokenVault {
    fun load() = stored
    fun save(session: OpenAiSession) { if (failSave) error("disk failure"); stored = session }
    companion object {
        val SESSION_LOCK = Any()
        @Volatile var stored: OpenAiSession? = null
        var failSave = false
    }
}
object JwksValidator {
    var failure: Exception? = null
    fun validateRefreshedIdToken(token: String, expectedAudience: String, expectedSubject: String) {
        failure?.let { throw it }
        check(token == expectedSubject) // Fake verifier: rejects invalid signature or subject.
    }
}
object Endpoint {
    val calls = AtomicInteger()
    var failure: Exception? = null
    var identity = "original"
    var malformed = false
    fun response(): JSONObject {
        calls.incrementAndGet()
        Thread.sleep(20)
        failure?.let { throw it }
        if (malformed) return JSONObject(mapOf("id_token" to identity))
        return JSONObject(mapOf("access_token" to "new", "refresh_token" to "rotated",
            "id_token" to identity, "expires_in" to 3600L))
    }
}
'''

tests = r'''
fun initial(expired: Boolean = false, refresh: String? = "old-refresh") = OpenAiSession(
    "original", "client", "old", refresh, "original", "chatgpt.tokens.use.direct",
    System.currentTimeMillis() / 1000L + if (expired) -10 else 3600)
fun reset(session: OpenAiSession) {
    TokenVault.stored = session; Endpoint.calls.set(0)
    Endpoint.failure = null; Endpoint.identity = "original"; Endpoint.malformed = false
    JwksValidator.failure = null; TokenVault.failSave = false
}
fun reauth(block: () -> Unit) {
    try { block(); error("Expected manual reauth") } catch (_: ReauthRequiredException) { }
}
fun main() {
    var passed = 0
    fun test(name: String, block: () -> Unit) {
        block(); passed++; println("PASS: $name")
    }
    val auth = OpenAiAuthManager()
    test("valid session: no refresh") {
        val s = initial(); reset(s)
        check(auth.withFreshSession(s) { it.accessToken } == "old")
        check(Endpoint.calls.get() == 0)
    }
    test("expired session: proactive refresh before request, rotation stored") {
        val s = initial(true); reset(s)
        check(auth.withFreshSession(s) { it.accessToken } == "new")
        check(Endpoint.calls.get() == 1 && TokenVault.stored!!.refreshToken == "rotated")
    }
    test("401 token_expired: one refresh and one retry") {
        val s = initial(); reset(s); var calls = 0
        check(auth.withFreshSession(s) {
            calls++; if (calls == 1) throw OpenAiHttpException(401, true); it.accessToken
        } == "new")
        check(calls == 2 && Endpoint.calls.get() == 1)
    }
    test("proactive refresh consumes budget; expired response does not refresh again") {
        val s = initial(true); reset(s); var calls = 0
        try { auth.withFreshSession(s) { calls++; throw OpenAiHttpException(401, true) }; error("expected") }
        catch (_: AuthAfterRefreshException) { }
        check(calls == 1 && Endpoint.calls.get() == 1)
    }
    test("second expired response terminates and blocks future refresh") {
        val s = initial(); reset(s); var calls = 0
        try { auth.withFreshSession(s) { calls++; throw OpenAiHttpException(401, true) }; error("expected") }
        catch (_: AuthAfterRefreshException) { }
        check(calls == 2 && Endpoint.calls.get() == 1 && TokenVault.stored!!.refreshToken == "rotated")
    }
    test("missing refresh token: manual login, no network refresh") {
        val s = initial(true, null); reset(s)
        reauth { auth.withFreshSession(s) { error("Unexpected request") } }
        check(Endpoint.calls.get() == 0)
    }
    test("rejected refresh: preserve subject, invalidate credentials, no repeated grant") {
        val s = initial(true); reset(s); Endpoint.failure = OpenAiHttpException(400, false, "invalid_grant")
        repeat(2) { reauth { auth.refresh(s) } }
        check(Endpoint.calls.get() == 1 && TokenVault.stored!!.subject == s.subject)
        check(TokenVault.stored!!.refreshToken == null)
    }
    test("other 401 and server errors: never refresh or retry") {
        for (status in listOf(401, 500)) {
            val s = initial(); reset(s); var calls = 0
            try { auth.withFreshSession(s) { calls++; throw OpenAiHttpException(status, false) } }
            catch (e: OpenAiHttpException) { check(e.statusCode == status) }
            check(calls == 1 && Endpoint.calls.get() == 0)
        }
    }
    test("429 survives proactive refresh without being wrapped") {
        val s = initial(true); reset(s); var calls = 0
        try {
            auth.withFreshSession(s) {
                calls++
                throw OpenAiHttpException(429, false)
            }
            error("Expected 429")
        } catch (e: OpenAiHttpException) {
            check(e.statusCode == 429)
        }
        check(calls == 1 && Endpoint.calls.get() == 1)
    }
    test("429 after 401 refresh remains typed and terminal") {
        val s = initial(); reset(s); var calls = 0
        try {
            auth.withFreshSession(s) {
                calls++
                if (calls == 1) throw OpenAiHttpException(401, true)
                throw OpenAiHttpException(429, false)
            }
            error("Expected 429")
        } catch (e: OpenAiHttpException) {
            check(e.statusCode == 429)
        }
        check(calls == 2 && Endpoint.calls.get() == 1)
    }
    test("failure after retry is terminal: no extra refresh or vision fallback budget") {
        val s = initial(); reset(s); var calls = 0
        try {
            auth.withFreshSession(s) {
                calls++
                if (calls == 1) throw OpenAiHttpException(401, true)
                throw OpenAiHttpException(500, false)
            }
            error("Expected terminal request error")
        } catch (e: OpenAiRequestAfterRefreshException) { check(e.cause is OpenAiHttpException && (e.cause as OpenAiHttpException).statusCode == 500) }
        check(calls == 2 && Endpoint.calls.get() == 1)
    }
    test("temporary refresh failure: one grant attempt, no original request") {
        val s = initial(true); reset(s); var calls = 0
        Endpoint.failure = OpenAiHttpException(503, false)
        try {
            auth.withFreshSession(s) { calls++; it.accessToken }
            error("Expected temporary refresh error")
        } catch (_: SessionRefreshException) { }
        check(calls == 0 && Endpoint.calls.get() == 1)
        check(TokenVault.stored!!.refreshToken == s.refreshToken)
    }
    test("60 second proactive window") {
        val s = initial().copy(expiresAtEpochSeconds = System.currentTimeMillis() / 1000L + 60); reset(s)
        check(auth.withFreshSession(s) { it.accessToken } == "new")
        check(Endpoint.calls.get() == 1)
    }
    test("timeout DNS 408 429 500 preserve vault") {
        for (failure in listOf(java.net.SocketTimeoutException(), java.net.UnknownHostException(),
            OpenAiHttpException(408, false), OpenAiHttpException(429, false), OpenAiHttpException(500, false))) {
            val s = initial(true); reset(s); Endpoint.failure = failure
            try { auth.refresh(s); error("expected") } catch (_: SessionRefreshException) { }
            check(TokenVault.stored == s)
        }
    }
    test("invalid_request and unknown 4xx preserve vault") {
        for (code in listOf("invalid_request", "unknown")) {
            val s = initial(true); reset(s); Endpoint.failure = OpenAiHttpException(400, false, code)
            try { auth.refresh(s); error("expected") } catch (_: AuthProtocolException) { }
            check(TokenVault.stored == s)
        }
    }
    test("malformed successful token response preserves vault") {
        val s = initial(true); reset(s); Endpoint.malformed = true
        try { auth.refresh(s); error("expected") } catch (_: AuthProtocolException) { }
        check(TokenVault.stored == s)
    }
    test("JWKS transport failure and vault save failure preserve old vault") {
        for (saveFailure in listOf(false, true)) {
            val s = initial(true); reset(s)
            if (saveFailure) TokenVault.failSave = true else JwksValidator.failure = JwksFetchException()
            try { auth.refresh(s); error("expected") } catch (_: SessionRefreshException) { }
            check(TokenVault.stored == s)
        }
    }
    test("refreshed ID token subject mismatch: fail closed") {
        val s = initial(true); reset(s); Endpoint.identity = "other-account"
        reauth { auth.refresh(s) }
        check(TokenVault.stored!!.subject == s.subject && TokenVault.stored!!.accessToken == "old")
        check(TokenVault.stored!!.refreshToken == null)
    }
    test("refreshed ID token signature failure: fail closed") {
        val s = initial(true); reset(s); JwksValidator.failure = IllegalArgumentException("invalid signature")
        reauth { auth.refresh(s) }
        check(TokenVault.stored!!.subject == s.subject && TokenVault.stored!!.refreshToken == null)
    }
    test("changed persisted account: no silent account switch") {
        val s = initial(); reset(s); TokenVault.stored = s.copy(subject = "other")
        reauth { auth.withFreshSession(s) { error("Unexpected request") } }
        check(Endpoint.calls.get() == 0)
    }
    test("signout: stale session must not be resurrected") {
        val s = initial(); reset(s); TokenVault.stored = null
        reauth { auth.refresh(s) }; check(TokenVault.stored == null)
    }
    test("concurrent expired callers across AuthManager instances: single refresh") {
        val s = initial(true); reset(s)
        val executor = Executors.newFixedThreadPool(8)
        try {
            val start = CountDownLatch(1)
            val tasks = (1..8).map { executor.submit<String> {
                start.await(); OpenAiAuthManager().withFreshSession(s) { it.accessToken }
            } }
            start.countDown(); tasks.forEach { check(it.get() == "new") }
            check(Endpoint.calls.get() == 1)
        } finally { executor.shutdownNow() }
    }
    test("concurrent 401 fallback: single rotated grant, exact request replay") {
        val s = initial(); reset(s)
        val executor = Executors.newFixedThreadPool(8)
        try {
            val requests = CountDownLatch(8)
            val tasks = (1..8).map { executor.submit<String> {
                var calls = 0
                OpenAiAuthManager().withFreshSession(s) {
                    calls++
                    if (calls == 1) { requests.countDown(); requests.await(); throw OpenAiHttpException(401, true) }
                    check(calls == 2); it.accessToken
                }
            } }
            tasks.forEach { check(it.get() == "new") }
            check(Endpoint.calls.get() == 1)
        } finally { executor.shutdownNow() }
    }
    println("Refresh lifecycle JVM tests: $passed passed (fake OAuth/vault/JWKS)")
}
'''

with tempfile.TemporaryDirectory(prefix='jarvis-refresh-') as directory:
    work = Path(directory)
    code = stubs + '\n' + session + '\nclass OpenAiAuthManager(private val vault: TokenVault = TokenVault()) {\n' + companion + '\n'
    code += methods + '\n    private fun postForm(endpoint: String, body: String) = Endpoint.response()\n'
    code += '    private fun form(vararg pairs: Pair<String, String>) = "fake-form"\n}\n' + tests
    source = work / 'RefreshTest.kt'
    source.write_text(code)
    output = work / 'refresh-test.jar'
    subprocess.run([compiler, str(source), '-include-runtime', '-d', str(output)], check=True)
    subprocess.run(['java', '-jar', str(output)], check=True, timeout=30)

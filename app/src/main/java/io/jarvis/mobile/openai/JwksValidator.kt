package io.jarvis.mobile.openai

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger
import java.net.HttpURLConnection
import java.net.URL
import java.io.IOException
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.RSAPublicKeySpec

object JwksValidator {
    private const val JWKS_URL = "https://auth.openai.com/.well-known/jwks.json"
    private const val ISSUER = "https://auth.openai.com"

    fun validateIdToken(idToken: String, expectedAudience: String, expectedNonce: String): JSONObject {
        return validateToken(idToken, expectedAudience, expectedNonce)
    }

    fun validateRefreshedIdToken(idToken: String, expectedAudience: String, expectedSubject: String): JSONObject {
        return validateToken(idToken, expectedAudience, null).also {
            require(it.getString("sub") == expectedSubject) { "OpenAI account identity changed during refresh" }
        }
    }

    private fun validateToken(idToken: String, expectedAudience: String, expectedNonce: String?): JSONObject {
        val parts = idToken.split('.')
        require(parts.size == 3) { "Malformed OpenAI ID token" }

        val header = JSONObject(String(decodeUrl(parts[0]), Charsets.UTF_8))
        val payload = JSONObject(String(decodeUrl(parts[1]), Charsets.UTF_8))
        val alg = header.optString("alg")
        val kid = header.optString("kid")
        require(alg == "RS256") { "Unsupported OpenAI ID-token algorithm: $alg" }
        require(kid.isNotBlank()) { "OpenAI ID token has no kid" }

        val jwk = fetchJwks().let { keys ->
            (0 until keys.length())
                .mapNotNull { keys.optJSONObject(it) }
                .firstOrNull { it.optString("kid") == kid }
        } ?: error("OpenAI signing key not found")

        val modulus = BigInteger(1, decodeUrl(jwk.getString("n")))
        val exponent = BigInteger(1, decodeUrl(jwk.getString("e")))
        val publicKey = KeyFactory.getInstance("RSA")
            .generatePublic(RSAPublicKeySpec(modulus, exponent))

        val verifier = Signature.getInstance("SHA256withRSA")
        verifier.initVerify(publicKey)
        verifier.update("${parts[0]}.${parts[1]}".toByteArray(Charsets.US_ASCII))
        require(verifier.verify(decodeUrl(parts[2]))) { "OpenAI ID-token signature verification failed" }

        require(payload.optString("iss") == ISSUER) { "Unexpected ID-token issuer" }
        require(audienceContains(payload.opt("aud"), expectedAudience)) { "Unexpected ID-token audience" }
        if (expectedNonce != null) {
            require(payload.optString("nonce") == expectedNonce) { "ID-token nonce mismatch" }
        }

        val now = System.currentTimeMillis() / 1000L
        require(payload.optLong("exp") > now) { "OpenAI ID token expired" }
        val nbf = payload.optLong("nbf", 0L)
        require(nbf == 0L || nbf <= now + 30L) { "OpenAI ID token is not valid yet" }
        return payload
    }

    private fun fetchJwks(): JSONArray {
        try {
            val conn = URL(JWKS_URL).openConnection() as HttpURLConnection
            try {
                conn.requestMethod = "GET"
                conn.connectTimeout = 15_000
                conn.readTimeout = 20_000
                val body = (if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (conn.responseCode !in 200..299) throw JwksFetchException()
                return runCatching { JSONObject(body).getJSONArray("keys") }.getOrElse { throw JwksFetchException() }
            } finally {
                conn.disconnect()
            }
        } catch (_: IOException) {
            throw JwksFetchException()
        }
    }

    private fun audienceContains(aud: Any?, expected: String): Boolean = when (aud) {
        is String -> aud == expected
        is JSONArray -> (0 until aud.length()).any { aud.optString(it) == expected }
        else -> false
    }

    private fun decodeUrl(value: String): ByteArray =
        Base64.decode(value, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
}

class JwksFetchException : IOException("OpenAI signing keys are temporarily unavailable")

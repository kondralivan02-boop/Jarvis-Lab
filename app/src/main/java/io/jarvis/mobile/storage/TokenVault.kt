package io.jarvis.mobile.storage

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import io.jarvis.mobile.openai.OpenAiSession
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class TokenVault(context: Context) {
    private val prefs = context.getSharedPreferences("jarvis_secure", Context.MODE_PRIVATE)

    fun save(session: OpenAiSession) = synchronized(SESSION_LOCK) {
        val json = JSONObject()
            .put("subject", session.subject)
            .put("clientId", session.clientId)
            .put("accessToken", session.accessToken)
            .put("refreshToken", session.refreshToken ?: JSONObject.NULL)
            .put("idToken", session.idToken)
            .put("scope", session.scope)
            .put("expiresAt", session.expiresAtEpochSeconds)
            .toString()
        check(prefs.edit().putString("session", encrypt(json)).commit()) {
            "Unable to persist encrypted OpenAI session"
        }
    }

    fun load(): OpenAiSession? = synchronized(SESSION_LOCK) {
        val blob = prefs.getString("session", null) ?: return@synchronized null
        runCatching {
            val o = JSONObject(decrypt(blob))
            OpenAiSession(
                subject = o.optString("subject"),
                clientId = o.getString("clientId"),
                accessToken = o.getString("accessToken"),
                refreshToken = if (o.isNull("refreshToken")) null else o.getString("refreshToken"),
                idToken = o.getString("idToken"),
                scope = o.getString("scope"),
                expiresAtEpochSeconds = o.getLong("expiresAt")
            )
        }.getOrNull()
    }

    fun clear() = synchronized(SESSION_LOCK) {
        if (io.jarvis.mobile.BuildConfig.APPLICATION_ID.endsWith(".lab"))
            io.jarvis.mobile.agent.ConfirmationTicketGate.invalidateAll()
        check(prefs.edit().remove("session").commit()) { "Unable to clear OpenAI session" }
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(iv + encrypted, Base64.NO_WRAP)
    }

    private fun decrypt(blob: String): String {
        val packed = Base64.decode(blob, Base64.NO_WRAP)
        require(packed.size > 12) { "Invalid encrypted session" }
        val iv = packed.copyOfRange(0, 12)
        val encrypted = packed.copyOfRange(12, packed.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(encrypted), Charsets.UTF_8)
    }

    companion object {
        val SESSION_LOCK = Any()
        private const val KEY_ALIAS = "jarvis_openai_session_v1"
    }
}

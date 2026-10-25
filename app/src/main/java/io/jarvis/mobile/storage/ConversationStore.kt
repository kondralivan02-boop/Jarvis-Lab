package io.jarvis.mobile.storage

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class ConversationStore(context: Context) {

    data class Message(
        val role: String,
        val text: String,
        val timestampMs: Long
    )

    private val prefs = context.getSharedPreferences(
        "jarvis_conversation_secure",
        Context.MODE_PRIVATE
    )

    @Synchronized
    fun load(limit: Int = MAX_MESSAGES): List<Message> {
        val blob = prefs.getString(KEY_BLOB, null) ?: return emptyList()
        val all = runCatching {
            val array = JSONArray(decrypt(blob))
            buildList {
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    val role = item.optString("role")
                    val text = item.optString("text")
                    if (role !in ALLOWED_ROLES || text.isBlank()) continue
                    add(
                        Message(
                            role = role,
                            text = text,
                            timestampMs = item.optLong("timestampMs", 0L)
                        )
                    )
                }
            }
        }.getOrElse {
            clear()
            emptyList()
        }

        return all.takeLast(limit.coerceIn(1, MAX_MESSAGES))
    }

    @Synchronized
    fun asPairs(limit: Int = 16): List<Pair<String, String>> =
        load(limit).map { it.role to it.text }

    @Synchronized
    fun append(role: String, text: String) {
        require(role in ALLOWED_ROLES) { "Unsupported conversation role: $role" }
        val clean = text.trim()
        if (clean.isBlank()) return

        val updated = (
            load(MAX_MESSAGES) +
                Message(
                    role = role,
                    text = clean.take(MAX_TEXT_LENGTH),
                    timestampMs = System.currentTimeMillis()
                )
            ).takeLast(MAX_MESSAGES)

        save(updated)
    }

    @Synchronized
    fun clear() {
        prefs.edit().remove(KEY_BLOB).apply()
    }

    private fun save(messages: List<Message>) {
        val array = JSONArray()
        messages.forEach { message ->
            array.put(
                JSONObject()
                    .put("role", message.role)
                    .put("text", message.text)
                    .put("timestampMs", message.timestampMs)
            )
        }
        prefs.edit()
            .putString(KEY_BLOB, encrypt(array.toString()))
            .apply()
    }

    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply {
            load(null)
        }

        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let {
            return it
        }

        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            "AndroidKeyStore"
        )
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
        val packed = cipher.iv + cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(packed, Base64.NO_WRAP)
    }

    private fun decrypt(blob: String): String {
        val packed = Base64.decode(blob, Base64.NO_WRAP)
        require(packed.size > IV_SIZE) { "Invalid conversation blob" }

        val iv = packed.copyOfRange(0, IV_SIZE)
        val encrypted = packed.copyOfRange(IV_SIZE, packed.size)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            key(),
            GCMParameterSpec(128, iv)
        )

        return String(
            cipher.doFinal(encrypted),
            Charsets.UTF_8
        )
    }

    companion object {
        private const val KEY_BLOB = "conversation"
        private const val KEY_ALIAS = "jarvis_conversation_v1"
        private const val IV_SIZE = 12
        private const val MAX_MESSAGES = 40
        private const val MAX_TEXT_LENGTH = 8_000

        private val ALLOWED_ROLES = setOf("user", "assistant")
    }
}

package io.jarvis.mobile.security

import android.content.Context
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec

class DeviceIdentity(private val context: Context) {

    fun combinedFingerprint(): String {
        val androidId = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ANDROID_ID
        ).orEmpty()
        require(androidId.isNotBlank()) { "ANDROID_ID is unavailable" }

        return sha256(
            "jarvis-mobile-device-v2|" +
                context.packageName + "|" +
                androidId + "|" +
                publicKeyFingerprint()
        )
    }

    fun publicKeyFingerprint(): String =
        sha256(getOrCreateKeyEntry().certificate.publicKey.encoded)

    fun signChallenge(challenge: ByteArray): ByteArray {
        val entry = getOrCreateKeyEntry()
        return Signature.getInstance("SHA256withECDSA").run {
            initSign(entry.privateKey)
            update(challenge)
            sign()
        }
    }

    private fun getOrCreateKeyEntry(): KeyStore.PrivateKeyEntry {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.PrivateKeyEntry)?.let { return it }

        val generator = KeyPairGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_EC,
            "AndroidKeyStore"
        )
        generator.initialize(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
            )
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .setUserAuthenticationRequired(false)
                .build()
        )
        generator.generateKeyPair()
        return keyStore.getEntry(KEY_ALIAS, null) as KeyStore.PrivateKeyEntry
    }

    private fun sha256(value: String): String =
        sha256(value.toByteArray(Charsets.UTF_8))

    private fun sha256(value: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value)
            .joinToString("") { "%02x".format(it) }

    companion object {
        private const val KEY_ALIAS = "jarvis_device_identity_v1"
    }
}

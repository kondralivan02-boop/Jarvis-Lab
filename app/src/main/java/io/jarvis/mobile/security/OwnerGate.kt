package io.jarvis.mobile.security

import android.content.Context
import io.jarvis.mobile.BuildConfig
import io.jarvis.mobile.openai.OpenAiSession
import java.security.MessageDigest

class OwnerGate(context: Context) {
    enum class Mode { ENROLLMENT_ONLY, LOCKED, LOCAL_APP }

    // Lab relies on Android permissions and operation-specific consent, not phone/account binding.
    private val localApp = BuildConfig.APPLICATION_ID == "io.jarvis.mobile.lab"
    private val deviceIdentity = DeviceIdentity(context)

    val mode: Mode
        get() = if (localApp) Mode.LOCAL_APP else if (
            BuildConfig.OWNER_DEVICE_SHA256.isBlank() ||
            BuildConfig.OWNER_ACCOUNT_SHA256.isBlank()
        ) {
            Mode.ENROLLMENT_ONLY
        } else {
            Mode.LOCKED
        }

    fun deviceFingerprint(): String =
        if (localApp) "NOT_BOUND" else deviceIdentity.combinedFingerprint()

    fun deviceKeyFingerprint(): String =
        if (localApp) "NOT_BOUND" else deviceIdentity.publicKeyFingerprint()

    fun accountFingerprint(session: OpenAiSession): String =
        sha256(session.subject)

    fun authorizationStatus(session: OpenAiSession?): String {
        if (localApp) return "LOCAL_APP"
        if (mode == Mode.ENROLLMENT_ONLY) return "ENROLLMENT_ONLY"
        if (session == null) return "NO_OPENAI_SESSION"
        if (!constantTimeEquals(deviceFingerprint(), BuildConfig.OWNER_DEVICE_SHA256)) {
            return "DEVICE_MISMATCH"
        }
        if (!constantTimeEquals(accountFingerprint(session), BuildConfig.OWNER_ACCOUNT_SHA256)) {
            return "ACCOUNT_MISMATCH"
        }
        return "AUTHORIZED"
    }

    fun requireAssistantAccess(session: OpenAiSession?) {
        if (localApp || mode == Mode.ENROLLMENT_ONLY) return
        requireAuthorized(session)
    }

    fun canExecuteAndroidActions(session: OpenAiSession?): Boolean =
        if (localApp) true else mode == Mode.LOCKED &&
            authorizationStatus(session) == "AUTHORIZED"

    fun requireAuthorized(session: OpenAiSession?) {
        if (localApp) return
        val status = authorizationStatus(session)
        require(status == "AUTHORIZED") {
            when (status) {
                "ENROLLMENT_ONLY" ->
                    "This enrollment build cannot execute Android actions"
                "DEVICE_MISMATCH" ->
                    "This APK is locked to a different Android device"
                "ACCOUNT_MISMATCH" ->
                    "This APK is locked to a different ChatGPT account"
                else ->
                    "Owner authorization failed: $status"
            }
        }
    }

    private fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun constantTimeEquals(leftHex: String, rightHex: String): Boolean {
        val left = leftHex.lowercase().toByteArray(Charsets.US_ASCII)
        val right = rightHex.lowercase().toByteArray(Charsets.US_ASCII)
        return MessageDigest.isEqual(left, right)
    }
}

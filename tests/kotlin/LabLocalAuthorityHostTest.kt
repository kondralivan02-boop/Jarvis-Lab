import android.content.Context
import io.jarvis.mobile.BuildConfig
import io.jarvis.mobile.openai.OpenAiSession
import io.jarvis.mobile.security.DeviceIdentity
import io.jarvis.mobile.security.OwnerGate
import java.security.MessageDigest

private fun sha(value: String) = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray()).joinToString("") { "%02x".format(it) }

fun main() {
    var count = 0
    fun test(name: String, block: () -> Unit) { block(); count++; println("PASS: $name") }
    BuildConfig.APPLICATION_ID = "io.jarvis.mobile.lab"
    BuildConfig.OWNER_DEVICE_SHA256 = "deadbeef"
    BuildConfig.OWNER_ACCOUNT_SHA256 = "deadbeef"
    val lab = OwnerGate(Context())
    test("Lab has no phone/account binding") {
        check(lab.mode == OwnerGate.Mode.LOCAL_APP)
        check(lab.authorizationStatus(null) == "LOCAL_APP")
        check(lab.canExecuteAndroidActions(null))
        lab.requireAuthorized(null)
        lab.requireAssistantAccess(null)
    }
    test("Lab fingerprint does not access Android Keystore") {
        check(lab.deviceFingerprint() == "NOT_BOUND")
        check(lab.deviceKeyFingerprint() == "NOT_BOUND")
        check(DeviceIdentity.accesses == 0)
    }
    BuildConfig.APPLICATION_ID = "io.jarvis.mobile.diagnostics.lab"
    BuildConfig.OWNER_DEVICE_SHA256 = ""
    BuildConfig.OWNER_ACCOUNT_SHA256 = ""
    val diagnostic = OwnerGate(Context())
    test("DiagnosticsLab cannot inherit local action authority") {
        check(diagnostic.mode == OwnerGate.Mode.ENROLLMENT_ONLY)
        check(!diagnostic.canExecuteAndroidActions(null))
        check(runCatching { diagnostic.requireAuthorized(null) }.isFailure)
    }
    BuildConfig.APPLICATION_ID = "io.jarvis.mobile"
    BuildConfig.OWNER_DEVICE_SHA256 = ""
    BuildConfig.OWNER_ACCOUNT_SHA256 = ""
    val enrollment = OwnerGate(Context())
    test("Stable enrollment still denies Android actions") {
        check(enrollment.mode == OwnerGate.Mode.ENROLLMENT_ONLY)
        check(!enrollment.canExecuteAndroidActions(null))
        check(runCatching { enrollment.requireAuthorized(null) }.isFailure)
    }
    BuildConfig.OWNER_DEVICE_SHA256 = "a".repeat(64)
    BuildConfig.OWNER_ACCOUNT_SHA256 = sha("owner")
    val stable = OwnerGate(Context())
    test("Stable owner gate still denies missing session") {
        check(stable.mode == OwnerGate.Mode.LOCKED)
        check(!stable.canExecuteAndroidActions(null))
        check(runCatching { stable.requireAuthorized(null) }.isFailure)
    }
    test("Stable owner gate accepts matching account/device") {
        check(stable.canExecuteAndroidActions(OpenAiSession("owner")))
        check(!stable.canExecuteAndroidActions(OpenAiSession("other")))
    }
    println("LAB LOCAL AUTHORITY HOST: $count PASS; Android runtime NOT RUN")
}

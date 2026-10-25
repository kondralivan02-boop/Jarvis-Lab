package io.jarvis.mobile.agent

import android.content.Context

/** Host-only stub. NOT proof that real Android OwnerGate was executed. */
object AndroidOperationAuthority {
    var authorized = true
    var principal = "opaque-test-principal"
    var ownerChecks = 0
    var onCheck: (() -> Unit)? = null
    fun requireOwner(context: Context): String {
        ownerChecks++
        onCheck?.invoke()
        if (!authorized) throw SecurityException("TEST_OWNER_DENIED")
        return principal
    }
}
object ConfirmationTicketGate {
    fun invalidateAll() = Unit
}

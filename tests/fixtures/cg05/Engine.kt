package io.jarvis.mobile.agent

import android.content.Context

/** Test seam only: does not execute Android or prove real permissions. */
object AndroidOperationAuthority {
    var authorized = true
    var onCheck: (() -> Unit)? = null
    fun requireOwner(context: Context): String {
        onCheck?.invoke()
        check(authorized) { "TEST_OWNER_DENIED" }
        return "host-principal"
    }
}
class ActionEngine(val context: Context) {
    val executed = mutableListOf<Action>()
    var permission = true
    var fail = false
    var mutate = true
    var requireConfirmation = false
    var visionWanted = false
    var captures = 0
    var onPreflight: (() -> Unit)? = null
    var beforeExecute: (() -> Unit)? = null
    fun screenSummary() = "volume=" + context.audio!!.index
    fun shouldUseVision(summary: String, previous: String?) = visionWanted
    fun captureVisionFrame(): String? { captures++; return null }
    fun canonicalAction(action: Action) = action
    fun preflightConfirmation(action: Action): Result<String?> {
        onPreflight?.invoke()
        return if (permission) Result.success(null) else Result.failure(SecurityException("TEST_PERMISSION_DENIED"))
    }
    fun isCameraCaptureAction(action: Action) = false
    fun operationBinding(action: Action): OperationBinding? = null
    fun confirmationText(action: Action, cameraCaptureAuthorized: Boolean = false) =
        if (requireConfirmation) "Confirm exact operation" else null
    fun execute(action: Action, cameraCaptureConfirmed: Boolean = false,
                confirmationTicket: ConfirmationTicketGate.Ticket? = null,
                expectedEpoch: Long = AgentCommandCancellation.snapshot()): Result<String> = runCatching {
        beforeExecute?.invoke()
        check(AgentCommandCancellation.isActive(expectedEpoch)) { "TEST_CANCELLED" }
        check(permission) { "TEST_PERMISSION_DENIED" }
        AndroidOperationAuthority.requireOwner(context)
        check(!requireConfirmation || confirmationTicket != null) { "TEST_CONFIRMATION_REQUIRED" }
        if (fail) error("TEST_EXECUTOR_FAILED")
        executed += action
        if (action is Action.SetVolume && mutate) {
            context.audio!!.index = (context.audio!!.maximum * action.percent / 100.0).toInt()
        }
        "Media volume ${(action as? Action.SetVolume)?.percent ?: 0}% confirmed"
    }
}

package io.jarvis.mobile.agent

import android.content.Context
import android.content.pm.PackageManager
import android.app.KeyguardManager
import io.jarvis.mobile.BuildConfig
import io.jarvis.mobile.accessibility.JarvisAccessibilityService
import io.jarvis.mobile.notifications.JarvisNotificationListenerService
import io.jarvis.mobile.openai.OpenAiAuthManager
import io.jarvis.mobile.security.OwnerGate
import java.security.MessageDigest
import java.util.concurrent.locks.ReentrantLock

/** Android adapter for the existing ticket gate. No model, memory or caller Boolean is authority. */
object AndroidOperationAuthority {
    private val dispatchLock = ReentrantLock()
    private class Lease(val operation: OperationBinding, val epoch: Long, val photo: Boolean, val confirmed: Boolean, val context: Context) { var serviceUsed = false }
    private val current = ThreadLocal<Lease?>()
    @Volatile private var observing = false
    @Synchronized private fun observeRevocations(context: Context) {
        if (observing) return
        val app = context.applicationContext
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: android.content.Intent?) { ConfirmationTicketGate.invalidateAll() }
        }
        val filter = android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_OFF).apply {
            addAction(android.content.Intent.ACTION_USER_PRESENT)
        }
        if (android.os.Build.VERSION.SDK_INT >= 33) app.registerReceiver(receiver,filter,Context.RECEIVER_NOT_EXPORTED)
        else app.registerReceiver(receiver,filter)
        observing = true
    }
    private fun authorize(valid: Boolean, reason: () -> String) { if (!valid) throw SecurityException(reason()) }
    private fun active(epoch: Long) { if (!AgentCommandCancellation.isActive(epoch)) throw java.util.concurrent.CancellationException("OPERATION_CANCELLED") }
    private fun lab() = BuildConfig.APPLICATION_ID.endsWith(".lab")
    private fun digest(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray())
        .joinToString("") { "%02x".format(it) }

    fun requireOwner(context: Context): String {
        // Lab app identity is not tied to Android ID, Keystore or OpenAI.
        // The existing lease, permissions, lock and confirmation gates still apply.
        if (BuildConfig.APPLICATION_ID == "io.jarvis.mobile.lab") return digest("local-app-v1:" + context.packageName)
        val session = OpenAiAuthManager(context.applicationContext).existingSession()
            ?: throw SecurityException("OPERATION_NO_OWNER_SESSION")
        val gate = OwnerGate(context.applicationContext)
        try { gate.requireAuthorized(session) } catch (e: IllegalArgumentException) { throw SecurityException("OPERATION_OWNER_DENIED",e) }
        return digest(gate.deviceFingerprint()+":"+session.subject+":"+session.clientId+":"+session.idToken)
    }

    fun snapshot(context: Context, action: Action): OperationBinding {
        observeRevocations(context)
        val principal = requireOwner(context)
        val revision = ConfirmationTicketGate.contextRevision()
        val windowRevision = ConfirmationTicketGate.windowRevision()
        val target = when (action) {
            is Action.Tap, is Action.Swipe, is Action.ClickText, is Action.ClickViewId,
            is Action.TypeText, is Action.TypeViewId, Action.ScrollForward, Action.ScrollBackward,
            Action.ReadClipboard, is Action.SetClipboard, Action.SystemScreenshot ->
                JarvisAccessibilityService.instance?.operationFingerprint(action)
                    ?: throw SecurityException("OPERATION_TARGET_UNAVAILABLE")
            is Action.DismissNotification -> JarvisNotificationListenerService.instance
                ?.operationFingerprint(action.query) ?: throw SecurityException("OPERATION_NOTIFICATION_UNAVAILABLE")
            is Action.OpenNotification -> JarvisNotificationListenerService.instance
                ?.operationFingerprint(action.query) ?: throw SecurityException("OPERATION_NOTIFICATION_UNAVAILABLE")
            Action.ReadNotifications -> JarvisNotificationListenerService.instance
                ?.operationFingerprint(null) ?: throw SecurityException("OPERATION_NOTIFICATION_UNAVAILABLE")
            else -> "NON_UI"
        }
        if (requiresUnlocked(action)) {
            val keyguard = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            if (keyguard == null || keyguard.isDeviceLocked || keyguard.isKeyguardLocked)
                throw SecurityException("OPERATION_DEVICE_LOCKED")
        }
        val permissions = listOf(android.Manifest.permission.CAMERA, android.Manifest.permission.CALL_PHONE,
            android.Manifest.permission.READ_CONTACTS, android.Manifest.permission.RECORD_AUDIO)
            .joinToString("") { if(context.checkSelfPermission(it)==PackageManager.PERMISSION_GRANTED) "1" else "0" }
        authorize(revision == ConfirmationTicketGate.contextRevision()) { "OPERATION_CONTEXT_CHANGED" }
        val recipientIntent = when(action) {
            is Action.CallNumber -> android.content.Intent(android.content.Intent.ACTION_CALL,android.net.Uri.parse("tel:"+action.number))
            is Action.ComposeSmsNumber -> android.content.Intent(android.content.Intent.ACTION_SENDTO,android.net.Uri.parse("smsto:"+action.number))
            else -> null
        }
        val component = recipientIntent?.let {
            it.resolveActivity(context.packageManager)?.flattenToString()
                ?: throw SecurityException("OPERATION_RECIPIENT_APP_UNAVAILABLE")
        }
        return OperationBinding(action, principal, target, permissions, revision,component,windowRevision)
    }

    private fun requiresUnlocked(action: Action): Boolean = when(action) {
        is Action.SetFlashlight, is Action.SetVolume, Action.MediaPlayPause, Action.MediaNext, Action.MediaPrevious -> false
        else -> true
    }

    fun confirmationText(action: Action, target: String): String? = when(action) {
        Action.ReadNotifications -> "Подтвердить чтение текущих уведомлений"
        Action.ReadClipboard -> "Подтвердить чтение буфера обмена"
        is Action.ComposeSmsNumber -> "Открыть SMS для " + action.number + ": " + action.text.take(180)
        is Action.ComposeSmsContact -> throw SecurityException("OPERATION_RECIPIENT_NOT_CANONICAL")
        is Action.DismissNotification -> "Удалить уведомление: " + action.query.take(120) + ". " +
            (JarvisNotificationListenerService.instance?.validateDismissTarget(action.query)
                ?: throw SecurityException("OPERATION_NOTIFICATION_UNAVAILABLE"))
        is Action.TypeText -> "Подтвердить ввод текста в текущую цель"
        is Action.TypeViewId -> "Подтвердить ввод текста в " + action.viewId
        else -> ActionSafetyPolicy.confirmationText(action, target)
    }

    fun needsConfirmation(action: Action, target: String) = confirmationText(action,target) != null

    /** Compare the exact resolved object immediately before its use, not a second query result. */
    fun requireBoundContext(fingerprint: String) {
        if (!lab()) return
        val lease = current.get() ?: throw SecurityException("OPERATION_PERMIT_REQUIRED")
        active(lease.epoch)
        revalidateNative(lease.context)
        authorize(lease.operation.context == fingerprint) { "OPERATION_TARGET_CHANGED" }
    }

    fun targetDescriptor(action: Action): String {
        val service = JarvisAccessibilityService.instance
        return when(action) {
            is Action.Tap -> service?.describeNodeAt(action.x,action.y).orEmpty()
            is Action.ClickText -> action.text + " | " + service?.describeText(action.text).orEmpty()
            is Action.ClickViewId -> action.viewId + " | " + service?.describeViewId(action.viewId).orEmpty()
            else -> ""
        }
    }

    /** All actual native side effects are serialized; lock is never held by the UI ticket handler. */
    fun execute(context: Context, action: Action, ticket: ConfirmationTicketGate.Ticket?, epoch: Long,
                dispatch: (Boolean) -> Result<String>): Result<String> = runCatching {
        authorize(current.get() == null && dispatchLock.tryLock()) { "OPERATION_BUSY" }
        try {
            active(epoch)
            val operation = snapshot(context, action)
            val confirmed = if (ticket != null) {
                authorize(ConfirmationTicketGate.takeForDispatch(ticket, operation)) { "OPERATION_APPROVAL_INVALID" }; true
            } else false
            authorize(!needsConfirmation(action,targetDescriptor(action)) || confirmed) { "OPERATION_CONFIRMATION_REQUIRED" }
            authorize(AgentCommandCancellation.isActive(epoch) && operation == snapshot(context, action)) { "OPERATION_STALE" }
            current.set(Lease(operation,epoch,confirmed && ticket?.cameraCaptureAuthorized == true,confirmed,context.applicationContext))
            dispatch(confirmed && ticket?.cameraCaptureAuthorized == true).getOrThrow()
        } finally { current.remove(); dispatchLock.unlock() }
    }.onFailure { ConfirmationTicketGate.discard(ticket) }

    private fun sameLeaseContext(lease: Lease, fresh: OperationBinding): Boolean {
        val bound = lease.operation
        if (lease.confirmed || bound.context != "NON_UI") return bound == fresh
        // A low-risk compound operation may open its own target app before playback.
        // Only window-event revisions may advance: STOP, logout, lock and disconnect
        // still invalidate it; owner/permissions/action/recipient must remain exact.
        return fresh.revision - bound.revision == fresh.windowRevision - bound.windowRevision &&
            bound.copy(revision=fresh.revision,windowRevision=fresh.windowRevision) == fresh
    }

    /** Raw service APIs cannot be used outside the authorized one-operation dispatch. */
    fun requireServiceDispatch(context: Context, action: Action) {
        if (!lab()) return
        val lease = current.get() ?: throw SecurityException("OPERATION_PERMIT_REQUIRED")
        active(lease.epoch)
        authorize(!lease.serviceUsed && lease.operation.action == action) {
            "OPERATION_SCOPE_OR_REPLAY"
        }
        authorize(sameLeaseContext(lease,snapshot(context,action))) { "OPERATION_CONTEXT_CHANGED" }
        lease.serviceUsed = true
    }
    fun photoAuthorized(): Boolean = current.get()?.photo == true

    fun requireNativeDispatch(context: Context, action: Action) {
        if (!lab()) return
        val lease = current.get() ?: throw SecurityException("OPERATION_PERMIT_REQUIRED")
        active(lease.epoch)
        authorize(lease.operation.action == action &&
            sameLeaseContext(lease,snapshot(context,action))) { "OPERATION_STALE_NATIVE_DISPATCH" }
    }

    /** Recheck delayed native APIs too (for example playback after waiting for a session). */
    fun revalidateNative(context: Context) {
        if (!lab()) return
        val lease = current.get() ?: throw SecurityException("OPERATION_PERMIT_REQUIRED")
        requireNativeDispatch(context,lease.operation.action)
    }

    fun pinRecipientIntent(intent: android.content.Intent) {
        if (!lab()) return
        val lease = current.get() ?: throw SecurityException("OPERATION_PERMIT_REQUIRED")
        intent.component = android.content.ComponentName.unflattenFromString(
            checkNotNull(lease.operation.targetPackage) { "OPERATION_RECIPIENT_APP_UNAVAILABLE" })
            ?: throw SecurityException("OPERATION_RECIPIENT_APP_UNAVAILABLE")
    }
}

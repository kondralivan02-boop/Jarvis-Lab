package io.jarvis.mobile.agent

/** Process-only operation snapshot, never parsed from model output or persisted. */
data class OperationBinding(
    val action: Action,
    val principal: String,
    val context: String,
    val permissions: String,
    val revision: Long,
    val targetPackage: String? = null,
    val windowRevision: Long = 0L
)

/**
 * Process-local, one-time authorization for a specific pending Android action.
 *
 * Ticket validity is bound to the process-wide command cancellation epoch.
 * Only one confirmation may be pending across text and foreground voice.
 * This does not authorize the action: OwnerGate and ActionEngine checks still apply.
 */
object ConfirmationTicketGate {
    data class Ticket internal constructor(
        val id: Long,
        val cancellationEpoch: Long,
        val issuedAtNanos: Long,
        val cameraCaptureAuthorized: Boolean = false,
        val operation: OperationBinding? = null
    )

    private data class Pending(val ticket: Ticket, val action: Action)

    private const val TICKET_TTL_NANOS = 120_000_000_000L // two minutes

    private var nextId = 0L
    private var pending: Pending? = null
    private var accepted: Pending? = null
    private var revision = 0L
    private var windowRevision = 0L

    @Synchronized fun contextRevision(): Long = revision
    @Synchronized fun windowRevision(): Long = windowRevision

    @Synchronized fun invalidateForWindowChange() {
        windowRevision++
        invalidateAll()
    }

    /**
     * The requester MUST supply the epoch captured when its command began.
     * A slow/stale model result cannot issue a valid ticket after cancellation.
     */
    @Synchronized
    fun issue(action: Action, expectedEpoch: Long, confirmationText: String? = null,
              operation: OperationBinding? = null): Ticket? {
        if (!AgentCommandCancellation.isActive(expectedEpoch)) return null
        if (operation != null && (operation.action != action || operation.revision != revision)) return null
        nextId += 1L
        // Generic approvals never grant camera capture. A shutter-specific prompt
        // must be the one actually issued to the user.
        val photoApproved = confirmationText == "Подтвердить съёмку фотографии"
        val ticket = Ticket(nextId, expectedEpoch, System.nanoTime(), photoApproved, operation)
        accepted = null
        pending = Pending(ticket, action)
        return ticket
    }

    /**
     * Consumes a ticket whether active or stale. A second consume cannot succeed.
     * Cancellation can race with execution; the worker must ALSO check
     * its commandIsActive before dispatching any Android action.
     */
    @Synchronized
    fun consume(ticket: Ticket?, action: Action): Boolean =
        consumeAt(ticket, action, System.nanoTime())

    @Synchronized
    internal fun consumeAtForTest(ticket: Ticket?, action: Action, nowNanos: Long): Boolean =
        consumeAt(ticket, action, nowNanos)

    private fun consumeAt(ticket: Ticket?, action: Action, nowNanos: Long): Boolean {
        val current = pending ?: return false
        if (ticket == null || current.ticket != ticket || current.action != action) {
            return false
        }
        pending = null
        val age = nowNanos - ticket.issuedAtNanos
        val valid = age >= 0L && age < TICKET_TTL_NANOS &&
            AgentCommandCancellation.isActive(ticket.cancellationEpoch)
        if (valid) accepted = current
        return valid
    }

    /** Final one-use handoff; UI acceptance alone is never an execution permit. */
    @Synchronized fun takeForDispatch(ticket: Ticket?, operation: OperationBinding): Boolean =
        takeAt(ticket,operation,System.nanoTime())

    @Synchronized internal fun takeAtForTest(ticket: Ticket?, operation: OperationBinding, nowNanos: Long): Boolean =
        takeAt(ticket,operation,nowNanos)

    private fun takeAt(ticket: Ticket?, operation: OperationBinding, nowNanos: Long): Boolean {
        val current = accepted ?: return false
        accepted = null
        if (ticket == null || current.ticket !== ticket || ticket.operation == null ||
            current.action != operation.action || ticket.operation != operation ||
            operation.revision != revision) return false
        val age = nowNanos - ticket.issuedAtNanos
        return age in 0 until TICKET_TTL_NANOS && AgentCommandCancellation.isActive(ticket.cancellationEpoch)
    }

    @Synchronized
    fun discard(ticket: Ticket?) {
        if (pending?.ticket == ticket) pending = null
        if (accepted?.ticket == ticket) accepted = null
    }

    @Synchronized
    fun invalidateAll() {
        pending = null
        accepted = null
        revision++
    }

    @Synchronized
    internal fun resetForTest() {
        nextId = 0L
        pending = null
        accepted = null
        revision = 0L
        windowRevision = 0L
    }
}

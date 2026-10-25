package io.jarvis.mobile.agent

/** Host-only cancellation dependency. No ticket issuance or Android authority. */
object ConfirmationTicketGate {
    fun invalidateAll() = Unit
}

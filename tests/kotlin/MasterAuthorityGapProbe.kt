package io.jarvis.mobile.agent

/** Negative contract probe only. It does not perform Android actions. */
fun main() {
    val action = Action.ClickViewId("org.example:id/primary")
    val epoch = AgentCommandCancellation.snapshot()
    val bound = OperationBinding(action,"owner/session","old window and target","permissions",ConfirmationTicketGate.contextRevision())
    val ticket = checkNotNull(ConfirmationTicketGate.issue(action, epoch, "Synthetic UI confirmation",bound))
    check(ConfirmationTicketGate.consume(ticket, action))
    check(!ConfirmationTicketGate.takeForDispatch(ticket,bound.copy(context="different window/target")))
    check(!ConfirmationTicketGate.takeForDispatch(ticket,bound))
    println("MASTER AUTHORITY HOST GATE: PASS; changed context denied and accepted ticket burned")
    println("HOST CONTRACT ONLY: no Android side effect attempted; device behavior NOT RUN")
}

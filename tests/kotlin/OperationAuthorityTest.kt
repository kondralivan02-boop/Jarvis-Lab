package io.jarvis.mobile.agent

fun main() {
    var n = 0
    fun test(name: String, block: () -> Unit) { ConfirmationTicketGate.resetForTest(); block(); n++; println("PASS: $name") }
    val action = Action.ClickViewId("org.example:id/button")
    fun binding() = OperationBinding(action, "owner-session", "window/target", "permissions", ConfirmationTicketGate.contextRevision())
    fun accepted(b: OperationBinding): ConfirmationTicketGate.Ticket {
        val t = checkNotNull(ConfirmationTicketGate.issue(action, AgentCommandCancellation.snapshot(), "Synthetic confirmation", b))
        check(ConfirmationTicketGate.consume(t, action)); return t
    }
    test("accept then dispatch exactly once") {
        val b = binding(); val t = accepted(b)
        check(ConfirmationTicketGate.takeForDispatch(t, b))
        check(!ConfirmationTicketGate.takeForDispatch(t, b))
    }
    test("issued but unaccepted cannot dispatch") {
        val b = binding(); val t = ConfirmationTicketGate.issue(action, AgentCommandCancellation.snapshot(), "Synthetic", b)
        check(!ConfirmationTicketGate.takeForDispatch(t, b))
    }
    for ((name, change) in listOf<Pair<String,(OperationBinding)->OperationBinding>>(
        "owner/session" to { it.copy(principal="different") },
        "window/target" to { it.copy(context="changed") },
        "permission" to { it.copy(permissions="revoked") },
        "recipient" to { it.copy(action=Action.CallNumber("5550101")) }
    )) test("$name mismatch rejects and burns approval") {
        val b = binding(); val t = accepted(b)
        check(!ConfirmationTicketGate.takeForDispatch(t, change(b)))
        check(!ConfirmationTicketGate.takeForDispatch(t, b))
    }
    test("window invalidation after acceptance") {
        val b = binding(); val t = accepted(b); ConfirmationTicketGate.invalidateAll()
        check(!ConfirmationTicketGate.takeForDispatch(t, b))
    }
    test("STOP after acceptance") {
        val b = binding(); val t = accepted(b); AgentCommandCancellation.cancel()
        check(!ConfirmationTicketGate.takeForDispatch(t, b))
    }
    test("legacy unbound ticket cannot authorize Lab execution") {
        val t = checkNotNull(ConfirmationTicketGate.issue(action, AgentCommandCancellation.snapshot()))
        check(ConfirmationTicketGate.consume(t,action))
        check(!ConfirmationTicketGate.takeForDispatch(t,binding()))
    }
    test("superseding request revokes accepted approval") {
        val b = binding(); val t = accepted(b)
        ConfirmationTicketGate.issue(Action.Home,AgentCommandCancellation.snapshot())
        check(!ConfirmationTicketGate.takeForDispatch(t,b))
    }
    test("copy is not the original accepted capability") {
        val b = binding(); val t = accepted(b)
        check(!ConfirmationTicketGate.takeForDispatch(t.copy(),b))
    }
    test("stale snapshot cannot be issued") {
        val b = binding(); ConfirmationTicketGate.invalidateAll()
        check(ConfirmationTicketGate.issue(action,AgentCommandCancellation.snapshot(),"Synthetic",b)==null)
    }
    test("expiry after acceptance prevents dispatch") {
        val b=binding(); val t=accepted(b)
        check(!ConfirmationTicketGate.takeAtForTest(t,b,t.issuedAtNanos+120_000_000_000L))
        check(!ConfirmationTicketGate.takeForDispatch(t,b))
    }
    test("recipient handler substitution rejected") {
        val b=binding().copy(targetPackage="trusted/Handler"); val t=accepted(b)
        check(!ConfirmationTicketGate.takeForDispatch(t,b.copy(targetPackage="other/Handler")))
    }
    test("process state reset loses authority") {
        val b=binding(); val t=accepted(b); ConfirmationTicketGate.resetForTest()
        check(!ConfirmationTicketGate.takeForDispatch(t,b))
    }
    test("two concurrent consumers have one winner") {
        val b=binding(); val t=accepted(b)
        val ready=java.util.concurrent.CountDownLatch(1)
        val wins=java.util.concurrent.atomic.AtomicInteger()
        val workers=List(2) { Thread { ready.await(); if(ConfirmationTicketGate.takeForDispatch(t,b)) wins.incrementAndGet() } }
        workers.forEach { it.start() }; ready.countDown(); workers.forEach { it.join() }
        check(wins.get()==1)
    }
    test("phone recipient canonicalization preserves digits and rejects executable suffixes") {
        check(ActionCanonicalization.number("+7 (900) 123-45-67")=="+79001234567")
        for (value in listOf("123;456", "*123#", "abc123", "+12+345", "12", "１２３４"))
            check(runCatching { ActionCanonicalization.number(value) }.isFailure)
    }
    println("OPERATION AUTHORITY: $n scenarios PASS; Android runtime NOT RUN")
}

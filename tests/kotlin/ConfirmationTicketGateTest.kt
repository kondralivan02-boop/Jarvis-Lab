package io.jarvis.mobile.agent

import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

fun main() {
    var checks = 0
    fun verify(name: String, condition: Boolean) {
        check(condition) { "FAIL: $name" }
        checks++
    }

    ConfirmationTicketGate.resetForTest()
    fun issue(action: Action): ConfirmationTicketGate.Ticket =
        requireNotNull(ConfirmationTicketGate.issue(action, AgentCommandCancellation.snapshot()))

    // A generic tap approval must NEVER become a shutter approval when the UI changes.
    val unknownTap = Action.Tap(12f, 30f)
    val genericTap = requireNotNull(
        ConfirmationTicketGate.issue(
            unknownTap,
            AgentCommandCancellation.snapshot(),
            "Подтвердить нажатие по координатам на нераспознанную область"
        )
    )
    verify("generic confirmation has no camera privilege", !genericTap.cameraCaptureAuthorized)
    verify("generic confirmation is consumed once", ConfirmationTicketGate.consume(genericTap, unknownTap))
    verify(
        "generic confirmation cannot approve shutter after UI changes",
        !ActionSafetyPolicy.canDispatch(unknownTap, "Фото", genericTap.cameraCaptureAuthorized)
    )
    val shutterTap = Action.Tap(12f, 30f)
    val shutterTicket = requireNotNull(
        ConfirmationTicketGate.issue(
            shutterTap,
            AgentCommandCancellation.snapshot(),
            "Подтвердить съёмку фотографии"
        )
    )
    verify("shutter-specific prompt grants camera privilege", shutterTicket.cameraCaptureAuthorized)
    verify("shutter ticket is consumed once", ConfirmationTicketGate.consume(shutterTicket, shutterTap))
    verify(
        "shutter-specific confirmation can dispatch shutter",
        ActionSafetyPolicy.canDispatch(shutterTap, "Фото", shutterTicket.cameraCaptureAuthorized)
    )
    val otherPrompt = requireNotNull(
        ConfirmationTicketGate.issue(
            Action.Home, AgentCommandCancellation.snapshot(),
            "Подтвердить потенциально необратимое нажатие: удалить"
        )
    )
    verify("non-camera warning does not grant photo privilege", !otherPrompt.cameraCaptureAuthorized)
    verify("non-camera warning ticket remains consumable", ConfirmationTicketGate.consume(otherPrompt, Action.Home))

    val first = issue(Action.Home)
    verify("fresh ticket accepted", ConfirmationTicketGate.consume(first, Action.Home))
    verify("ticket is single use", !ConfirmationTicketGate.consume(first, Action.Home))
    verify("null ticket rejected", !ConfirmationTicketGate.consume(null, Action.Home))

    val wrongAction = issue(Action.SetFlashlight(true))
    verify("different action rejected", !ConfirmationTicketGate.consume(wrongAction, Action.Home))
    verify("wrong action cannot consume valid ticket", ConfirmationTicketGate.consume(wrongAction, Action.SetFlashlight(true)))

    val old = issue(Action.Back)
    val replacement = issue(Action.Home)
    verify("replaced ticket rejected", !ConfirmationTicketGate.consume(old, Action.Back))
    ConfirmationTicketGate.discard(old)
    verify("old ticket discard cannot erase new ticket", ConfirmationTicketGate.consume(replacement, Action.Home))

    val cancelled = issue(Action.SetFlashlight(false))
    AgentCommandCancellation.cancel()
    verify("process-wide cancel revokes pending ticket", !ConfirmationTicketGate.consume(cancelled, Action.SetFlashlight(false)))

    val staleEpoch = AgentCommandCancellation.snapshot()
    AgentCommandCancellation.cancel()
    verify(
        "late model response cannot create fresh approval",
        ConfirmationTicketGate.issue(Action.Home, staleEpoch) == null
    )

    val postCancel = issue(Action.Notifications)
    verify("new ticket after cancel is valid", ConfirmationTicketGate.consume(postCancel, Action.Notifications))

    // Reproduce STOP racing with the handoff from approval to the worker.
    val consumedBeforeStop = issue(Action.Back)
    verify("confirmation consumed immediately before stop", ConfirmationTicketGate.consume(consumedBeforeStop, Action.Back))
    AgentCommandCancellation.cancel()
    verify("stop after consume invalidates original epoch", !AgentCommandCancellation.isActive(consumedBeforeStop.cancellationEpoch))
    verify("new epoch is distinct from consumed ticket epoch", AgentCommandCancellation.snapshot() != consumedBeforeStop.cancellationEpoch)

    val explicitlyDiscarded = issue(Action.Recents)
    ConfirmationTicketGate.discard(explicitlyDiscarded)
    verify("explicit cancel invalidates ticket", !ConfirmationTicketGate.consume(explicitlyDiscarded, Action.Recents))

    val mismatched = issue(Action.SetFlashlight(true))
    verify("opposite flashlight value denied", !ConfirmationTicketGate.consume(mismatched, Action.SetFlashlight(false)))
    verify("correct flashlight value accepted", ConfirmationTicketGate.consume(mismatched, Action.SetFlashlight(true)))

    val ticket = issue(Action.Home)
    val gate = CountDownLatch(1)
    val successes = AtomicInteger(0)
    val ready = CountDownLatch(16)
    val threads = (0 until 16).map {
        Thread {
            ready.countDown()
            gate.await()
            if (ConfirmationTicketGate.consume(ticket, Action.Home)) successes.incrementAndGet()
        }.also { it.start() }
    }
    ready.await()
    gate.countDown()
    threads.forEach(Thread::join)
    verify("concurrent confirmation consumes only once", successes.get() == 1)

    val stale = issue(Action.Home)
    val next = issue(Action.Back)
    AgentCommandCancellation.cancel()
    verify("cancellation invalidates older and newer tickets", !ConfirmationTicketGate.consume(stale, Action.Home))
    verify("cancellation invalidates latest ticket", !ConfirmationTicketGate.consume(next, Action.Back))

    val invalidated = issue(Action.Home)
    ConfirmationTicketGate.invalidateAll()
    verify("explicit invalidation drops ticket", !ConfirmationTicketGate.consume(invalidated, Action.Home))

    val active = issue(Action.Home)
    val foreign = ConfirmationTicketGate.Ticket(active.id, active.cancellationEpoch + 1L, active.issuedAtNanos)
    verify("forged epoch rejected", !ConfirmationTicketGate.consume(foreign, Action.Home))
    verify("invalid ticket attempt does not consume actual", ConfirmationTicketGate.consume(active, Action.Home))

    val boundary = issue(Action.Home)
    verify("ticket accepted just before expiry", ConfirmationTicketGate.consumeAtForTest(
        boundary, Action.Home, boundary.issuedAtNanos + 120_000_000_000L - 1L
    ))
    val expired = issue(Action.SetFlashlight(true))
    verify("two-minute old ticket is rejected", !ConfirmationTicketGate.consumeAtForTest(
        expired, Action.SetFlashlight(true), expired.issuedAtNanos + 120_000_000_000L
    ))
    verify("expired ticket is not reusable", !ConfirmationTicketGate.consume(expired, Action.SetFlashlight(true)))
    val reversedClock = issue(Action.Back)
    verify("invalid negative monotonic age rejected", !ConfirmationTicketGate.consumeAtForTest(
        reversedClock, Action.Back, reversedClock.issuedAtNanos - 1L
    ))
    val freshAfterExpiry = issue(Action.Home)
    verify("fresh ticket works after earlier expiry", ConfirmationTicketGate.consume(freshAfterExpiry, Action.Home))
    println("ConfirmationTicketGate: $checks/$checks PASS")
}

package io.jarvis.mobile.tests

import io.jarvis.mobile.agent.AgentCommandCancellation
import io.jarvis.mobile.agent.Action
import io.jarvis.mobile.agent.ConfirmationTicketGate
import io.jarvis.mobile.voice.VoiceStopPhrases
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

fun main() {
    val stops = listOf(
        "Стоп", "  Джарвис, стоп!", "остановить", "СТОП, Джарвис",
        "Отмена", "Отмени", "Прекрати", "Jarvis Stop", "cancel"
    )
    val ordinary = listOf(
        "открой календарь", "джарвис открой календарь",
        "не надо останавливаться", "отмена встречи завтра",
        "остановить музыку потом"
    )
    check(stops.all(VoiceStopPhrases::matches)) { "Stop phrase was rejected" }
    check(ordinary.none(VoiceStopPhrases::matches)) { "Ordinary phrase caused cancellation" }

    // Exceptions on worker threads must fail the test, not merely print a stack trace.
    val workerFailure = AtomicReference<Throwable?>(null)
    fun checkedWorker(block: () -> Unit): Thread = Thread {
        try {
            block()
        } catch (failure: Throwable) {
            workerFailure.compareAndSet(null, failure)
        }
    }

    val initial = AgentCommandCancellation.snapshot()
    val pending = requireNotNull(ConfirmationTicketGate.issue(Action.Home, initial))
    check(AgentCommandCancellation.isActive(initial))
    AgentCommandCancellation.cancel()
    check(!AgentCommandCancellation.isActive(initial))
    check(!ConfirmationTicketGate.consume(pending, Action.Home)) {
        "Voice stop must revoke the pending confirmation"
    }
    val fresh = AgentCommandCancellation.snapshot()
    check(AgentCommandCancellation.isActive(fresh))

    // Deterministically stop a fake multi-action executor between actions.
    val firstDispatched = CountDownLatch(1)
    val releaseSecond = CountDownLatch(1)
    val actions = AtomicInteger(0)
    val worker = checkedWorker {
        val token = AgentCommandCancellation.snapshot()
        if (AgentCommandCancellation.isActive(token)) {
            actions.incrementAndGet()
            firstDispatched.countDown()
        }
        check(releaseSecond.await(5, TimeUnit.SECONDS))
        if (AgentCommandCancellation.isActive(token)) actions.incrementAndGet()
    }
    worker.start()
    check(firstDispatched.await(5, TimeUnit.SECONDS))
    AgentCommandCancellation.cancel()
    releaseSecond.countDown()
    worker.join(5_000L)
    check(!worker.isAlive)
    check(actions.get() == 1) { "Second action executed after cancellation" }

    // Cancellation while a simulated network operation is in flight.
    val enteredNetwork = CountDownLatch(1)
    val releaseNetwork = CountDownLatch(1)
    val afterNetwork = AtomicInteger(0)
    val networkWorker = checkedWorker {
        val token = AgentCommandCancellation.snapshot()
        enteredNetwork.countDown()
        check(releaseNetwork.await(5, TimeUnit.SECONDS))
        if (AgentCommandCancellation.isActive(token)) afterNetwork.incrementAndGet()
    }
    networkWorker.start()
    check(enteredNetwork.await(5, TimeUnit.SECONDS))
    AgentCommandCancellation.cancel()
    releaseNetwork.countDown()
    networkWorker.join(5_000L)
    check(!networkWorker.isAlive)
    check(afterNetwork.get() == 0) { "Network response triggered a post-cancel action" }


    // Cancellation before any Android action is dispatched.
    val beforeDispatch = CountDownLatch(1)
    val releaseDispatch = CountDownLatch(1)
    val preDispatchActions = AtomicInteger(0)
    val preDispatchWorker = checkedWorker {
        val token = AgentCommandCancellation.snapshot()
        beforeDispatch.countDown()
        check(releaseDispatch.await(5, TimeUnit.SECONDS))
        if (AgentCommandCancellation.isActive(token)) preDispatchActions.incrementAndGet()
    }
    preDispatchWorker.start()
    check(beforeDispatch.await(5, TimeUnit.SECONDS))
    AgentCommandCancellation.cancel()
    releaseDispatch.countDown()
    preDispatchWorker.join(5_000L)
    check(!preDispatchWorker.isAlive)
    check(preDispatchActions.get() == 0) { "Cancelled command dispatched its first action" }

    // A completed first dispatch cannot be undone; the next dispatch must stop.
    val dispatched = CountDownLatch(1)
    val releaseContinuation = CountDownLatch(1)
    val dispatchedCount = AtomicInteger(0)
    val postDispatchWorker = checkedWorker {
        val token = AgentCommandCancellation.snapshot()
        if (AgentCommandCancellation.isActive(token)) {
            dispatchedCount.incrementAndGet()
            dispatched.countDown()
        }
        check(releaseContinuation.await(5, TimeUnit.SECONDS))
        if (AgentCommandCancellation.isActive(token)) dispatchedCount.incrementAndGet()
    }
    postDispatchWorker.start()
    check(dispatched.await(5, TimeUnit.SECONDS))
    AgentCommandCancellation.cancel()
    releaseContinuation.countDown()
    postDispatchWorker.join(5_000L)
    check(!postDispatchWorker.isAlive)
    check(dispatchedCount.get() == 1) { "Post-dispatch cancellation allowed more actions" }

    // A late result must not be published after cancellation.
    val beforeReply = CountDownLatch(1)
    val releaseReply = CountDownLatch(1)
    val visibleReplies = AtomicInteger(0)
    val replyWorker = checkedWorker {
        val token = AgentCommandCancellation.snapshot()
        beforeReply.countDown()
        check(releaseReply.await(5, TimeUnit.SECONDS))
        if (AgentCommandCancellation.isActive(token)) visibleReplies.incrementAndGet()
    }
    replyWorker.start()
    check(beforeReply.await(5, TimeUnit.SECONDS))
    AgentCommandCancellation.cancel()
    releaseReply.countDown()
    replyWorker.join(5_000L)
    check(!replyWorker.isAlive)
    check(visibleReplies.get() == 0) { "Cancelled command published a stale reply" }

    check(workerFailure.get() == null) {
        "Worker failed: " + workerFailure.get()
    }
    println("VOICE CANCELLATION JVM: PASS; stop=${stops.size}; normal=${ordinary.size}; cancellation scenarios=5")
}

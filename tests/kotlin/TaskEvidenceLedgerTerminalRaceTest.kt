package io.jarvis.mobile.agent.runtime

import io.jarvis.mobile.agent.Action
import io.jarvis.mobile.diagnostics.VoiceTaskTrace
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Host-only: terminal ledger writes are serialized; STOP cannot undo an earlier terminal write. */
fun main() {
    val ledger = TaskEvidenceLedger
    val action = Action.SetFlashlight(true)
    val confirmed = Result.success("Flashlight on confirmed")
    var assertions = 0
    var nextId = 10_000L

    fun checkCase(ok: Boolean, reason: String) {
        check(ok) { reason }
        assertions++
    }

    fun newTask(): Long = (++nextId).also {
        ledger.begin(it)
        ledger.route(it, TaskEvidenceLedger.Route.CLOUD)
    }

    fun frozen(id: Long, expected: TaskEvidenceLedger.Status) {
        val terminal = checkNotNull(ledger.get(id))
        checkCase(terminal.status == expected, "Unexpected terminal state for $id: ${terminal.status}")
        checkCase(terminal.durationMs != null, "Terminal duration missing for $id")
        ledger.recordActionResult(id, action, confirmed)
        ledger.localResult(id, action, confirmed)
        ledger.modelReturned(id)
        ledger.cancelled(id)
        ledger.failed(id)
        ledger.blocked(id)
        ledger.pendingConfirmation(id)
        ledger.route(id, TaskEvidenceLedger.Route.LOCAL)
        checkCase(ledger.get(id) == terminal, "Late callback changed terminal task $id")
    }

    // Real worker thread, deterministic ordering: second mutation is blocked until first completes.
    fun ordered(
        first: (Long) -> Unit,
        second: (Long) -> Unit,
        expected: TaskEvidenceLedger.Status
    ) {
        val id = newTask()
        val waiting = CountDownLatch(1)
        val release = CountDownLatch(1)
        val error = AtomicReference<Throwable?>()
        val worker = Thread({
            try {
                waiting.countDown()
                check(release.await(5, TimeUnit.SECONDS)) { "Worker release timeout" }
                second(id)
            } catch (t: Throwable) {
                error.set(t)
            }
        }, "ledger-ordered-$id")
        worker.start()
        try {
            checkCase(waiting.await(5, TimeUnit.SECONDS), "Worker not ready for $id")
            first(id)
        } finally {
            release.countDown()
            worker.join(5000)
        }
        checkCase(!worker.isAlive && error.get() == null, "Worker failed for $id: ${error.get()}")
        frozen(id, expected)
    }

    ledger.resetForTest()
    ordered({ ledger.cancelled(it) }, { ledger.localResult(it, action, confirmed) },
        TaskEvidenceLedger.Status.CANCELLED)
    ordered({ ledger.localResult(it, action, confirmed) }, { ledger.cancelled(it) },
        TaskEvidenceLedger.Status.STATE_CONFIRMED)
    ordered({ ledger.cancelled(it) }, { ledger.modelReturned(it) },
        TaskEvidenceLedger.Status.CANCELLED)
    ordered({ ledger.modelReturned(it) }, { ledger.cancelled(it) },
        TaskEvidenceLedger.Status.RETURNED_UNVERIFIED)
    ordered({ ledger.pendingConfirmation(it) }, { ledger.cancelled(it) },
        TaskEvidenceLedger.Status.CANCELLED)
    ordered({ ledger.cancelled(it) }, { ledger.pendingConfirmation(it) },
        TaskEvidenceLedger.Status.CANCELLED)

    // Simultaneous terminal writes: either may win, but the losing callback must
    // never replace the first terminal result or append a post-terminal receipt.
    repeat(100) { iteration ->
        val id = newTask()
        val ready = CountDownLatch(2)
        val go = CountDownLatch(1)
        val errors = AtomicReference<Throwable?>()
        fun contender(label: String, write: () -> Unit): Thread = Thread({
            try {
                ready.countDown()
                check(go.await(5, TimeUnit.SECONDS)) { "Start timeout: $label" }
                write()
            } catch (t: Throwable) {
                errors.compareAndSet(null, t)
            }
        }, "ledger-race-$label-$id")
        val cancel = contender("stop") { ledger.cancelled(id) }
        val completion = contender("completion") {
            if (iteration % 2 == 0) ledger.localResult(id, action, confirmed)
            else ledger.modelReturned(id)
        }
        cancel.start()
        completion.start()
        try {
            checkCase(ready.await(5, TimeUnit.SECONDS), "Contenders not ready: $id")
        } finally {
            go.countDown()
            cancel.join(5000)
            completion.join(5000)
        }
        checkCase(!cancel.isAlive && !completion.isAlive && errors.get() == null,
            "Concurrent terminal writers failed for $id: ${errors.get()}")
        val snapshot = checkNotNull(ledger.get(id))
        val expected = if (iteration % 2 == 0) TaskEvidenceLedger.Status.STATE_CONFIRMED
            else TaskEvidenceLedger.Status.RETURNED_UNVERIFIED
        checkCase(snapshot.status == TaskEvidenceLedger.Status.CANCELLED || snapshot.status == expected,
            "Invalid competing terminal state for $id: ${snapshot.status}")
        val receipts = snapshot.actionReceipts
        checkCase(receipts.total == if (snapshot.status == TaskEvidenceLedger.Status.STATE_CONFIRMED) 1 else 0,
            "Receipt escaped terminal boundary for $id")
        checkCase(snapshot.evidence == when (snapshot.status) {
            TaskEvidenceLedger.Status.CANCELLED -> VoiceTaskTrace.Evidence.CANCELLED
            TaskEvidenceLedger.Status.STATE_CONFIRMED -> VoiceTaskTrace.Evidence.STATE_CONFIRMED
            else -> VoiceTaskTrace.Evidence.RETURNED_UNVERIFIED
        }, "Evidence/status mismatch for $id")
        frozen(id, snapshot.status)
    }
    checkCase(ledger.recent(100).size == 32, "Ledger exceeded bounded retention")
    println("TASK EVIDENCE LEDGER TERMINAL RACE JVM: PASS; assertions=$assertions; Android=NOT_RUN")
}

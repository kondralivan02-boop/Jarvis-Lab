package io.jarvis.mobile.diagnostics

fun main() {
    AgentStepTelemetry.resetForTest()
    check(AgentStepTelemetry.detailedDiagnostic().contains("no cloud step timing"))
    val id = AgentStepTelemetry.beginRun()
    check(id == 1L)
    check(AgentStepTelemetry.measure(id, 1, 0, AgentStepTelemetry.Stage.CLOUD_REQUEST) { 42 } == 42)
    check(AgentStepTelemetry.recent().single().outcome == AgentStepTelemetry.Outcome.RETURNED)
    val failure = runCatching {
        AgentStepTelemetry.measure(id, 1, 1, AgentStepTelemetry.Stage.ACTION_DISPATCH) {
            throw IllegalStateException("PRIVATE_INFORMATION_NEVER_LOGGED")
        }
    }
    check(failure.isFailure)
    check(AgentStepTelemetry.recent().last().outcome == AgentStepTelemetry.Outcome.FAILED)
    runCatching {
        AgentStepTelemetry.measure(id, 1, 1, AgentStepTelemetry.Stage.UI_SETTLE) {
            throw InterruptedException("STOPPED")
        }
    }
    check(AgentStepTelemetry.recent().last().outcome == AgentStepTelemetry.Outcome.CANCELLED)
    AgentStepTelemetry.record(id, 2, 1, AgentStepTelemetry.Stage.TRANSITION_CHECK,
        -100, AgentStepTelemetry.Outcome.TARGET_NOT_OBSERVED)
    check(AgentStepTelemetry.recent().last().durationMs == 0L)
    check(AgentStepTelemetry.detailedDiagnostic().contains("TARGET_NOT_OBSERVED"))
    check(!AgentStepTelemetry.detailedDiagnostic().contains("PRIVATE_INFORMATION"))
    for (n in 0..200) AgentStepTelemetry.record(id, 2, n, AgentStepTelemetry.Stage.UI_SETTLE, n.toLong())
    check(AgentStepTelemetry.recent(1000).size == 96)
    check(AgentStepTelemetry.recent(-1).isEmpty())
    val gate = java.util.concurrent.CountDownLatch(1)
    val threads = (1..4).map {
        Thread {
            gate.await()
            repeat(100) { AgentStepTelemetry.record(AgentStepTelemetry.beginRun(), 1,
                it, AgentStepTelemetry.Stage.SCREEN_OBSERVATION, 1) }
        }.also { it.start() }
    }
    gate.countDown()
    threads.forEach { it.join() }
    check(AgentStepTelemetry.recent(200).size == 96)
    println("AgentStepTelemetryTest PASS")
}

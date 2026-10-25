package io.jarvis.mobile.ui

import io.jarvis.mobile.diagnostics.VoiceTaskTrace.Evidence

/** A presenter observer is non-authoritative and detaches on service shutdown. */
fun main() {
    var assertions = 0
    fun expect(value: Boolean, label: String) { check(value) { label }; assertions++ }
    RuntimePresentation.reset()
    val stages = mutableListOf<RuntimePresentation.Phase>()
    val observer: () -> Unit = { stages.add(RuntimePresentation.snapshot().phase) }
    RuntimePresentation.observeActivity(observer)
    expect(stages == listOf(RuntimePresentation.Phase.IDLE), "Observer sees initial state")

    RuntimePresentation.command("включи фонарик", 19L) { true }
    RuntimePresentation.executing("SetFlashlight", 19L)
    RuntimePresentation.result(Evidence.RETURNED_UNVERIFIED, "sent", 19L)
    RuntimePresentation.stop()
    expect(stages == listOf(
        RuntimePresentation.Phase.IDLE,
        RuntimePresentation.Phase.THINKING,
        RuntimePresentation.Phase.EXECUTING,
        RuntimePresentation.Phase.COMPLETED,
        RuntimePresentation.Phase.IDLE
    ), "Observer receives each phase, without fabricating confirmed action")

    RuntimePresentation.executing("stale action", 19L)
    expect(stages.size == 5, "Cancelled task cannot revive indicator")
    RuntimePresentation.stopObservingActivity(observer)
    RuntimePresentation.command("later", 20L) { true }
    expect(stages.size == 5, "Disconnected Accessibility does not retain callback")
    expect(RuntimePresentation.snapshot().phase == RuntimePresentation.Phase.THINKING,
        "Unsubscribing does not stop Jarvis")
    println("RUNTIME PRESENTATION ACTIVITY OBSERVER: $assertions/$assertions PASS")
}

package io.jarvis.mobile.tests

import io.jarvis.mobile.agent.OperationPreflight
import java.util.concurrent.CancellationException

fun main() {
    var checks = 0
    fun verify(ok: Boolean) { check(ok); checks++ }
    var count = 0
    val success = OperationPreflight.inspect({ true }) { count++; "bound-target" }
    verify(success is OperationPreflight.Decision.Ready && success.value == "bound-target")
    verify(count == 1)

    var invoked = false
    verify(OperationPreflight.inspect({ false }) { invoked = true; "bad" } === OperationPreflight.Decision.Cancelled)
    verify(!invoked)

    val reasons = mapOf(
        "OPERATION_SENSITIVE_WINDOW" to OperationPreflight.Denial.SENSITIVE_WINDOW,
        "OPERATION_NO_WINDOW" to OperationPreflight.Denial.NO_WINDOW,
        "OPERATION_UNKNOWN_TARGET" to OperationPreflight.Denial.UNKNOWN_TARGET,
        "OPERATION_WINDOW_CHANGED" to OperationPreflight.Denial.WINDOW_CHANGED
    )
    reasons.forEach { (message, expected) ->
        val result = OperationPreflight.inspect<String>({ true }) { throw IllegalStateException(message) }
        verify(result is OperationPreflight.Decision.Blocked && result.denial == expected)
    }
    val security = OperationPreflight.inspect<String>({ true }) { throw SecurityException("private error") }
    verify(security is OperationPreflight.Decision.Blocked && security.denial == OperationPreflight.Denial.SECURITY)
    verify(OperationPreflight.inspect<String>({ true }) { throw CancellationException("STOP") } === OperationPreflight.Decision.Cancelled)

    var active = true
    verify(OperationPreflight.inspect({ active }) { active = false; "stale" } === OperationPreflight.Decision.Cancelled)
    active = true
    verify(OperationPreflight.inspect<String>({ active }) { active = false; error("OPERATION_WINDOW_CHANGED") } === OperationPreflight.Decision.Cancelled)

    val confirmation = OperationPreflight.inspect({ true }) { "fingerprint" to "Confirm action" }
    verify(confirmation is OperationPreflight.Decision.Ready && confirmation.value == ("fingerprint" to "Confirm action"))

    val noPrivateData = OperationPreflight.inspect<String>({ true }) { throw IllegalStateException("OPERATION_NO_WINDOW secret UI content") }
    verify(noPrivateData is OperationPreflight.Decision.Blocked && noPrivateData.denial == OperationPreflight.Denial.OTHER)
    verify(!noPrivateData.toString().contains("secret UI content"))
    verify(OperationPreflight.Denial.entries.map { it.traceCode }.toSet().size == OperationPreflight.Denial.entries.size)

    var unexpectedRethrown = false
    try { OperationPreflight.inspect<String>({ true }) { throw IllegalArgumentException("unexpected") } }
    catch (_: IllegalArgumentException) { unexpectedRethrown = true }
    verify(unexpectedRethrown)

    // Compile-time integration shape: the orchestrator returns early on deny/cancel.
    fun route(isActive: () -> Boolean, provider: () -> Pair<String, String?>): String {
        val decision = OperationPreflight.inspect(isActive, provider)
        val (binding, confirmationText) = when (decision) {
            is OperationPreflight.Decision.Ready -> decision.value
            OperationPreflight.Decision.Cancelled -> return "CANCELLED"
            is OperationPreflight.Decision.Blocked -> return "BLOCKED:${decision.denial.traceCode}"
        }
        return "$binding:${confirmationText ?: "none"}"
    }
    verify(route({ true }) { "target" to "confirm" } == "target:confirm")
    verify(route({ false }) { error("must not run") } == "CANCELLED")
    verify(route({ true }) { throw SecurityException("private") } == "BLOCKED:1")
    verify(route({ true }) { error("OPERATION_NO_WINDOW") } == "BLOCKED:3")

    println("OPERATION PREFLIGHT JVM: PASS; assertions=$checks")
}

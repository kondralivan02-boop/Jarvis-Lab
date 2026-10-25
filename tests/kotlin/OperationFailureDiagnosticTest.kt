package io.jarvis.mobile.tests

import io.jarvis.mobile.diagnostics.OperationFailureDiagnostic

fun main() {
    val site = StackTraceElement(
        "io.jarvis.mobile.accessibility.JarvisAccessibilityService",
        "operationFingerprintForTarget", "JarvisAccessibilityService.kt", 1
    )
    val wrongSite = StackTraceElement(
        "io.jarvis.mobile.accessibility.JarvisAccessibilityService",
        "tap", "JarvisAccessibilityService.kt", 2
    )
    val expected = mapOf(
        "OPERATION_SENSITIVE_WINDOW" to "SENSITIVE_WINDOW",
        "OPERATION_NO_WINDOW" to "NO_WINDOW",
        "OPERATION_UNKNOWN_TARGET" to "UNKNOWN_TARGET",
        "OPERATION_WINDOW_CHANGED" to "WINDOW_CHANGED"
    )
    expected.forEach { (message, code) ->
        check(OperationFailureDiagnostic.safeMarker(IllegalStateException(message), site) == " reason=$code")
    }
    val privateText = "OPERATION_NO_WINDOW secret UI content"
    check(OperationFailureDiagnostic.safeMarker(IllegalStateException(privateText), site) == " reason=OTHER")
    check(OperationFailureDiagnostic.safeMarker(IllegalStateException("Check failed."), site) == " reason=OTHER")
    check(OperationFailureDiagnostic.safeMarker(SecurityException("OPERATION_NO_WINDOW"), site).isEmpty())
    check(OperationFailureDiagnostic.safeMarker(IllegalStateException("OPERATION_NO_WINDOW"), wrongSite).isEmpty())
    check(OperationFailureDiagnostic.safeMarker(IllegalStateException("OPERATION_NO_WINDOW"), null).isEmpty())
    println("OPERATION FAILURE DIAGNOSTIC JVM: PASS; assertions=9")
}

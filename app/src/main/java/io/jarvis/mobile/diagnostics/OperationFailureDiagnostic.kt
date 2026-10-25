package io.jarvis.mobile.diagnostics

/**
 * A bounded, privacy-safe label for failed UI target snapshots.
 * Never persist arbitrary exception messages: they may contain screen text.
 * This marker is diagnostic only, not an authorization or retry decision.
 */
object OperationFailureDiagnostic {
    fun safeMarker(error: Throwable, frame: StackTraceElement?): String {
        if (error !is IllegalStateException ||
            frame?.className != "io.jarvis.mobile.accessibility.JarvisAccessibilityService" ||
            frame.methodName != "operationFingerprintForTarget") return ""

        val code = when (error.message) {
            "OPERATION_SENSITIVE_WINDOW" -> "SENSITIVE_WINDOW"
            "OPERATION_NO_WINDOW" -> "NO_WINDOW"
            "OPERATION_UNKNOWN_TARGET" -> "UNKNOWN_TARGET"
            "OPERATION_WINDOW_CHANGED" -> "WINDOW_CHANGED"
            else -> "OTHER"
        }
        return " reason=$code"
    }
}

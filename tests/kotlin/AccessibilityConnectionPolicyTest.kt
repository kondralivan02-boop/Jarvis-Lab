package io.jarvis.mobile.accessibility

fun main() {
    var count = 0
    fun test(value: Boolean, message: String) { check(value) { message }; count++ }
    test(AccessibilityConnectionPolicy.resolve(true, true) == AccessibilityConnectionPolicy.State.CONNECTED, "Connected service")
    test(AccessibilityConnectionPolicy.resolve(true, false) == AccessibilityConnectionPolicy.State.CONNECTED, "Process connection takes priority")
    test(AccessibilityConnectionPolicy.resolve(true, null) == AccessibilityConnectionPolicy.State.CONNECTED, "Connected when manager fails")
    test(AccessibilityConnectionPolicy.resolve(false, true) == AccessibilityConnectionPolicy.State.ENABLED_NOT_CONNECTED, "Enabled but disconnected")
    test(AccessibilityConnectionPolicy.resolve(false, false) == AccessibilityConnectionPolicy.State.DISABLED, "Not enabled")
    test(AccessibilityConnectionPolicy.resolve(false, null) == AccessibilityConnectionPolicy.State.UNKNOWN, "Unknown is not disabled")
    println("ACCESSIBILITY CONNECTION POLICY: $count/$count PASS")
}

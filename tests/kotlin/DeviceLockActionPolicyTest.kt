package io.jarvis.mobile.agent

fun main() {
    data class Case(val deviceLocked: Boolean?, val keyguardShowing: Boolean?, val blocked: Boolean)
    val cases = listOf(
        Case(false, false, false),
        Case(true, false, true),
        Case(false, true, true),
        Case(true, true, true),
        Case(null, false, true),
        Case(false, null, true),
        Case(null, null, true),
        Case(null, true, true),
        Case(true, null, true)
    )
    cases.forEachIndexed { index, case ->
        check(DeviceLockActionPolicy.blocksAutomation(case.deviceLocked, case.keyguardShowing) == case.blocked) {
            "Failed system lock state case ${index + 1}"
        }
    }
    println("DeviceLockActionPolicyTest PASS: ${cases.size} cases")
}

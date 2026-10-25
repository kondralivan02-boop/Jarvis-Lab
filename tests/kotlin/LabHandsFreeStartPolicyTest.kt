package io.jarvis.mobile.voice

fun main() {
    var checks = 0
    fun verify(value: Boolean, reason: String) {
        check(value) { reason }
        checks++
    }
    val allow = { isLab: Boolean, optedIn: Boolean, visible: Boolean, mic: Boolean, owner: Boolean,
                  running: Boolean, starting: Boolean, stopping: Boolean ->
        LabHandsFreeStartPolicy.shouldStart(isLab, optedIn, visible, mic, owner, running, starting, stopping)
    }
    verify(!allow(true, false, true, true, true, false, false, false), "Default opt-out")
    verify(!allow(false, true, true, true, true, false, false, false), "Stable build cannot autostart")
    verify(!allow(true, true, false, true, true, false, false, false), "Cannot start from background")
    verify(!allow(true, true, true, false, true, false, false, false), "Microphone denied")
    verify(!allow(true, true, true, true, false, false, false, false), "Owner not authorized")
    verify(!allow(true, true, true, true, true, true, false, false), "No duplicate running service")
    verify(!allow(true, true, true, true, true, false, true, false), "No duplicate pending startup")
    verify(!allow(true, true, true, true, true, false, false, true), "STOP in progress must win")
    verify(allow(true, true, true, true, true, false, false, false), "Explicit opt-in in visible Lab")
    verify(LabHandsFreeStartPolicy.PREFERENCES == "hearing", "Reuse existing preferences")
    verify(LabHandsFreeStartPolicy.ENABLED_KEY == "hands_free_on_resume", "Separate opt-in key")
    // A retained preference after Android kills the service is not a background trigger:
    verify(!allow(true, true, false, true, true, false, false, false), "Killed service must not auto-restart while background")
    verify(allow(true, true, true, true, true, false, false, false), "Can recover only after Activity foreground return")
    verify(!allow(true, false, true, true, true, false, false, false), "STOP/opt-out persists")
    // User can still use existing manual UI button; policy is never an Android permission.
    verify(!allow(true, true, true, true, false, false, false, false), "Preference must not impersonate OwnerGate")
    println("LAB HANDS-FREE OPT-IN POLICY JVM: PASS; assertions=$checks; android=NOT_RUN")
}

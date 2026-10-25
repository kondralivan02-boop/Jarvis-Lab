package io.jarvis.mobile.accessibility

fun main() {
    var n = 0
    fun verify(ok: Boolean, name: String) { check(ok) { name }; n++ }
    val p = JarvisOutsideActionIndicatorPolicy
    val visible = { lab: Boolean, connected: Boolean, on: Boolean, unlocked: Boolean, target: String?, phase: JarvisOutsideActionIndicatorPolicy.Activity ->
        p.shouldShow(lab, connected, on, unlocked, target, "io.jarvis.mobile.lab", phase)
    }
    verify(visible(true, true, true, true, "com.android.settings", JarvisOutsideActionIndicatorPolicy.Activity.PLANNING), "Planning outside Jarvis")
    verify(visible(true, true, true, true, "com.sec.android.app.camera", JarvisOutsideActionIndicatorPolicy.Activity.DISPATCHING), "Action outside Jarvis")
    verify(!visible(false, true, true, true, "com.android.settings", JarvisOutsideActionIndicatorPolicy.Activity.DISPATCHING), "Stable app unchanged")
    verify(!visible(true, false, true, true, "com.android.settings", JarvisOutsideActionIndicatorPolicy.Activity.DISPATCHING), "Accessibility unavailable")
    verify(!visible(true, true, false, true, "com.android.settings", JarvisOutsideActionIndicatorPolicy.Activity.DISPATCHING), "Screen off")
    verify(!visible(true, true, true, false, "com.android.settings", JarvisOutsideActionIndicatorPolicy.Activity.DISPATCHING), "Keyguard locked")
    verify(!visible(true, true, true, true, "io.jarvis.mobile.lab", JarvisOutsideActionIndicatorPolicy.Activity.DISPATCHING), "Inside Jarvis")
    verify(!visible(true, true, true, true, null, JarvisOutsideActionIndicatorPolicy.Activity.DISPATCHING), "Unknown foreground package")
    verify(!visible(true, true, true, true, "", JarvisOutsideActionIndicatorPolicy.Activity.DISPATCHING), "Blank package")
    verify(!visible(true, true, true, true, "com.android.settings", JarvisOutsideActionIndicatorPolicy.Activity.NONE), "No fabricated activity")
    verify(p.label(JarvisOutsideActionIndicatorPolicy.Activity.PLANNING) == "JARVIS · ОБРАБАТЫВАЕТ", "Planning is not action")
    verify(p.label(JarvisOutsideActionIndicatorPolicy.Activity.DISPATCHING) == "JARVIS · ДЕЙСТВИЕ", "Dispatch does not claim success")
    verify(p.label(JarvisOutsideActionIndicatorPolicy.Activity.NONE) == null, "Idle not labelled")
    println("LAB OUTSIDE ACTION INDICATOR POLICY: $n/$n PASS")
}

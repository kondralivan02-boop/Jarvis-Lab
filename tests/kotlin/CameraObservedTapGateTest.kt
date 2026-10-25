import io.jarvis.mobile.agent.Action
import io.jarvis.mobile.agent.ActionSafetyPolicy

fun main() {
    val tap = Action.Tap(10f, 20f)
    var passed = 0
    fun expect(name: String, allowed: Boolean, expected: Boolean) {
        check(allowed == expected) { "$name expected=$expected actual=$allowed" }
        passed++
    }
    expect("normal known target", ActionSafetyPolicy.canDispatchObservedTap(tap, "Настройки"), true)
    expect("new shutter without approval", ActionSafetyPolicy.canDispatchObservedTap(tap, "Фото"), false)
    expect("shutter-specific approval", ActionSafetyPolicy.canDispatchObservedTap(tap, "Фото", true), true)
    expect("empty live target", ActionSafetyPolicy.canDispatchObservedTap(tap, ""), false)
    expect("blank live target", ActionSafetyPolicy.canDispatchObservedTap(tap, "  "), false)
    expect("empty target even after shutter approval", ActionSafetyPolicy.canDispatchObservedTap(tap, "", true), false)
    expect("unlabeled button with accessibility identifier", ActionSafetyPolicy.canDispatchObservedTap(tap, "app:id/settings"), true)
    println("CAMERA OBSERVED TAP: $passed/$passed PASS")
}

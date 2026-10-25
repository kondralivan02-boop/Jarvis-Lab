package io.jarvis.mobile.storage

fun main() {
    var checks = 0
    fun verify(value: Boolean) { check(value); checks++ }
    var stored: String? = null
    var history = true
    val gate = ConversationUpdateGate({ stored }, { stored = it })
    verify(!gate.onLaunch("first", false))
    verify(stored == "first")
    verify(!gate.onLaunch("first", true))
    verify(gate.onLaunch("second", true))
    verify(!gate.onLaunch("second", true)) // recreation/relaunch
    gate.respond(ConversationUpdateGate.Choice.KEEP) { history = false }
    verify(history)
    verify(gate.onLaunch("third", true))
    gate.respond(ConversationUpdateGate.Choice.DISMISS) { history = false }
    verify(history)
    verify(!gate.onLaunch("third", true))
    stored = null // first APK with this feature, existing conversation
    verify(gate.onLaunch("migration", true))
    verify(history) // offering must never clear
    gate.respond(ConversationUpdateGate.Choice.CLEAR) { history = false }
    verify(!history)
    verify(!gate.onLaunch("next", false))
    verify(gate.onLaunch("next:version2", true)) // version fallback changes identity
    println("ConversationUpdateGate: $checks/$checks PASS")
}

package io.jarvis.mobile.accessibility

/** Enabled in Android Settings and connected in this process are different states. */
object AccessibilityConnectionPolicy {
    enum class State { CONNECTED, ENABLED_NOT_CONNECTED, DISABLED, UNKNOWN }

    fun resolve(connected: Boolean, enabled: Boolean?): State = when {
        connected -> State.CONNECTED
        enabled == true -> State.ENABLED_NOT_CONNECTED
        enabled == false -> State.DISABLED
        else -> State.UNKNOWN
    }
}

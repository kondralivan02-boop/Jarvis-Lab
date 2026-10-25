package io.jarvis.mobile.agent

/** A system lock is never permission for Jarvis to automate authentication UI. */
object DeviceLockActionPolicy {
    /** Null means Android lock-state query was unavailable: deny by default. */
    fun blocksAutomation(deviceLocked: Boolean?, keyguardShowing: Boolean?): Boolean =
        deviceLocked != false || keyguardShowing != false
}

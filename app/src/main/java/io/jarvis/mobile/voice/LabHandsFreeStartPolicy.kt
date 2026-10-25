package io.jarvis.mobile.voice

/**
 * Opt-in, Lab-only hands-free start policy. It never starts a Service itself.
 * A microphone foreground service may be started only by the already-visible
 * Activity, after explicit opt-in, Android microphone permission and OwnerGate.
 * A stored preference is not a background-service launch permission.
 */
object LabHandsFreeStartPolicy {
    const val PREFERENCES = "hearing"
    const val ENABLED_KEY = "hands_free_on_resume"

    fun shouldStart(
        isLab: Boolean,
        optedIn: Boolean,
        activityVisible: Boolean,
        microphoneGranted: Boolean,
        ownerAuthorized: Boolean,
        serviceRunning: Boolean,
        startRequested: Boolean,
        stopPending: Boolean
    ): Boolean = isLab && optedIn && activityVisible && microphoneGranted &&
        ownerAuthorized && !serviceRunning && !startRequested && !stopPending
}

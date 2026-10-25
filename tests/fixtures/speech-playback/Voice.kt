package io.jarvis.mobile.voice

object VoiceForegroundService { var serviceRunning = false }
object LabMicrophonePrivacyGate {
    const val PREFERENCES = "test"
    const val MUTED_KEY = "muted"
    fun mayCapture(isLab: Boolean, muted: Boolean) = !isLab || !muted
}

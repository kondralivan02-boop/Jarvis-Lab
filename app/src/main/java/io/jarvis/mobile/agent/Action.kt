package io.jarvis.mobile.agent

sealed interface Action {
    data class OpenApp(val appName: String) : Action
    data object Home : Action
    data object Back : Action
    data object Recents : Action
    data object Notifications : Action
    data object ReadNotifications : Action
    data class OpenNotification(val query: String) : Action
    data class DismissNotification(val query: String) : Action
    data object NotificationAccessSettings : Action
    data object QuickSettings : Action
    data object LockScreen : Action
    data object PowerDialog : Action
    data object SystemScreenshot : Action
    data object InternetSettings : Action
    data object BluetoothSettings : Action
    data object DisplaySettings : Action
    data object SoundSettings : Action
    data class Tap(val x: Float, val y: Float) : Action
    data class Swipe(val fromX: Float, val fromY: Float, val toX: Float, val toY: Float, val durationMs: Long = 450) : Action
    data class ClickText(val text: String) : Action
    data class ClickViewId(val viewId: String) : Action
    data class TypeText(val text: String) : Action
    data class TypeViewId(val viewId: String, val text: String) : Action
    data object ScrollForward : Action
    data object ScrollBackward : Action
    data object ReadClipboard : Action
    data class SetClipboard(val text: String) : Action
    data class SetVolume(val percent: Int) : Action
    data class SetFlashlight(val enabled: Boolean) : Action
    data class SetAlarm(val hour: Int, val minute: Int, val message: String) : Action
    data class SetTimer(val seconds: Int, val message: String) : Action
    data object ShowAlarms : Action
    data object ShowTimers : Action
    data object OpenCalendar : Action
    data class CreateCalendarEvent(
        val title: String,
        val startLocal: String,
        val durationMinutes: Int,
        val location: String,
        val description: String
    ) : Action
    data class MediaPlayApp(val appName: String) : Action
    data object MediaPlayPause : Action
    data object MediaNext : Action
    data object MediaPrevious : Action
    data class ComposeSmsContact(val name: String, val text: String) : Action
    data class ComposeSmsNumber(val number: String, val text: String) : Action
    data class CallContact(val name: String) : Action
    data class CallNumber(val number: String) : Action
}

/** No silent removal of letters, USSD or a second '+' from a recipient. */
object ActionCanonicalization {
    fun number(raw: String): String {
        require(raw.all { it in '0'..'9' || it in "+ -()." }) { "OPERATION_INVALID_RECIPIENT" }
        val value = raw.filter { it in '0'..'9' || it == '+' }
        require(Regex("\\+?[0-9]{3,15}").matches(value)) { "OPERATION_INVALID_RECIPIENT" }
        return value
    }
}

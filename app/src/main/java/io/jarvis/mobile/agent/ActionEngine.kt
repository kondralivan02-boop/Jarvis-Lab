package io.jarvis.mobile.agent

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ComponentName
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.HandlerThread
import android.media.AudioManager
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.media.MediaMetadata
import android.os.Build
import android.net.Uri
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.Settings
import io.jarvis.mobile.accessibility.JarvisAccessibilityService
import io.jarvis.mobile.contacts.ContactResolver
import io.jarvis.mobile.notifications.JarvisNotificationListenerService
import io.jarvis.mobile.vision.ScreenCaptureService
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ActionEngine(private val context: Context) {

    private val labSecurityEnabled = io.jarvis.mobile.BuildConfig.APPLICATION_ID.endsWith(".lab")
    private val contactResolver by lazy { ContactResolver(context) }

    fun execute(action: Action, cameraCaptureConfirmed: Boolean = false,
                confirmationTicket: ConfirmationTicketGate.Ticket? = null,
                expectedEpoch: Long = AgentCommandCancellation.snapshot()): Result<String> {
        if (!labSecurityEnabled) return dispatch(action, cameraCaptureConfirmed)
        return runCatching { canonicalAction(action) }.fold(
            onSuccess = { canonical -> AndroidOperationAuthority.execute(context,canonical,confirmationTicket,expectedEpoch) {
                approvedPhoto -> dispatch(canonical,approvedPhoto)
            } }, onFailure = { Result.failure(it) })
    }

    /** Caller-supplied booleans cannot reach this native executor in Lab. */
    private fun dispatch(action: Action, cameraCaptureConfirmed: Boolean): Result<String> {
        val presentationEpoch = AgentCommandCancellation.snapshot()
        return runCatching {
        AndroidOperationAuthority.requireNativeDispatch(context,action)
        // Spoken commands or generic confirmations never authorize protected UI.
        if (labSecurityEnabled && SensitiveUiActionPolicy.isUiAutomation(action) &&
            JarvisAccessibilityService.instance?.isSensitiveWindowActive() != false) {
            throw SecurityException("Sensitive Android screen requires manual user control")
        }
        // Observe again at dispatch time: the UI may have changed since planning.
        if (!ActionSafetyPolicy.canDispatch(action, actionTargetDescriptor(action), cameraCaptureConfirmed)) {
            throw SecurityException("Camera shutter requires separate confirmation")
        }
        io.jarvis.mobile.ui.RuntimePresentation.executing(io.jarvis.mobile.ui.ActionLabel.describe(action), presentationEpoch)
        when (action) {
            is Action.OpenApp -> openApp(action.appName)
            Action.Home -> requireService().global(AccessibilityService.GLOBAL_ACTION_HOME)
                .requireSuccess("Home")
            Action.Back -> requireService().global(AccessibilityService.GLOBAL_ACTION_BACK)
                .requireSuccess("Back")
            Action.Recents -> requireService().global(AccessibilityService.GLOBAL_ACTION_RECENTS)
                .requireSuccess("Recents")
            Action.Notifications -> requireService().global(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
                .requireSuccess("Notifications")
            Action.ReadNotifications -> readNotifications()
            is Action.OpenNotification -> openNotification(action.query)
            is Action.DismissNotification -> dismissNotification(action.query)
            Action.NotificationAccessSettings -> openNotificationAccessSettings()
            Action.QuickSettings -> requireService().global(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)
                .requireSuccess("Quick settings")
            Action.LockScreen -> globalApi28(
                AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN,
                "Lock screen"
            )
            Action.PowerDialog -> requireService()
                .global(AccessibilityService.GLOBAL_ACTION_POWER_DIALOG)
                .requireSuccess("Power dialog")
            Action.SystemScreenshot -> globalApi28(
                AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT,
                "System screenshot"
            )
            Action.InternetSettings -> openInternetSettings()
            Action.BluetoothSettings -> openSystemSettings(Settings.ACTION_BLUETOOTH_SETTINGS, "Bluetooth settings")
            Action.DisplaySettings -> openSystemSettings(Settings.ACTION_DISPLAY_SETTINGS, "Display settings")
            Action.SoundSettings -> openSystemSettings(Settings.ACTION_SOUND_SETTINGS, "Sound settings")
            is Action.Tap -> tapWithContext(action, cameraCaptureConfirmed)
            is Action.Swipe -> requireService().swipe(
                action.fromX,
                action.fromY,
                action.toX,
                action.toY,
                action.durationMs
            ).requireSuccess("Swipe")
            is Action.ClickText -> requireService().clickText(action.text, cameraCaptureConfirmed).requireSuccess("Click text")
            is Action.ClickViewId -> requireService().clickViewId(action.viewId, cameraCaptureConfirmed).requireSuccess("Click view id")
            is Action.TypeText -> requireService().typeText(action.text).requireSuccess("Type text")
            is Action.TypeViewId -> requireService().typeTextByViewId(action.viewId, action.text).requireSuccess("Type view id")
            Action.ScrollForward -> requireService().scrollForward().requireSuccess("Scroll forward")
            Action.ScrollBackward -> requireService().scrollBackward().requireSuccess("Scroll backward")
            Action.ReadClipboard -> readClipboard()
            is Action.SetClipboard -> setClipboard(action.text)
            is Action.SetVolume -> setVolume(action.percent)
            is Action.SetFlashlight -> setFlashlight(action.enabled)
            is Action.SetAlarm -> setAlarm(action.hour, action.minute, action.message)
            is Action.SetTimer -> setTimer(action.seconds, action.message)
            Action.ShowAlarms -> showAlarmClock(AlarmClock.ACTION_SHOW_ALARMS, "alarms")
            Action.ShowTimers -> showAlarmClock(AlarmClock.ACTION_SHOW_TIMERS, "timers")
            Action.OpenCalendar -> openCalendar()
            is Action.CreateCalendarEvent -> createCalendarEvent(action)
            is Action.MediaPlayApp -> playMediaApp(action.appName)
            Action.MediaPlayPause -> mediaPlayPause()
            Action.MediaNext -> mediaSkip(next = true)
            Action.MediaPrevious -> mediaSkip(next = false)
            is Action.ComposeSmsContact -> composeSmsContact(action.name, action.text)
            is Action.ComposeSmsNumber -> composeSmsNumber(action.number, action.text)
            is Action.CallContact -> callContact(action.name)
            is Action.CallNumber -> callNumber(action.number)
        }
    }.also { execution ->
        io.jarvis.mobile.ui.RuntimePresentation.actionReturned(
            io.jarvis.mobile.diagnostics.LocalActionEvidence.classify(action, execution), presentationEpoch)
        }
    }

    fun screenSummary(): String =
        JarvisAccessibilityService.instance?.screenSummary().orEmpty()

    fun shouldUseVision(
        screenSummary: String,
        previousResult: String?
    ): Boolean {
        if ((labSecurityEnabled && JarvisAccessibilityService.instance?.isSensitiveWindowActive() != false) ||
            ScreenCaptureService.instance == null) {
            return false
        }

        val usefulLines = screenSummary
            .lineSequence()
            .count { it.isNotBlank() }

        return usefulLines < 4 ||
            previousResult?.startsWith("ERROR:") == true
    }

    fun captureVisionFrame(): String? =
        if (labSecurityEnabled && JarvisAccessibilityService.instance?.isSensitiveWindowActive() != false) null
        else ScreenCaptureService.instance?.captureJpegBase64()

    fun preflightConfirmation(action: Action): Result<String?> =
        runCatching {
            when (action) {
                is Action.DismissNotification -> {
                    val listener =
                        JarvisNotificationListenerService.instance
                            ?: error(
                                "Notification access is not enabled"
                            )
                    listener.validateDismissTarget(
                        action.query
                    )
                }

                else -> null
            }
        }

    fun isCameraCaptureAction(action: Action): Boolean {
        val target = actionTargetDescriptor(action)
        return ActionSafetyPolicy.isCameraCaptureAction(
            action = action,
            targetDescriptor = target
        )
    }

    fun confirmationText(
        action: Action,
        cameraCaptureAuthorized: Boolean = false
    ): String? {
        val target = actionTargetDescriptor(action)

        if (labSecurityEnabled) return AndroidOperationAuthority.confirmationText(action,target)

        return ActionSafetyPolicy.confirmationText(
            action = action,
            targetDescriptor = target,
            cameraCaptureAuthorized = cameraCaptureAuthorized
        )
    }

    fun canonicalAction(action: Action): Action = if (!labSecurityEnabled) action else when(action) {
        is Action.OpenApp -> if(action.appName.trim().equals("Настройки",true)) action else Action.OpenApp(resolvePackage(action.appName))
        is Action.MediaPlayApp -> Action.MediaPlayApp(resolvePackage(action.appName))
        is Action.CallContact -> Action.CallNumber(ActionCanonicalization.number(contactResolver.resolveUniquePhone(action.name).number))
        is Action.ComposeSmsContact -> Action.ComposeSmsNumber(ActionCanonicalization.number(contactResolver.resolveUniquePhone(action.name).number),action.text.take(4_000))
        is Action.CallNumber -> action.copy(number=ActionCanonicalization.number(action.number))
        is Action.ComposeSmsNumber -> action.copy(number=ActionCanonicalization.number(action.number),text=action.text.take(4_000))
        else -> action
    }

    fun operationBinding(action: Action): OperationBinding? =
        if (labSecurityEnabled) AndroidOperationAuthority.snapshot(context,action) else null

    private fun resolvePackage(name: String): String {
        val pm = context.packageManager
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),0)
        val exact = apps.filter { it.activityInfo.packageName == name || it.loadLabel(pm).toString().equals(name,true) }
        val matches = (if(exact.isNotEmpty()) exact else apps.filter { appNameMatches(it.loadLabel(pm).toString(),name) })
            .map { it.activityInfo.packageName }.distinct()
        require(matches.size == 1) { "OPERATION_APP_AMBIGUOUS_OR_MISSING" }
        return matches.single()
    }

    private fun actionTargetDescriptor(action: Action): String =
        when (action) {
            is Action.Tap ->
                JarvisAccessibilityService.instance
                    ?.describeNodeAt(action.x, action.y)
                    .orEmpty()

            is Action.ClickText ->
                buildString {
                    append(action.text)
                    JarvisAccessibilityService.instance
                        ?.describeText(action.text)
                        ?.takeIf { it.isNotBlank() }
                        ?.let {
                            append(" | ")
                            append(it)
                        }
                }

            is Action.ClickViewId ->
                buildString {
                    append(action.viewId)
                    JarvisAccessibilityService.instance
                        ?.describeViewId(action.viewId)
                        ?.takeIf { it.isNotBlank() }
                        ?.let {
                            append(" | ")
                            append(it)
                        }
                }

            else -> ""
        }

    private fun tapWithContext(action: Action.Tap, cameraCaptureConfirmed: Boolean): String {
        val service = requireService()
        val target =
            service
                .describeNodeAt(action.x, action.y)
                .trim()

        // Re-evaluate the actual target immediately before issuing the gesture.
        // The screen may change between execute() preflight and this second
        // accessibility observation. Neither check makes Android UI atomic.
        if (!ActionSafetyPolicy.canDispatchObservedTap(action, target, cameraCaptureConfirmed)) {
            throw SecurityException("Coordinate tap target is unknown or camera shutter requires confirmation")
        }

        service
            .tap(action.x, action.y)
            .requireSuccess("Tap")

        return "Tap OK | target=" + target.take(700)
    }

    private fun readNotifications(): String {
        val listener = JarvisNotificationListenerService.instance
            ?: error("Notification access is not enabled")
        return "ACTIVE_NOTIFICATIONS:\n" + listener.summary()
    }

    private fun openNotification(query: String): String {
        val listener = JarvisNotificationListenerService.instance
            ?: error("Notification access is not enabled")
        return listener.openMatching(query)
    }

    private fun dismissNotification(query: String): String {
        val listener = JarvisNotificationListenerService.instance
            ?: error("Notification access is not enabled")
        return listener.dismissMatching(query)
    }

    private fun globalApi28(
        action: Int,
        label: String
    ): String {
        require(Build.VERSION.SDK_INT >= 28) {
            "$label requires Android 9 or newer"
        }
        return requireService()
            .global(action)
            .requireSuccess(label)
    }

    private fun openInternetSettings(): String {
        val action = if (Build.VERSION.SDK_INT >= 29) {
            Settings.Panel.ACTION_INTERNET_CONNECTIVITY
        } else {
            Settings.ACTION_WIRELESS_SETTINGS
        }
        return openSystemSettings(action, "Internet settings")
    }

    private fun openSystemSettings(action: String, label: String): String {
        AndroidOperationAuthority.revalidateNative(context)
        context.startActivity(
            Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        return "Open request sent for $label"
    }

    private fun openNotificationAccessSettings(): String {
        AndroidOperationAuthority.revalidateNative(context)
        context.startActivity(
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        return "Open request sent for notification access settings"
    }

    private fun requireService(): JarvisAccessibilityService =
        JarvisAccessibilityService.instance
            ?: error("Accessibility service is not enabled")

    private fun openApp(name: String): String {
        // System Settings is not guaranteed to be discoverable via LAUNCHER labels.
        // Route only this exact, benign app target through Android's public settings intent.
        if (name.trim().equals("Настройки", ignoreCase = true)) {
            AndroidOperationAuthority.revalidateNative(context)
            context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return "Open request sent for Settings"
        }
        val pm = context.packageManager
        val apps = pm.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
            0
        )
        val match = apps.firstOrNull {
            if (labSecurityEnabled) it.activityInfo.packageName == name else appNameMatches(
                it.loadLabel(pm).toString(),
                name
            )
        } ?: error("App not found: $name")

        val launch = pm.getLaunchIntentForPackage(match.activityInfo.packageName)
            ?: error("Cannot launch: $name")
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        AndroidOperationAuthority.revalidateNative(context)
        context.startActivity(launch)
        return "App launch request sent for ${match.activityInfo.packageName} | label=${match.loadLabel(pm)}"
    }

    private fun appNameMatches(
        label: String,
        query: String
    ): Boolean {
        if (labSecurityEnabled && CameraAppNamePolicy.matches(label, query)) return true
        if (label.contains(query, ignoreCase = true)) {
            return true
        }

        val compactLabel = label
            .lowercase()
            .filter { it.isLetterOrDigit() }
        val compactQuery = query
            .lowercase()
            .filter { it.isLetterOrDigit() }

        return compactQuery.isNotBlank() &&
            compactLabel.contains(compactQuery)
    }

    private fun openCalendar(): String {
        val uri = CalendarContract.CONTENT_URI.buildUpon()
            .appendPath("time")
            .appendPath(System.currentTimeMillis().toString())
            .build()
        AndroidOperationAuthority.revalidateNative(context)
        context.startActivity(
            Intent(Intent.ACTION_VIEW, uri)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        return "Open request sent for calendar"
    }

    private fun createCalendarEvent(action: Action.CreateCalendarEvent): String {
        val start = LocalDateTime.parse(
            action.startLocal,
            DateTimeFormatter.ISO_LOCAL_DATE_TIME
        )
        val startMs = start
            .atZone(ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()
        val duration = action.durationMinutes.coerceIn(1, 10_080)
        val endMs = start
            .plusMinutes(duration.toLong())
            .atZone(ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()

        val intent = Intent(Intent.ACTION_INSERT)
            .setData(CalendarContract.Events.CONTENT_URI)
            .putExtra(CalendarContract.Events.TITLE, action.title.take(160))
            .putExtra(CalendarContract.Events.EVENT_LOCATION, action.location.take(240))
            .putExtra(CalendarContract.Events.DESCRIPTION, action.description.take(500))
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startMs)
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endMs)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        AndroidOperationAuthority.revalidateNative(context)
        context.startActivity(intent)
        return "Calendar event editor request sent for " + action.title
    }

    private fun setAlarm(hour: Int, minute: Int, message: String): String {
        require(hour in 0..23) { "Alarm hour must be 0..23" }
        require(minute in 0..59) { "Alarm minute must be 0..59" }
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(AlarmClock.EXTRA_MESSAGE, message.take(120))
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        require(intent.resolveActivity(context.packageManager) != null) {
            "No alarm app can handle ACTION_SET_ALARM"
        }
        AndroidOperationAuthority.revalidateNative(context)
        context.startActivity(intent)
        return String.format("Alarm setup request sent for %02d:%02d", hour, minute)
    }

    private fun setTimer(seconds: Int, message: String): String {
        require(seconds in 1..86_400) { "Timer length must be 1..86400 seconds" }
        val intent = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            .putExtra(AlarmClock.EXTRA_MESSAGE, message.take(120))
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        require(intent.resolveActivity(context.packageManager) != null) {
            "No alarm app can handle ACTION_SET_TIMER"
        }
        AndroidOperationAuthority.revalidateNative(context)
        context.startActivity(intent)
        return "Timer start request sent for $seconds seconds"
    }

    private fun showAlarmClock(action: String, label: String): String {
        AndroidOperationAuthority.revalidateNative(context)
        context.startActivity(
            Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        return "Open request sent for $label"
    }

    private fun readClipboard(): String {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = clipboard.primaryClip ?: return "CLIPBOARD_EMPTY"
        if (clip.itemCount == 0) return "CLIPBOARD_EMPTY"
        val text = clip.getItemAt(0).coerceToText(context)?.toString().orEmpty()
        return "CLIPBOARD:" + text.take(4_000)
    }

    private fun setClipboard(text: String): String {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        AndroidOperationAuthority.revalidateNative(context)
        clipboard.setPrimaryClip(ClipData.newPlainText("Jarvis Mobile", text.take(20_000)))
        return "Clipboard updated"
    }

    private fun setFlashlight(enabled: Boolean): String {
        val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val cameraId = cameraManager.cameraIdList.firstOrNull { id ->
            val chars = cameraManager.getCameraCharacteristics(id)
            chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: error("No flashlight-capable camera found")

        val callbackThread = HandlerThread("JarvisTorchVerify").apply { start() }
        val observed = CountDownLatch(1)
        val callback = object : CameraManager.TorchCallback() {
            override fun onTorchModeChanged(id: String, torchEnabled: Boolean) {
                if (id == cameraId && torchEnabled == enabled) observed.countDown()
            }
        }
        try {
            cameraManager.registerTorchCallback(callback, Handler(callbackThread.looper))
            AndroidOperationAuthority.revalidateNative(context)
            cameraManager.setTorchMode(cameraId, enabled)
            check(observed.await(TORCH_VERIFY_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                "Flashlight change was not confirmed (enabled=$enabled)"
            }
        } finally {
            runCatching { cameraManager.unregisterTorchCallback(callback) }
            callbackThread.quitSafely()
        }
        return if (enabled) "Flashlight on confirmed" else "Flashlight off confirmed"
    }

    private fun setVolume(percent: Int): String {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val clamped = percent.coerceIn(0, 100)
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val target = ((max * clamped) / 100.0).toInt().coerceIn(0, max)
        AndroidOperationAuthority.revalidateNative(context)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
        val actual = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        if (actual != target) {
            error("Media volume change was not confirmed (target=$target actual=$actual)")
        }
        val actualPercent =
            if (max == 0) 0
            else ((actual * 100.0) / max).toInt()
        return "Media volume ${actualPercent}% confirmed"
    }

    private fun playMediaApp(name: String): String {
        val pm = context.packageManager
        val apps = pm.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
            0
        )
        val match = apps.firstOrNull {
            if (labSecurityEnabled) it.activityInfo.packageName == name else appNameMatches(
                it.loadLabel(pm).toString(),
                name
            )
        } ?: error("App not found: $name")

        val packageName = match.activityInfo.packageName
        val appLabel = match.loadLabel(pm).toString()
        val sessionManager =
            context.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
        val listenerComponent =
            ComponentName(context, JarvisNotificationListenerService::class.java)

        fun controller() =
            sessionManager
                .getActiveSessions(listenerComponent)
                .firstOrNull { it.packageName == packageName }

        var mediaController = runCatching { controller() }
            .getOrElse {
                error("Notification access is required for targeted media control")
            }

        if (mediaController == null) {
            val launch = pm.getLaunchIntentForPackage(packageName)
                ?: error("Cannot launch: $name")
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            AndroidOperationAuthority.revalidateNative(context)
            context.startActivity(launch)

            val deadline = System.currentTimeMillis() + MEDIA_SESSION_START_TIMEOUT_MS
            while (
                mediaController == null &&
                System.currentTimeMillis() < deadline
            ) {
                Thread.sleep(MEDIA_SESSION_POLL_MS)
                mediaController = runCatching { controller() }.getOrNull()
            }
        }

        val active = mediaController
            ?: error("Opened $appLabel but no media session became available")

        if (active.playbackState?.state == PlaybackState.STATE_PLAYING) {
            return "Media already playing in $appLabel"
        }

        AndroidOperationAuthority.revalidateNative(context)
        active.transportControls.play()

        val deadline = System.currentTimeMillis() + MEDIA_PLAY_VERIFY_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(MEDIA_SESSION_POLL_MS)
            val state = runCatching { controller()?.playbackState?.state }.getOrNull()
            if (state == PlaybackState.STATE_PLAYING) {
                return "Media playing in $appLabel"
            }
        }

        error("Playback was not confirmed in $appLabel")
    }

    private fun mediaPlayPause(): String {
        val sessionManager =
            context.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
        val listenerComponent =
            ComponentName(context, JarvisNotificationListenerService::class.java)

        fun activeControllers() =
            runCatching {
                sessionManager.getActiveSessions(listenerComponent)
            }.getOrElse {
                error("Notification access is required for verified media control")
            }

        val before = activeControllers()
        val beforePlaying = before.firstOrNull {
            it.playbackState?.state == PlaybackState.STATE_PLAYING
        }
        val target = beforePlaying ?: before.firstOrNull()
            ?: error("No active media session available")

        val packageName = target.packageName
        val beforeState = target.playbackState?.state
        if (beforePlaying != null) {
            AndroidOperationAuthority.revalidateNative(context)
            target.transportControls.pause()
        } else {
            AndroidOperationAuthority.revalidateNative(context)
            target.transportControls.play()
        }

        val expectedState =
            if (beforePlaying != null) PlaybackState.STATE_PAUSED
            else PlaybackState.STATE_PLAYING
        val deadline =
            System.currentTimeMillis() +
                MEDIA_PLAY_VERIFY_TIMEOUT_MS

        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(MEDIA_SESSION_POLL_MS)
            val state =
                activeControllers()
                    .firstOrNull {
                        it.packageName == packageName
                    }
                    ?.playbackState
                    ?.state
            if (state == expectedState) {
                return if (expectedState == PlaybackState.STATE_PLAYING) {
                    "Media playback confirmed in $packageName"
                } else {
                    "Media pause confirmed in $packageName"
                }
            }
        }

        error(
            "Media play/pause was not confirmed in $packageName " +
                "(before=$beforeState expected=$expectedState)"
        )
    }

    private fun mediaSkip(next: Boolean): String {
        val sessionManager = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
        val listenerComponent = ComponentName(context, JarvisNotificationListenerService::class.java)
        fun controllers() = runCatching { sessionManager.getActiveSessions(listenerComponent) }
            .getOrElse { error("Notification access is required for verified media control") }
        val all = controllers()
        val target = all.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: all.firstOrNull() ?: error("No active media session available")
        val packageName = target.packageName
        val beforeId = target.metadata?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID)
        val beforeTitle = target.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
        val beforePosition = target.playbackState?.position ?: -1L
        AndroidOperationAuthority.revalidateNative(context)
        if (next) target.transportControls.skipToNext() else target.transportControls.skipToPrevious()
        val deadline = System.currentTimeMillis() + MEDIA_SKIP_VERIFY_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(MEDIA_SESSION_POLL_MS)
            val current = controllers().firstOrNull { it.packageName == packageName } ?: continue
            val currentId = current.metadata?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID)
            val currentTitle = current.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
            val currentPosition = current.playbackState?.position ?: -1L
            val metadataChanged = (beforeId != null && currentId != beforeId) ||
                (beforeTitle != null && currentTitle != beforeTitle)
            val positionReset = !next && beforePosition >= MEDIA_PREVIOUS_RESET_MIN_POSITION_MS &&
                currentPosition in 0 until beforePosition
            if (metadataChanged || positionReset) {
                return if (next) "Media next confirmed in $packageName"
                else "Media previous confirmed in $packageName"
            }
        }
        val direction = if (next) "next" else "previous"
        error("Media $direction was not confirmed in $packageName")
    }
    private fun composeSmsContact(name: String, text: String): String {
        val contact = contactResolver.resolveUniquePhone(name)
        val result = composeSmsNumber(contact.number, text)
        return result + " (" + contact.displayName + ")"
    }

    private fun composeSmsNumber(number: String, text: String): String {
        val cleaned = number.filter { it.isDigit() || it == '+' }
        require(cleaned.isNotBlank()) { "Phone number is empty" }

        val intent = Intent(
            Intent.ACTION_SENDTO,
            Uri.parse("smsto:$cleaned")
        )
            .putExtra("sms_body", text.take(4_000))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        require(intent.resolveActivity(context.packageManager) != null) {
            "No messaging app can handle ACTION_SENDTO"
        }
        AndroidOperationAuthority.pinRecipientIntent(intent)
        AndroidOperationAuthority.revalidateNative(context)
        context.startActivity(intent)
        return "SMS composer request sent for $cleaned"
    }

    private fun callContact(name: String): String {
        val contact = contactResolver.resolveUniquePhone(name)
        val result = callNumber(contact.number)
        return result + " (" + contact.displayName + ")"
    }

    private fun callNumber(number: String): String {
        val cleaned = number.filter { it.isDigit() || it == '+' }
        require(cleaned.isNotBlank()) { "Phone number is empty" }
        val intent = Intent(Intent.ACTION_CALL, Uri.parse("tel:$cleaned"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        require(intent.resolveActivity(context.packageManager) != null) {
            "No phone app can handle ACTION_CALL"
        }
        AndroidOperationAuthority.pinRecipientIntent(intent)
        AndroidOperationAuthority.revalidateNative(context)
        context.startActivity(intent)
        return "Call request sent to $cleaned"
    }

    private fun Boolean.requireSuccess(label: String): String {
        if (!this) error("$label action was rejected")
        return "$label OK"
    }
    companion object {
        private const val MEDIA_SESSION_START_TIMEOUT_MS = 2_500L
        private const val MEDIA_PLAY_VERIFY_TIMEOUT_MS = 1_500L
        private const val MEDIA_SESSION_POLL_MS = 120L
        private const val MEDIA_SKIP_VERIFY_TIMEOUT_MS = 1_800L
        private const val MEDIA_PREVIOUS_RESET_MIN_POSITION_MS = 3_000L
        private const val TORCH_VERIFY_TIMEOUT_MS = 1_500L
    }

}

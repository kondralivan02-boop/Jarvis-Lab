package io.jarvis.mobile.agent

import java.util.Locale

/** Narrow fail-closed interim policy, NOT biometric authorization. */
object SensitiveUiActionPolicy {
    private val protectedPackages = setOf("com.idamob.tinkoff.android")

    fun isSensitiveWindow(packageName: String?, hasPasswordInput: Boolean): Boolean =
        hasPasswordInput || packageName?.lowercase(Locale.ROOT) in protectedPackages

    fun isUiAutomation(action: Action): Boolean = when (action) {
        is Action.Tap, is Action.Swipe, is Action.ClickText, is Action.ClickViewId,
        is Action.TypeText, is Action.TypeViewId,
        Action.ScrollForward, Action.ScrollBackward,
        Action.ReadClipboard, is Action.SetClipboard, Action.SystemScreenshot -> true
        else -> false
    }

    fun blocks(action: Action, packageName: String?, hasPasswordInput: Boolean): Boolean =
        isSensitiveWindow(packageName, hasPasswordInput) && isUiAutomation(action)
}

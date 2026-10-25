package io.jarvis.mobile.accessibility

/**
 * Lab-only safety indicator, never a permission or proof of action completion.
 * It cannot visualize activity when Accessibility is disconnected or Android is locked.
 */
object JarvisOutsideActionIndicatorPolicy {
    enum class Activity { NONE, PLANNING, DISPATCHING }

    fun shouldShow(
        isLab: Boolean,
        accessibilityConnected: Boolean,
        screenInteractive: Boolean,
        deviceUnlocked: Boolean,
        foregroundPackage: String?,
        ownPackage: String,
        activity: Activity
    ): Boolean =
        isLab && accessibilityConnected && screenInteractive && deviceUnlocked &&
            !foregroundPackage.isNullOrBlank() && foregroundPackage != ownPackage &&
            activity != Activity.NONE

    fun label(activity: Activity): String? = when (activity) {
        Activity.PLANNING -> "JARVIS · ОБРАБАТЫВАЕТ"
        Activity.DISPATCHING -> "JARVIS · ДЕЙСТВИЕ"
        Activity.NONE -> null
    }
}

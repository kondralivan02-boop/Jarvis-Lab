package io.jarvis.mobile.accessibility

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.view.accessibility.AccessibilityManager

/** Passive Android state snapshot; never writes settings or enables accessibility. */
object JarvisAccessibilityStatus {
    fun snapshot(context: Context): AccessibilityConnectionPolicy.State {
        val connected = JarvisAccessibilityService.instance != null
        if (connected) return AccessibilityConnectionPolicy.State.CONNECTED
        val manager = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
            ?: return AccessibilityConnectionPolicy.State.UNKNOWN
        val target = ComponentName(context, JarvisAccessibilityService::class.java).flattenToString()
        val enabled = runCatching {
            manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                .any { it.id == target }
        }.getOrNull()
        return AccessibilityConnectionPolicy.resolve(connected = false, enabled = enabled)
    }
}

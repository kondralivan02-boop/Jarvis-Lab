package io.jarvis.mobile.agent

import java.util.Locale

/** Only launcher-name equivalence; never authorizes launching or taking a photo. */
internal object CameraAppNamePolicy {
    fun matches(label: String, query: String): Boolean {
        val target = query.trim().lowercase(Locale.ROOT)
        val launcher = label.trim().lowercase(Locale.ROOT)
        return target in setOf("camera", "камера", "камеру") &&
            launcher in setOf("camera", "камера")
    }
}

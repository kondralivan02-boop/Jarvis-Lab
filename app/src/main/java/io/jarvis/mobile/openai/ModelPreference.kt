package io.jarvis.mobile.openai

import android.content.Context

class ModelPreference(context: Context) {
    private val prefs = context.getSharedPreferences("jarvis_model", Context.MODE_PRIVATE)

    fun get(): String? =
        prefs.getString(KEY_MODEL, null)?.takeIf { it.isNotBlank() }

    fun set(slug: String?) {
        prefs.edit().apply {
            if (slug.isNullOrBlank()) {
                remove(KEY_MODEL)
            } else {
                putString(KEY_MODEL, slug)
            }
        }.apply()
    }

    companion object {
        private const val KEY_MODEL = "selected_model_slug"
    }
}

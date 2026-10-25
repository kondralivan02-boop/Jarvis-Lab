package io.jarvis.mobile.voice

import android.content.Context
import io.jarvis.mobile.BuildConfig

/**
 * User-visible Lab voice preference. This value is only a wake-word label;
 * it does not authorize commands, grant permissions, or represent identity.
 */
object VoiceWakeNameStore {
    private const val PREFS = "voice_wake_name"
    private const val KEY = "chosen_name"

    private fun allowedInBuild(): Boolean =
        BuildConfig.APPLICATION_ID.endsWith(".lab")

    fun selectedName(context: Context): String? {
        if (!allowedInBuild()) return null
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, null) ?: return null
        return VoiceWakePhrase.validateCustomName(raw)
    }

    fun displayName(context: Context): String =
        selectedName(context) ?: VoiceWakePhrase.DEFAULT_NAME

    /** Commit before reporting success, so the UI does not confirm an unsaved choice. */
    fun save(context: Context, raw: String): Boolean {
        if (!allowedInBuild()) return false
        val valid = VoiceWakePhrase.validateCustomName(raw) ?: return false
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, valid).commit()
    }

    fun reset(context: Context): Boolean =
        allowedInBuild() && context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(KEY).commit()
}

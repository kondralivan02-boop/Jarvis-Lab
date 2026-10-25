package io.jarvis.mobile.agent.runtime

import android.content.Context

/**
 * Э3.1b-FIX — private read-only Android volume sampler.
 *
 * **Public API accepts only [Context].** The port owns the fixed AudioManager
 * implementation; this object cannot register a callback or supply volume numbers.
 * Foreign callers cannot pass an arbitrary reader through
 * [CognitiveShadowPort.RuntimePlatformVolumeBind.attach] (always FORBIDDEN).
 *
 * Binding does **not** open the trusted path ([factEligible] stays false).
 * No new Android permissions. Host tests compile against test-only Android fixtures;
 * those tests do not establish device behavior.
 * Not wired into ActionEngine / OwnerGate / NeuroVoice.
 *
 * The read thunk is invoked **outside** providerGate (see port sample path).
 */
object AndroidVolumeSampler {
    @Volatile private var appContext: Context? = null

    fun bind(context: Context): String {
        val app = context.applicationContext
        val result = CognitiveShadowPort.bindAndroidVolume(context)
        if (result == "PLATFORM_VOLUME_BOUND_TRUST_CLOSED") appContext = app
        return result
    }

    fun unbind(): String {
        appContext = null
        return CognitiveShadowPort.RuntimePlatformVolumeBind.detach()
    }

    fun isBound(): Boolean = appContext != null
}

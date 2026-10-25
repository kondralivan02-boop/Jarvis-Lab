package io.jarvis.mobile.hearing

import android.content.Context
import io.jarvis.mobile.BuildConfig

/** Only the Lab package can construct the optional native speech backend. */
object LabHearingBackendFactory {
    fun create(context: Context): HearingBackend {
        check(BuildConfig.APPLICATION_ID.endsWith(".lab")) { "HEARING_LAB_ONLY" }
        return Class.forName("io.jarvis.mobile.hearing.LabHearingBackend")
            .getConstructor(Context::class.java)
            .newInstance(context.applicationContext) as HearingBackend
    }
}

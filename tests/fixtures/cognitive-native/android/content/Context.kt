package android.content

import android.app.KeyguardManager
import android.hardware.camera2.CameraManager
import android.media.AudioManager

open class Context(
    var audio: AudioManager?,
    var camera: CameraManager? = null,
    var keyguard: KeyguardManager? = null,
    open var packageName: String = "io.jarvis.mobile.lab"
) {
    open val applicationContext: Context get() = this
    companion object {
        const val AUDIO_SERVICE = "audio"
        const val CAMERA_SERVICE = "camera"
        const val KEYGUARD_SERVICE = "keyguard"
    }
    open fun getSystemService(name: String): Any? = when (name) {
        AUDIO_SERVICE -> audio
        CAMERA_SERVICE -> camera
        KEYGUARD_SERVICE -> keyguard
        else -> null
    }
}

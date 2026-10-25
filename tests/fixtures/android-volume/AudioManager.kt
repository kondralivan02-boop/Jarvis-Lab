package android.media

// Host-only API fixture. Production always reads through the fixed implementation.
open class AudioManager {
    open fun getStreamVolume(stream: Int): Int = 6
    open fun getStreamMaxVolume(stream: Int): Int = 15
    companion object { const val STREAM_MUSIC = 3 }
}

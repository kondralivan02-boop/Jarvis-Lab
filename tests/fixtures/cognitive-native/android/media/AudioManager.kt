package android.media

open class AudioManager(var index: Int = 4, var maximum: Int = 10) {
    companion object { const val STREAM_MUSIC = 3 }
    var reads = 0
    var onRead: ((Int) -> Unit)? = null
    var maxReads = 0
    var onMaxRead: ((Int) -> Unit)? = null
    open fun getStreamVolume(stream: Int): Int {
        check(stream == STREAM_MUSIC)
        reads++
        onRead?.invoke(reads)
        return index
    }
    open fun getStreamMaxVolume(stream: Int): Int {
        check(stream == STREAM_MUSIC)
        maxReads++
        onMaxRead?.invoke(maxReads)
        return maximum
    }
}

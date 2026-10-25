package android.os
class Looper {
    companion object {
        private val main = Looper()
        @JvmStatic fun getMainLooper(): Looper = main
        @JvmStatic fun myLooper(): Looper? = null
    }
}
class Handler(val looper: Looper)
class HandlerThread(val label: String) {
    val looper: Looper = Looper()
    var closed = false
    fun start() = Unit
    fun quitSafely(): Boolean { closed = true; return true }
}

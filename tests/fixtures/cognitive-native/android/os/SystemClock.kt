package android.os
object SystemClock {
    var clockMs: Long = 1000
    @JvmStatic fun elapsedRealtime(): Long = clockMs
}

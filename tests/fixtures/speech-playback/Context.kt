package android.content

open class Context {
    val applicationContext: Context get() = this
    var packageName = "io.jarvis.mobile.lab"
    var muted = false
    val audio = android.media.AudioManager()
    @Suppress("UNCHECKED_CAST") fun <T> getSystemService(type: Class<T>): T = audio as T
    fun getSharedPreferences(name: String, mode: Int) = Preferences(this)
    class Preferences(private val context: Context) { fun getBoolean(key: String, default: Boolean) = context.muted }
    companion object { const val MODE_PRIVATE = 0 }
}

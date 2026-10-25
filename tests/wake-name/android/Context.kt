package android.content

/** Host-only minimal SharedPreferences fixture, not an Android runtime. */
open class Context(val disk: MutableMap<String, String> = mutableMapOf()) {
    companion object { const val MODE_PRIVATE = 0 }
    var reads = 0
    var commitSucceeds = true
    fun getSharedPreferences(name: String, mode: Int): Preferences {
        check(name == "voice_wake_name" && mode == MODE_PRIVATE)
        reads++
        return Preferences(this)
    }
}
class Preferences(private val context: Context) {
    fun getString(key: String, default: String?): String? = context.disk[key] ?: default
    fun edit() = Editor(context)
}
class Editor(private val context: Context) {
    private var key: String? = null
    private var value: String? = null
    fun putString(key: String, value: String): Editor { this.key = key; this.value = value; return this }
    fun remove(key: String): Editor { this.key = key; this.value = null; return this }
    fun commit(): Boolean {
        if (!context.commitSucceeds) return false
        val k = checkNotNull(key)
        if (value == null) context.disk.remove(k) else context.disk[k] = checkNotNull(value)
        return true
    }
}

package android.os

class Looper { companion object { private val main = Looper(); fun getMainLooper() = main; fun myLooper() = main } }
class Handler(val looper: Looper) {
    companion object { lateinit var latest: Handler }
    init { latest = this }
    private val jobs = java.util.concurrent.ConcurrentLinkedQueue<Runnable>()
    private val delayed = ArrayList<Runnable>()
    fun post(job: Runnable): Boolean { jobs.add(job); return true }
    fun postDelayed(job: Runnable, delay: Long): Boolean { delayed.add(job); return true }
    fun removeCallbacks(job: Runnable) { delayed.remove(job) }
    fun drain() { var count = 0; while (true) { val j = jobs.poll() ?: return; check(++count < 100); j.run() } }
    fun fireTimeouts() { val copy = delayed.toList(); delayed.clear(); copy.forEach { it.run() }; drain() }
}

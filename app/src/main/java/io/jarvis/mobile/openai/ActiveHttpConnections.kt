package io.jarvis.mobile.openai

import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.util.concurrent.ConcurrentHashMap

/** Tracks only the connections owned by one OpenAI client or auth manager. */
internal class ActiveHttpConnections {
    private val active = ConcurrentHashMap<Thread, HttpURLConnection>()

    fun register(conn: HttpURLConnection): Thread {
        val worker = Thread.currentThread()
        active[worker] = conn
        if (worker.isInterrupted) {
            close(worker, conn)
            throw InterruptedIOException("OpenAI request cancelled")
        }
        return worker
    }

    fun cancel(worker: Thread) {
        worker.interrupt()
        active[worker]?.disconnect()
    }

    fun close(worker: Thread, conn: HttpURLConnection) {
        active.remove(worker, conn)
        conn.disconnect()
    }
}

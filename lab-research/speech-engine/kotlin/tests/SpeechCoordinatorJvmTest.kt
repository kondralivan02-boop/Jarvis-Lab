package io.jarvis.mobile.lab.speech

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import io.jarvis.mobile.lab.speech.SpeechCoordinator.State
import io.jarvis.mobile.lab.speech.SpeechCoordinator.Failure

private class AudioProbe {
    var owner: String? = null
    @Synchronized fun take(value: String) { check(owner == null) { "audio overlap" }; owner = value }
    @Synchronized fun release(value: String) { check(owner == value); owner = null }
}

private class FakeTask<T>(private val audio: AudioProbe?, private val owner: String?) : SpeechTask<T> {
    var callback: ((Result<T>) -> Unit)? = null
    var cancelled = false
    var running = false
    var autoRelease = true
    var throwStart = false
    var throwCancel = false
    var duringCancel: (() -> Unit)? = null
    var synchronous: Result<T>? = null
    var beforeStart: (() -> Unit)? = null
    var releases = 0
    private val acknowledgements = mutableListOf<() -> Unit>()

    override fun start(complete: (Result<T>) -> Unit) {
        beforeStart?.invoke()
        if (cancelled) return
        callback = complete
        check(!running)
        audio?.take(checkNotNull(owner))
        running = true
        if (throwStart) error("start")
        synchronous?.let(complete)
    }
    override fun cancel(released: () -> Unit) {
        cancelled = true
        if (throwCancel) error("cancel")
        acknowledgements += released
        duringCancel?.invoke()
        if (autoRelease) release()
    }
    fun release() {
        if (running) { audio?.release(checkNotNull(owner)); running = false; releases++ }
        val callbacks = acknowledgements.toList()
        acknowledgements.clear()
        callbacks.forEach { it() }
    }
    fun emit(value: T) { checkNotNull(callback)(Result.success(value)) }
    fun fail() { checkNotNull(callback)(Result.failure(IllegalStateException("fake failure"))) }
}

private class Fixture(val gate: SpeechAudioGate = SpeechAudioGate(), enabled: Boolean = true) : AutoCloseable {
    val audio = AudioProbe()
    val asrTasks = mutableListOf<FakeTask<String>>()
    val responseTasks = mutableListOf<FakeTask<String>>()
    val ttsTasks = mutableListOf<FakeTask<Unit>>()
    val transcripts = mutableListOf<String>()
    val spoken = mutableListOf<String>()
    val closes = IntArray(3)
    var configureAsr: (FakeTask<String>) -> Unit = {}
    var configureResponse: (FakeTask<String>) -> Unit = {}
    var configureTts: (FakeTask<Unit>) -> Unit = {}
    var beforeCreate: (() -> Unit)? = null
    var createFails = false
    var closeFails = false
    val engine = SpeechCoordinator(
        object : SpeechAsr {
            override fun create(): SpeechTask<String> {
                beforeCreate?.invoke()
                if (createFails) error("create")
                return FakeTask<String>(audio, "microphone").also { configureAsr(it); asrTasks += it }
            }
            override fun close() { closes[0]++; if (closeFails) error("close") }
        },
        object : SpeechResponder {
            override fun create(transcript: String): SpeechTask<String> {
                transcripts += transcript
                return FakeTask<String>(null, null).also { configureResponse(it); responseTasks += it }
            }
            override fun close() { closes[1]++ }
        },
        object : SpeechTts {
            override fun create(text: String): SpeechTask<Unit> {
                spoken += text
                return FakeTask<Unit>(audio, "speaker").also { configureTts(it); ttsTasks += it }
            }
            override fun close() { closes[2]++ }
        }, enabled, gate,
    )
    fun state(expected: State) { check(engine.snapshot().state == expected) { "expected $expected, got ${engine.snapshot()}" } }
    fun start() { check(engine.start()); state(State.LISTENING) }
    fun processing() { start(); asrTasks.last().emit("request"); state(State.PROCESSING) }
    fun speaking() { processing(); responseTasks.last().emit("answer"); state(State.SPEAKING) }
    override fun close() { engine.close() }
}

private var passed = 0
private fun scenario(name: String, body: () -> Unit) { body(); passed++; println("PASS $name") }
private fun await(latch: CountDownLatch) { check(latch.await(5, TimeUnit.SECONDS)) { "latch timeout" } }

fun main() {
    scenario("OFF by default") {
        Fixture(enabled = false).use { f -> check(!f.engine.start()); f.state(State.IDLE); check(f.asrTasks.isEmpty()) }
    }
    scenario("full cycle, half duplex, reuse") {
        Fixture().use { f ->
            f.start(); check(f.audio.owner == "microphone"); check(!f.engine.start())
            f.asrTasks.last().emit("request"); f.state(State.PROCESSING); check(f.audio.owner == null)
            f.responseTasks.last().emit("answer"); f.state(State.SPEAKING); check(f.audio.owner == "speaker")
            check(!f.engine.start()); check(f.transcripts == listOf("request")); check(f.spoken == listOf("answer"))
            f.ttsTasks.last().emit(Unit); f.state(State.IDLE); check(f.audio.owner == null)
            f.start(); f.engine.stop(); f.state(State.IDLE)
        }
    }
    for (stage in listOf(State.LISTENING, State.PROCESSING, State.SPEAKING)) {
        scenario("STOP $stage, late callbacks, restart") {
            Fixture().use { f ->
                when (stage) { State.LISTENING -> f.start(); State.PROCESSING -> f.processing(); else -> f.speaking() }
                f.engine.stop(); f.engine.stop(); f.state(State.IDLE); check(f.audio.owner == null)
                f.asrTasks.last().emit("obsolete")
                f.responseTasks.lastOrNull()?.emit("obsolete")
                f.ttsTasks.lastOrNull()?.emit(Unit)
                f.state(State.IDLE); check(f.transcripts.size == if (stage == State.LISTENING) 0 else 1)
                check(f.spoken.size == if (stage == State.SPEAKING) 1 else 0)
                f.start(); f.asrTasks.first().emit("old generation"); f.state(State.LISTENING)
            }
        }
    }
    scenario("release acknowledgement gates next phase and replacement instance") {
        Fixture().use { f ->
            f.configureAsr = { it.autoRelease = false }
            f.start(); val old = f.asrTasks.last(); old.emit("request")
            check(f.responseTasks.isEmpty()); check(f.audio.owner == "microphone")
            f.engine.stop(); f.state(State.STOPPING); check(!f.engine.start())
            Fixture(f.gate).use { other ->
                check(!other.engine.start()); old.release(); f.state(State.IDLE)
                check(f.responseTasks.isEmpty()); check(other.engine.start())
            }
        }
    }
    scenario("normal release waits before PROCESSING and SPEAKING") {
        Fixture().use { f ->
            f.configureAsr = { it.autoRelease = false }
            f.configureResponse = { it.autoRelease = false }
            f.start(); val asr = f.asrTasks.last(); asr.emit("request")
            check(f.responseTasks.isEmpty()); asr.release(); f.state(State.PROCESSING)
            val response = f.responseTasks.last(); response.emit("answer")
            check(f.ttsTasks.isEmpty()); response.release(); f.state(State.SPEAKING)
        }
    }
    scenario("close waits for release, closes once, old callbacks cannot affect new instance") {
        val f = Fixture()
        f.configureTts = { it.autoRelease = false }; f.speaking(); val task = f.ttsTasks.last()
        f.engine.close(); f.engine.close(); f.state(State.STOPPING); check(f.closes.all { it == 0 })
        check(!f.engine.start()); task.emit(Unit); task.release(); f.state(State.CLOSED)
        check(f.closes.all { it == 1 }); check(f.audio.owner == null)
        Fixture(f.gate).use { next ->
            next.start(); task.emit(Unit); f.asrTasks.first().emit("late"); next.state(State.LISTENING)
        }
    }
    for (stage in listOf(State.LISTENING, State.PROCESSING, State.SPEAKING)) {
        scenario("error $stage releases resources") {
            Fixture().use { f ->
                when (stage) {
                    State.LISTENING -> { f.start(); f.asrTasks.last().fail() }
                    State.PROCESSING -> { f.processing(); f.responseTasks.last().fail() }
                    else -> { f.speaking(); f.ttsTasks.last().fail() }
                }
                f.state(State.IDLE); check(f.audio.owner == null); check(f.engine.snapshot().failure != null)
                f.start()
            }
        }
    }
    scenario("empty transcript and response do not synthesize") {
        Fixture().use { f ->
            f.start(); f.asrTasks.last().emit("  "); f.state(State.IDLE)
            check(f.engine.snapshot().failure == Failure.EMPTY_ASR); check(f.transcripts.isEmpty())
            f.processing(); f.responseTasks.last().emit(" "); f.state(State.IDLE)
            check(f.engine.snapshot().failure == Failure.EMPTY_RESPONSE); check(f.spoken.isEmpty())
        }
    }
    scenario("duplicate and cancellation callbacks cannot duplicate work") {
        Fixture().use { f ->
            f.configureAsr = { task -> task.duringCancel = { task.emit("duplicate") } }
            f.processing(); f.asrTasks.first().emit("duplicate"); check(f.responseTasks.size == 1)
            f.responseTasks.last().emit("answer"); f.responseTasks.last().emit("duplicate")
            check(f.ttsTasks.size == 1); f.ttsTasks.last().emit(Unit); f.ttsTasks.last().emit(Unit); f.state(State.IDLE)
        }
    }
    scenario("synchronous callbacks complete full cycle") {
        Fixture().use { f ->
            f.configureAsr = { it.synchronous = Result.success("request") }
            f.configureResponse = { it.synchronous = Result.success("answer") }
            f.configureTts = { it.synchronous = Result.success(Unit) }
            check(f.engine.start()); f.state(State.IDLE); check(f.audio.owner == null); check(f.spoken == listOf("answer"))
        }
    }
    scenario("cancel failure fails closed and retry releases") {
        Fixture().use { f ->
            f.start(); val task = f.asrTasks.last(); task.throwCancel = true
            f.engine.stop(); f.state(State.STOPPING); check(f.engine.snapshot().failure == Failure.CANCEL)
            check(!f.engine.start()); task.emit("late"); check(f.responseTasks.isEmpty())
            task.throwCancel = false; f.engine.stop(); f.state(State.IDLE); check(f.audio.owner == null)
            f.start()
        }
    }
    scenario("factory and start failures release cycle") {
        Fixture().use { f ->
            f.createFails = true; check(f.engine.start()); f.state(State.IDLE); check(f.engine.snapshot().failure == Failure.ASR)
            f.createFails = false; f.configureAsr = { it.throwStart = true }
            check(f.engine.start()); f.state(State.IDLE); check(f.audio.owner == null)
        }
    }
    scenario("response and TTS start exceptions release resources") {
        Fixture().use { f ->
            f.configureResponse = { it.throwStart = true }
            f.start(); f.asrTasks.last().emit("request"); f.state(State.IDLE)
            check(f.engine.snapshot().failure == Failure.RESPONSE); check(f.spoken.isEmpty())
            f.configureResponse = {}; f.configureTts = { it.throwStart = true }
            f.processing(); f.responseTasks.last().emit("answer"); f.state(State.IDLE)
            check(f.engine.snapshot().failure == Failure.TTS); check(f.audio.owner == null)
        }
    }
    for (stage in listOf(State.IDLE, State.LISTENING, State.PROCESSING)) {
        scenario("close from $stage") {
            Fixture().use { f ->
                when (stage) { State.LISTENING -> f.start(); State.PROCESSING -> f.processing(); else -> Unit }
                f.engine.close(); f.state(State.CLOSED); check(f.audio.owner == null)
                f.asrTasks.lastOrNull()?.emit("late")
                f.responseTasks.lastOrNull()?.emit("late")
                f.state(State.CLOSED); check(f.spoken.isEmpty()); check(f.closes.all { it == 1 })
            }
        }
    }
    scenario("close retries failed port without repeating successful closes") {
        Fixture().use { f ->
            f.start(); f.closeFails = true; f.engine.close(); f.state(State.STOPPING)
            check(f.closes.all { it == 1 }); check(f.engine.snapshot().failure == Failure.CLOSE)
            Fixture(f.gate).use { other -> check(!other.engine.start()) }
            f.closeFails = false; f.engine.close(); f.state(State.CLOSED)
            check(f.closes.toList() == listOf(2, 1, 1))
        }
    }
    scenario("close retries failed cancellation and releases lease") {
        Fixture().use { f ->
            f.start(); val task = f.asrTasks.last(); task.throwCancel = true
            f.engine.close(); f.state(State.STOPPING); check(f.closes.all { it == 0 })
            task.throwCancel = false; f.engine.close(); f.state(State.CLOSED)
            check(f.audio.owner == null); check(f.closes.all { it == 1 })
            Fixture(f.gate).use { other -> other.start() }
        }
    }
    scenario("concurrent START admits exactly one") {
        Fixture().use { f ->
            val ready = CountDownLatch(8); val go = CountDownLatch(1); val pool = Executors.newFixedThreadPool(8)
            try {
                val results = (1..8).map { pool.submit<Boolean> { ready.countDown(); await(go); f.engine.start() } }
                await(ready); go.countDown(); check(results.count { it.get(5, TimeUnit.SECONDS) } == 1)
                check(f.asrTasks.size == 1); f.engine.stop(); f.state(State.IDLE)
            } finally { pool.shutdownNow() }
        }
    }
    scenario("STOP during pending factory suppresses start without blocking") {
        Fixture().use { f ->
            val entered = CountDownLatch(1); val resume = CountDownLatch(1); val pool = Executors.newSingleThreadExecutor()
            f.beforeCreate = { entered.countDown(); await(resume) }
            try {
                val start = pool.submit<Boolean> { f.engine.start() }; await(entered)
                f.engine.stop(); f.state(State.STOPPING); check(!f.engine.start()); resume.countDown()
                check(start.get(5, TimeUnit.SECONDS)); f.state(State.IDLE); check(f.audio.owner == null)
                check(f.asrTasks.single().callback == null); check(f.transcripts.isEmpty())
            } finally { resume.countDown(); pool.shutdownNow() }
        }
    }
    scenario("STOP racing task start releases before a new cycle") {
        Fixture().use { f ->
            val entered = CountDownLatch(1); val resume = CountDownLatch(1); val pool = Executors.newSingleThreadExecutor()
            f.configureAsr = { task -> task.beforeStart = { entered.countDown(); await(resume) } }
            try {
                val start = pool.submit<Boolean> { f.engine.start() }; await(entered)
                f.engine.stop(); resume.countDown(); check(start.get(5, TimeUnit.SECONDS))
                f.state(State.IDLE); check(f.audio.owner == null); check(f.transcripts.isEmpty())
            } finally { resume.countDown(); pool.shutdownNow() }
        }
    }
    scenario("close during factory waits, cancels unstarted task, closes ports") {
        Fixture().use { f ->
            val entered = CountDownLatch(1); val resume = CountDownLatch(1); val pool = Executors.newSingleThreadExecutor()
            f.beforeCreate = { entered.countDown(); await(resume) }
            try {
                val start = pool.submit<Boolean> { f.engine.start() }; await(entered)
                f.engine.close(); f.state(State.STOPPING); check(f.closes.all { it == 0 })
                resume.countDown(); check(start.get(5, TimeUnit.SECONDS)); f.state(State.CLOSED)
                check(f.audio.owner == null); check(f.closes.all { it == 1 })
                check(f.asrTasks.single().callback == null)
            } finally { resume.countDown(); pool.shutdownNow() }
        }
    }
    println("JVM PASS: $passed scenarios")
}

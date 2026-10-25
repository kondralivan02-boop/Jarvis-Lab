package io.jarvis.mobile.lab.speech

private class Queue : SpeechDispatch {
    private val jobs = java.util.concurrent.ConcurrentLinkedQueue<() -> Unit>()
    override fun post(job: () -> Unit) { jobs.add(job) }
    fun drain() { var count = 0; while (true) { val j = jobs.poll() ?: return; check(++count < 200); j() } }
}

private class Player : SpeechPlayback {
    lateinit var events: (String, PlaybackEnd) -> Unit
    var id = ""
    var stops = 0
    var plays = 0
    var closes = 0
    override fun listen(listener: (String, PlaybackEnd) -> Unit) { events = listener }
    override fun play(utteranceId: String, text: String) { id = utteranceId; plays++ }
    override fun stop(utteranceId: String) { check(utteranceId == id); stops++ }
    override fun close() { closes++ }
}

fun main() {
    var passed = 0
    fun test(name: String, block: () -> Unit) { block(); passed++; println("PASS $name") }
    fun fixture() = Queue().let { q -> Player().let { p -> Triple(q, p, AcknowledgedSpeechTts(q, p)) } }
    test("stop return cannot acknowledge playback release") {
        val (q, p, port) = fixture(); val t = port.create("тест"); var released = false
        t.start {}; q.drain(); t.cancel { released = true }; q.drain()
        check(p.stops == 1 && !released)
        p.events(p.id, PlaybackEnd.STOPPED); q.drain(); check(released); port.close(); q.drain()
    }
    test("foreign utterance ID cannot release current playback") {
        val (q, p, port) = fixture(); val t = port.create("тест"); var released = false
        t.start {}; q.drain(); t.cancel { released = true }; q.drain()
        p.events("foreign", PlaybackEnd.STOPPED); q.drain(); check(!released)
        p.events(p.id, PlaybackEnd.STOPPED); q.drain(); check(released); port.close(); q.drain()
    }
    test("natural completion releases once without a synthetic stop ack") {
        val (q, p, port) = fixture(); var results = 0; var released = 0; val t = port.create("тест")
        t.start { check(it.isSuccess); results++ }; q.drain()
        p.events(p.id, PlaybackEnd.DONE); p.events(p.id, PlaybackEnd.DONE); q.drain()
        t.cancel { released++ }; q.drain(); check(results == 1 && released == 1 && p.stops == 0)
        port.close(); q.drain()
    }
    test("cancel before queued start never submits audio") {
        val (q, p, port) = fixture(); val t = port.create("тест"); var released = false
        t.start { error("cancelled task cannot complete") }; t.cancel { released = true }; q.drain()
        check(released && p.plays == 0); port.close(); q.drain()
    }
    test("error result waits for explicit stopped callback") {
        val (q, p, port) = fixture(); val t = port.create("тест"); var failed = false; var released = false
        t.start { failed = it.isFailure }; q.drain(); p.events(p.id, PlaybackEnd.ERROR); q.drain()
        check(failed); t.cancel { released = true }; q.drain(); check(!released)
        p.events(p.id, PlaybackEnd.STOPPED); q.drain(); check(released); port.close(); q.drain()
    }
    test("rejected submission has no playback to release") {
        val (q, p, port) = fixture(); val t = port.create("тест"); var failed = false; var released = false
        t.start { failed = it.isFailure }; q.drain(); p.events(p.id, PlaybackEnd.REJECTED); q.drain()
        t.cancel { released = true }; q.drain(); check(failed && released); port.close(); q.drain()
    }
    test("old completed ID cannot finish next utterance") {
        val (q, p, port) = fixture(); val a = port.create("первая"); a.start {}; q.drain(); val first = p.id
        p.events(first, PlaybackEnd.DONE); q.drain(); a.cancel {}; q.drain()
        var result = false; val b = port.create("вторая"); b.start { result = true }; q.drain()
        check(p.id != first); p.events(first, PlaybackEnd.DONE); q.drain(); check(!result)
        b.cancel {}; q.drain(); p.events(p.id, PlaybackEnd.STOPPED); q.drain(); port.close(); q.drain()
    }
    test("repeated cancellation shares one stop and bounded release") {
        val (q, p, port) = fixture(); val t = port.create("тест"); var releases = 0
        t.start {}; q.drain(); t.cancel { releases++ }; t.cancel { releases++ }; q.drain()
        check(p.stops == 1 && releases == 0); p.events(p.id, PlaybackEnd.STOPPED); q.drain()
        check(releases == 2); port.close(); q.drain()
    }
    test("close waits for playback witness before driver shutdown") {
        val (q, p, port) = fixture(); port.create("тест").start {}; q.drain(); port.close(); q.drain()
        check(p.closes == 0); p.events(p.id, PlaybackEnd.STOPPED); q.drain(); check(p.closes == 1)
    }
    test("coordinator STOP retains half duplex lease until matching TTS witness") {
        val (q, p, port) = fixture()
        val asr = object : SpeechAsr {
            override fun create() = object : SpeechTask<String> {
                override fun start(complete: (Result<String>) -> Unit) { complete(Result.success("вопрос")) }
                override fun cancel(released: () -> Unit) { released() }
            }
            override fun close() = Unit
        }
        val responder = object : SpeechResponder {
            override fun create(transcript: String) = asr.create()
            override fun close() = Unit
        }
        val c = SpeechCoordinator(asr, responder, port, enabled = true)
        check(c.start()); q.drain(); check(c.snapshot().state == SpeechCoordinator.State.SPEAKING)
        c.stop(); q.drain(); check(c.snapshot().state == SpeechCoordinator.State.STOPPING && !c.start())
        p.events("wrong-id", PlaybackEnd.STOPPED); q.drain(); check(!c.start())
        p.events(p.id, PlaybackEnd.STOPPED); q.drain(); check(c.snapshot().state == SpeechCoordinator.State.IDLE)
        c.close(); q.drain()
    }
    println("SPEECH ADAPTER JVM: $passed/$passed PASS")
}

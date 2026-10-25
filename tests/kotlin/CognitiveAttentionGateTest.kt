import io.jarvis.mobile.agent.runtime.cognitive.CognitiveAttentionGate as Gate

object CognitiveAttentionGateTest {
    private var passed = 0
    private fun case(name: String, action: () -> Unit) {
        try { action(); passed++ } catch (e: Throwable) { throw AssertionError("FAIL: $name", e) }
    }
    private fun event(
        source: Gate.Source = Gate.Source.LOCAL_ASR,
        kind: Gate.Kind = Gate.Kind.UTTERANCE,
        addressed: Boolean = true,
        hint: Gate.MeaningHint = Gate.MeaningHint.COMMAND,
        generation: Long = 4,
        at: Long = 100,
        confidence: Int = 90,
        bytes: Int = 24
    ) = Gate.Event(10, generation, at, source, kind, confidence, addressed, bytes, hint)
    private fun state(
        generation: Long = 4,
        now: Long = 101,
        enabled: Boolean = true,
        mic: Gate.Microphone = Gate.Microphone.LISTENING,
        active: Boolean = false,
        clarification: Boolean = false,
        budget: Boolean = true
    ) = Gate.State(generation, now, enabled, mic, active, clarification, budget)
    private fun expect(attention: Gate.Attention, behavior: Gate.Behavior, reason: Gate.Reason,
                       event: Gate.Event = event(), state: Gate.State = state()) {
        val result = Gate.inspect(event, state)
        check(result.attention == attention && result.proposedBehavior == behavior && result.reason == reason) { "$result" }
        check(!result.authorityGranted && !result.deviceEffectVerified)
        check(result.sourceEventId == event.eventId && result.generation == state.generation)
    }
    @JvmStatic fun main(args: Array<String>) {
        val I = Gate.Attention.IGNORE; val O = Gate.Attention.OBSERVE; val D = Gate.Attention.DELIBERATE
        val W = Gate.Behavior.WAIT
        case("addressed command requests reasoning only") { expect(D,W,Gate.Reason.NEEDS_REASONING) }
        case("addressed question proposes response") { expect(D,Gate.Behavior.RESPOND,Gate.Reason.ADDRESSED_QUESTION,event(hint=Gate.MeaningHint.QUESTION)) }
        case("incomplete speech proposes clarification") { expect(D,Gate.Behavior.ASK_CLARIFICATION,Gate.Reason.INCOMPLETE_MEANING,event(hint=Gate.MeaningHint.INCOMPLETE)) }
        case("pending clarification with unknown hint") { expect(D,Gate.Behavior.ASK_CLARIFICATION,Gate.Reason.INCOMPLETE_MEANING,event(hint=Gate.MeaningHint.UNKNOWN),state(clarification=true)) }
        case("fresh wake only opens listening") { expect(O,Gate.Behavior.LISTEN,Gate.Reason.WAKE_SIGNAL,event(kind=Gate.Kind.WAKE)) }
        case("unaddressed speech ignored") { expect(I,W,Gate.Reason.AMBIENT_OR_ECHO,event(addressed=false)) }
        case("ambient speech ignored even when addressed") { expect(I,W,Gate.Reason.AMBIENT_OR_ECHO,event(kind=Gate.Kind.AMBIENT_SPEECH)) }
        case("TTS echo ignored") { expect(I,W,Gate.Reason.AMBIENT_OR_ECHO,event(source=Gate.Source.TTS_OUTPUT,kind=Gate.Kind.TTS_ECHO)) }
        case("mic OFF suppresses ASR") { expect(I,W,Gate.Reason.MICROPHONE_DISABLED,state=state(mic=Gate.Microphone.OFF)) }
        case("speaking suppresses ASR") { expect(I,W,Gate.Reason.SPEECH_OUTPUT_ACTIVE,state=state(mic=Gate.Microphone.SPEAKING)) }
        case("stale generation ignored") { expect(I,W,Gate.Reason.STALE_GENERATION,event(generation=3)) }
        case("future event ignored") { expect(I,W,Gate.Reason.STALE_EVENT,event(at=102)) }
        case("expired event ignored") { expect(I,W,Gate.Reason.STALE_EVENT,state=state(now=2101)) }
        case("bounded age accepted at boundary") { expect(D,W,Gate.Reason.NEEDS_REASONING,state=state(now=2100)) }
        case("oversized payload ignored") { expect(I,W,Gate.Reason.INVALID_SOURCE,event(bytes=1025)) }
        case("exact payload boundary accepted") { expect(D,W,Gate.Reason.NEEDS_REASONING,event(bytes=1024)) }
        case("model source cannot request command") { expect(I,W,Gate.Reason.INVALID_SOURCE,event(source=Gate.Source.MODEL)) }
        case("memory source cannot request command") { expect(I,W,Gate.Reason.INVALID_SOURCE,event(source=Gate.Source.MEMORY)) }
        case("low confidence does not start reasoning") { expect(O,W,Gate.Reason.LOW_CONFIDENCE,event(confidence=79)) }
        case("no budget does not start reasoning") { expect(O,W,Gate.Reason.RESOURCE_BUDGET,state=state(budget=false)) }
        case("agent disabled") { expect(I,W,Gate.Reason.AGENT_DISABLED,state=state(enabled=false)) }
        case("trusted control stop proposed even when mic off") {
            expect(D,Gate.Behavior.CANCEL,Gate.Reason.STOP_SIGNAL,
                event(source=Gate.Source.USER_CONTROL,kind=Gate.Kind.STOP),state=state(mic=Gate.Microphone.OFF))
        }
        case("voice STOP proposed only while listening") {
            expect(D,Gate.Behavior.CANCEL,Gate.Reason.STOP_SIGNAL,event(kind=Gate.Kind.STOP))
        }
        case("voice STOP while speaking ignored") { expect(I,W,Gate.Reason.INVALID_SOURCE,event(kind=Gate.Kind.STOP),state(mic=Gate.Microphone.SPEAKING)) }
        case("model STOP never cancels") { expect(I,W,Gate.Reason.INVALID_SOURCE,event(source=Gate.Source.MODEL,kind=Gate.Kind.STOP)) }
        case("stale UI STOP never cancels") { expect(I,W,Gate.Reason.STALE_GENERATION,event(source=Gate.Source.USER_CONTROL,kind=Gate.Kind.STOP,generation=3)) }
        case("android state produces observation only") { expect(O,W,Gate.Reason.OBSERVATION_ONLY,event(source=Gate.Source.ANDROID_SENSOR,kind=Gate.Kind.DEVICE_OBSERVATION)) }
        case("model state does not impersonate Android") { expect(I,W,Gate.Reason.INVALID_SOURCE,event(source=Gate.Source.MODEL,kind=Gate.Kind.DEVICE_OBSERVATION)) }
        case("invalid confidence rejected") { check(runCatching { event(confidence=101) }.isFailure) }
        case("invalid event identity rejected") { check(runCatching { Gate.Event(0,4,100,Gate.Source.LOCAL_ASR,Gate.Kind.WAKE) }.isFailure) }
        case("expiry addition saturates") {
            val end = Gate.inspect(event(at=Long.MAX_VALUE - 3),state(now=Long.MAX_VALUE - 3))
            check(end.expiresAtMs == Long.MAX_VALUE)
        }
        case("no stored task state") {
            val x = Gate.inspect(event(),state()); val y = Gate.inspect(event(),state()); check(x == y)
        }
        println("CognitiveAttentionGateTest: $passed PASS, 0 FAIL (pure Kotlin; no Android execution)")
    }
}

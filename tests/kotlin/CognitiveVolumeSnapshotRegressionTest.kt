package io.jarvis.mobile.agent.runtime.cognitive

/** Stage C read-only contract. Labels are caller-supplied and never Android attestation. */
fun main() {
    val shadow = TaskContinuityBridge.ShadowRef(101, 4, 12, 1, TaskContinuityBridge.MeaningOrigin.USER_TURN)
    val cognitive = TaskContinuityBridge.CognitiveRef(7000, 901, 3, 12, 9)
    val continuity = TaskContinuityBridge.inspect(TaskContinuityBridge.Input(shadow, cognitive, 12, 3, 4, 1,
        TaskContinuityBridge.ResultRef(null, null, false), true)) as TaskContinuityBridge.Verdict.Continuity
    val live = CognitiveVolumeMeaningPort.LiveState(true, 12, 3, 4, 1)
    val meaning = CognitiveVolumeMeaningPort.MeaningFields(
        1, emptyList(), emptySet(), emptyList(), emptySet())
    fun observation(key: String, value: String, source: GoalReasoningCore.Source =
        GoalReasoningCore.Source.DEVICE_ADAPTER) = GoalReasoningCore.Observation(
        GoalReasoningCore.Fact(key, value), 10_000L, source)
    val index = observation("audio.media.volume.index", "6")
    val indexObservation = index
    val maximum = observation("audio.media.volume.max", "15")
    val unrelated = observation("unrelated.sensor", "ok")
    val stale = CognitiveVolumeMeaningPort.Verdict.Rejected(
        CognitiveVolumeMeaningPort.Rejection.STALE_OR_UNTRUSTED_WORLD)
    val invalid = CognitiveVolumeMeaningPort.Verdict.Rejected(
        CognitiveVolumeMeaningPort.Rejection.INVALID_VOLUME_WORLD)
    fun inspect(observations: List<GoalReasoningCore.Observation>, current: CognitiveVolumeMeaningPort.LiveState = live) =
        CognitiveVolumeMeaningPort.inspect(CognitiveVolumeMeaningPort.Input(
            continuity, meaning, GoalReasoningCore.World(9, observations), 10_000L, current))
    fun inspect(world: GoalReasoningCore.World, current: CognitiveVolumeMeaningPort.LiveState = live) =
        CognitiveVolumeMeaningPort.inspect(CognitiveVolumeMeaningPort.Input(
            continuity, meaning, world, 10_000L, current))
    var checks = 0
    fun verify(ok: Boolean, label: String) { check(ok) { label }; checks++ }
    verify(inspect(listOf(index, maximum)) is CognitiveVolumeMeaningPort.Verdict.Candidate,
        "ordinary volume candidate")
    verify(inspect(listOf(index, observation("audio.media.volume.max", "100"))) is
        CognitiveVolumeMeaningPort.Verdict.Candidate, "max 100 accepted")
    verify(inspect(listOf(index, observation("audio.media.volume.max", "101"))) == invalid,
        "max 101 rejected")
    verify(inspect(listOf(index, observation("audio.media.volume.max", Int.MAX_VALUE.toString()))) == invalid,
        "unbounded maximum rejected")
    verify(inspect(listOf(index, observation("audio.media.volume.max", "0"))) == invalid,
        "zero maximum rejected")
    verify(inspect(listOf(index, maximum), live.copy(cancellationEpoch = 13)) ==
        CognitiveVolumeMeaningPort.Verdict.Rejected(CognitiveVolumeMeaningPort.Rejection.STALE_TASK),
        "STOP precedence")
    verify(inspect(listOf(observation("audio.media.volume.index", "6",
        GoalReasoningCore.Source.MEMORY_OR_MODEL), maximum)) == stale,
        "model cannot attest Android state")
    verify(inspect(listOf(index, maximum) + List(62) { unrelated }) is
        CognitiveVolumeMeaningPort.Verdict.Candidate, "stable 64 items accepted")
    val backing = mutableListOf(index, maximum)
    val grown = GoalReasoningCore.World(9, backing)
    backing.addAll(List(63) { unrelated })
    verify(inspect(grown) == stale, "post-construction growth rejected")

    class Changing : AbstractList<GoalReasoningCore.Observation>() {
        val elements = mutableListOf(index, maximum)
        var reads = 0
        override val size: Int get() = elements.size
        override fun get(index: Int): GoalReasoningCore.Observation {
            reads++
            val result = elements[index]
            if (reads == 2) elements[0] = observation("audio.media.volume.index", "12")
            return result
        }
    }
    val changing = Changing()
    verify(inspect(changing) == stale, "same-size replacement rejected")
    verify(changing.reads <= 128, "bounded two-pass reads")
    class MaximumChanges : AbstractList<GoalReasoningCore.Observation>() {
        val elements = mutableListOf(index, maximum)
        var reads = 0
        override val size: Int get() = elements.size
        override fun get(index: Int): GoalReasoningCore.Observation {
            reads++
            val result = elements[index]
            if (reads == 2) elements[1] = observation("audio.media.volume.max", "7")
            return result
        }
    }
    verify(inspect(MaximumChanges()) == stale, "max replaced without resizing rejected")
    class BrokenRead : AbstractList<GoalReasoningCore.Observation>() {
        var reads = 0
        override val size = 2
        override fun get(index: Int): GoalReasoningCore.Observation {
            reads++
            if (reads == 2) throw ConcurrentModificationException("concurrent source")
            return if (index == 0) indexObservation else maximum
        }
    }
    verify(inspect(BrokenRead()) == stale, "concurrent modification fails closed")
    verify(!CognitiveVolumeMeaningPort.LIVE_INTEGRATION_ENABLED &&
        CognitiveVolumeMeaningPort.runtimeEntry() == CognitiveVolumeMeaningPort.Verdict.Disabled,
        "no live routing")
    println("STAGE_C_VOLUME_SNAPSHOT_REGRESSION: PASS checks=$checks android=NOT_RUN")
}

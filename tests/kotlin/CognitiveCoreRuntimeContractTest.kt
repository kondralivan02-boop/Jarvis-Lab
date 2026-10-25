package io.jarvis.mobile.agent.runtime.cognitive

fun main() {
    fun verify(ok: Boolean, msg: String) = check(ok) { msg }
    TaskOwnershipContract.restart()
    verify(!CognitiveCoreRuntimeContract.LIVE_INTEGRATION_ENABLED, "live OFF")

    val now = 10_000L
    val world = GoalReasoningCore.World(
        9,
        listOf(
            GoalReasoningCore.Observation(
                GoalReasoningCore.Fact("audio.media.volume.index", "6"), now,
                GoalReasoningCore.Source.DEVICE_ADAPTER
            ),
            GoalReasoningCore.Observation(
                GoalReasoningCore.Fact("audio.media.volume.max", "15"), now,
                GoalReasoningCore.Source.DEVICE_ADAPTER
            )
        )
    )
    val cog = TaskContinuityBridge.CognitiveRef(7000, 901, 3, 5, 9)
    val continuity = TaskContinuityBridge.inspect(
        TaskContinuityBridge.Input(
            TaskContinuityBridge.ShadowRef(
                101, 11, 5, 2, TaskContinuityBridge.MeaningOrigin.USER_TURN
            ),
            cog, 5, 3, 11, 2, TaskContinuityBridge.ResultRef(null, null, false), true
        )
    ) as TaskContinuityBridge.Verdict.Continuity
    val meaning = CognitiveVolumeMeaningPort.MeaningFields(
        2, emptyList(), emptySet(), emptyList(), emptySet()
    )
    val meaningLive = CognitiveVolumeMeaningPort.LiveState(true, 5, 3, 11, 2)
    val ownerLive = {
        TaskOwnedReasoningGate.LiveState(true, 3, 11, 5, 2, 9)
    }

    val outcome = CognitiveCoreRuntimeContract.runOwnedVolumeDemo(
        continuity, meaning, world, now, meaningLive, ownerLive,
        ownership = TaskOwnershipContract.production)
    verify(outcome is CognitiveCoreRuntimeContract.Outcome.ProposalReady, "proposal ready: $outcome")
    val ready = outcome as CognitiveCoreRuntimeContract.Outcome.ProposalReady
    verify(ready.androidDispatchCount == 0L, "dispatch 0")
    verify(ready.proposal.capabilityId == "audio.media.set_volume", "typed volume cap")
    verify(!ready.proposal.authorityGranted && ready.proposal.executableCommand == null, "no authority")

    // Stale requestGeneration invalidates.
    TaskOwnershipContract.restart()
    val staleLive = {
        TaskOwnedReasoningGate.LiveState(true, 3, 99, 5, 2, 9)
    }
    val stale = CognitiveCoreRuntimeContract.runOwnedVolumeDemo(
        continuity, meaning, world, now, meaningLive, staleLive,
        ownership = TaskOwnershipContract.production)
    verify(stale is CognitiveCoreRuntimeContract.Outcome.Rejected, "stale live rejected: $stale")

    println("COGNITIVE_CORE_RUNTIME_CONTRACT_PASS dispatch=0")
}

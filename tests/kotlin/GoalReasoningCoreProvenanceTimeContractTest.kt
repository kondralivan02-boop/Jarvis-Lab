package io.jarvis.mobile.agent.runtime.cognitive

import kotlin.random.Random

/** Host-only source/freshness boundary. Source.DEVICE_ADAPTER is a label, not attestation. */
fun main() {
    val core = GoalReasoningCore
    val key = "audio.media.volume.index"
    val atSix = GoalReasoningCore.Fact(key, "6")
    val atFour = GoalReasoningCore.Fact(key, "4")
    val atNine = GoalReasoningCore.Fact(key, "9")
    val goal = GoalReasoningCore.Goal(setOf(atFour))
    val capability = GoalReasoningCore.Capability("audio.media.set_volume", setOf(atSix),
        setOf(atFour), setOf(key), requiresOwnerConfirmation = true)
    val random = Random(20261025)
    var checks = 0
    fun verify(ok: Boolean, why: String) { check(ok) { why }; checks++ }
    fun observed(fact: GoalReasoningCore.Fact, at: Long, source: GoalReasoningCore.Source) =
        GoalReasoningCore.Observation(fact, at, source)
    fun propose(epoch: Long, observations: List<GoalReasoningCore.Observation>, now: Long = 10_000,
                maxAge: Long = 5_000, target: GoalReasoningCore.Goal = goal) =
        core.propose(target, GoalReasoningCore.World(epoch, observations), listOf(capability), now, maxAge)

    repeat(160) { index ->
        val epoch = 10_000L + index
        val noise = listOf(
            observed(atFour, 10_000, GoalReasoningCore.Source.MEMORY_OR_MODEL),
            observed(atNine, 10_000, GoalReasoningCore.Source.SYNTHETIC_DIAGNOSTIC),
            observed(atFour, 4_999, GoalReasoningCore.Source.DEVICE_ADAPTER), // 1 ms beyond TTL
            observed(atFour, 10_001, GoalReasoningCore.Source.DEVICE_ADAPTER) // future timestamp
        )
        val trusted = observed(atSix, 5_000, GoalReasoningCore.Source.DEVICE_ADAPTER) // exact TTL
        val mixed = (noise + trusted).shuffled(random)
        val result = propose(epoch, mixed)
        verify(result is GoalReasoningCore.Proposal.Plan,
            "scenario $index: untrusted/stale/future observations affected the plan")
        val plan = result as GoalReasoningCore.Proposal.Plan
        verify(plan.worldEpoch == epoch && plan.requiresIndependentVerification &&
            plan.steps.single() == GoalReasoningCore.StepProposal(capability.id, true, setOf(atFour)),
            "scenario $index: plan lost provenance, verification or confirmation metadata")
        verify(propose(epoch, mixed.reversed()) == plan,
            "scenario $index: observation order changed trusted interpretation")
        verify(propose(epoch, noise) == GoalReasoningCore.Proposal.CannotPlan(GoalReasoningCore.Reason.NO_SAFE_PLAN),
            "scenario $index: memory or expired evidence supplied a precondition")
        verify(propose(epoch, mixed, target = GoalReasoningCore.Goal(setOf(atFour), setOf(key))) ==
            GoalReasoningCore.Proposal.CannotPlan(GoalReasoningCore.Reason.NO_SAFE_PLAN),
            "scenario $index: forbidden mutation bypassed")
        verify(propose(epoch, noise + observed(atFour, 10_000, GoalReasoningCore.Source.DEVICE_ADAPTER)) ==
            GoalReasoningCore.Proposal.AlreadyObserved(epoch),
            "scenario $index: fresh goal observation not recognized")
        verify(propose(epoch, mixed + observed(atFour, 10_000, GoalReasoningCore.Source.DEVICE_ADAPTER)) ==
            GoalReasoningCore.Proposal.CannotPlan(GoalReasoningCore.Reason.CONTRADICTORY_OBSERVATIONS),
            "scenario $index: conflicting fresh device labels did not fail closed")
    }

    val exactNow = observed(atSix, 0, GoalReasoningCore.Source.DEVICE_ADAPTER)
    verify(propose(1, listOf(exactNow), now = 0, maxAge = 0) is GoalReasoningCore.Proposal.Plan,
        "zero clock and zero TTL must accept an exact observation")
    verify(propose(1, listOf(exactNow), now = 1, maxAge = 0) ==
        GoalReasoningCore.Proposal.CannotPlan(GoalReasoningCore.Reason.NO_SAFE_PLAN),
        "zero TTL must reject an observation one millisecond old")
    verify(propose(1, listOf(observed(atSix, Long.MAX_VALUE, GoalReasoningCore.Source.DEVICE_ADAPTER)),
        now = Long.MAX_VALUE, maxAge = 0) is GoalReasoningCore.Proposal.Plan,
        "maximum monotonic clock value must not overflow freshness arithmetic")
    verify(propose(1, listOf(observed(atSix, Long.MAX_VALUE - 1, GoalReasoningCore.Source.DEVICE_ADAPTER)),
        now = Long.MAX_VALUE, maxAge = 0) == GoalReasoningCore.Proposal.CannotPlan(GoalReasoningCore.Reason.NO_SAFE_PLAN),
        "maximum clock with zero TTL must reject one millisecond of age")
    println("COGNITIVE CORE PROVENANCE/TIME CONTRACT: PASS; checks=$checks; android=NOT_RUN; dispatches=0")
}

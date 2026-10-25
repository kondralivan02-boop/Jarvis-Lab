package io.jarvis.mobile.agent.runtime.cognitive

import io.jarvis.mobile.agent.runtime.cognitive.GoalReasoningCore as Core
import io.jarvis.mobile.agent.runtime.cognitive.FakeWorldReasoningCycle as Cycle

fun main() {
    var assertions = 0
    fun verify(ok: Boolean, reason: String) { check(ok) { reason }; assertions++ }
    fun fact(name: String, value: String) = Core.Fact(name, value)
    val home = fact("ui.screen", "home")
    val details = fact("ui.screen", "details")
    val armed = fact("ui.armed", "true")
    val open = Core.Capability("open_details", setOf(home), setOf(details), setOf("ui.screen"))
    val goal = Core.Goal(setOf(details))
    fun execute(port: Cycle.FakePort, clock: () -> Long = { 1000L },
                available: List<Core.Capability> = listOf(open)) = Cycle.run(
        Cycle.Identity(91, 7), goal, available, port, clock, { true }
    )
    // A: same epoch, different facts after preflight. No execution or claimed goal.
    var reads = 0
    var dispatches = 0
    val sameEpochGoal = object : Cycle.FakePort {
        override fun observe(): Core.World {
            reads++
            return Core.World(20, listOf(Core.Observation(if (reads == 1) home else details, 1000, Core.Source.DEVICE_ADAPTER)))
        }
        override fun preflight(attempt: Cycle.Attempt, step: Core.StepProposal) = Cycle.Preflight.ALLOW
        override fun dispatch(attempt: Cycle.Attempt): Cycle.Dispatch { dispatches++; return Cycle.Dispatch.ACCEPTED_UNVERIFIED }
    }
    val resultA = execute(sameEpochGoal)
    verify(resultA.reason == Cycle.StopReason.STALE_SNAPSHOT, "A same epoch rewrite must be STALE_SNAPSHOT, got $resultA")
    verify(resultA.attempts == 0 && dispatches == 0, "A must not dispatch")
    verify(resultA.replansOnDrift == 0, "A must not replan on contradictory same-epoch observations")

    // B: a forged prerequisite is inserted under the same version, not by an action.
    var facts = listOf(home)
    var priorToDispatch = 0
    val arm = Core.Capability("arm", setOf(home), setOf(armed), setOf("ui.armed"))
    val openArmed = Core.Capability("open_details", setOf(home, armed), setOf(details), setOf("ui.screen"))
    val sameEpochPrerequisite = object : Cycle.FakePort {
        override fun observe() = Core.World(20, facts.map { Core.Observation(it, 1000, Core.Source.DEVICE_ADAPTER) })
        override fun preflight(attempt: Cycle.Attempt, step: Core.StepProposal): Cycle.Preflight {
            facts = listOf(home, armed) // no dispatch and no epoch increment
            return Cycle.Preflight.ALLOW
        }
        override fun dispatch(attempt: Cycle.Attempt): Cycle.Dispatch { priorToDispatch++; return Cycle.Dispatch.ACCEPTED_UNVERIFIED }
    }
    val resultB = execute(sameEpochPrerequisite, available = listOf(arm, openArmed))
    verify(resultB.reason == Cycle.StopReason.STALE_SNAPSHOT, "B forged prerequisite must be blocked, got $resultB")
    verify(resultB.attempts == 0 && priorToDispatch == 0, "B must not execute open_details")
    verify(resultB.replansOnDrift == 0, "B must not replan from same-epoch changed facts")

    // C: epoch advanced but every device observation expired during preflight.
    var clock = 1000L
    var epoch = 20L
    var expiredDispatches = 0
    val expiredEpoch = object : Cycle.FakePort {
        override fun observe() = Core.World(epoch, listOf(Core.Observation(home, 1000, Core.Source.DEVICE_ADAPTER)))
        override fun preflight(attempt: Cycle.Attempt, step: Core.StepProposal): Cycle.Preflight {
            epoch++
            clock = 9000
            return Cycle.Preflight.ALLOW
        }
        override fun dispatch(attempt: Cycle.Attempt): Cycle.Dispatch { expiredDispatches++; return Cycle.Dispatch.ACCEPTED_UNVERIFIED }
    }
    val resultC = execute(expiredEpoch, clock = { clock })
    verify(resultC.reason == Cycle.StopReason.STALE_SNAPSHOT, "C expired epoch drift should be STALE_SNAPSHOT, got $resultC")
    verify(expiredDispatches == 0 && resultC.attempts == 0, "C expired observations must prevent dispatch")

    // D: positive control. Legitimate changed state with higher epoch + fresh fact replans.
    var state = home
    var generation = 20L
    var actions = 0
    var changed = false
    val validDrift = object : Cycle.FakePort {
        override fun observe() = Core.World(generation, listOf(Core.Observation(state, 1000, Core.Source.DEVICE_ADAPTER)))
        override fun preflight(attempt: Cycle.Attempt, step: Core.StepProposal): Cycle.Preflight {
            if (!changed) {
                changed = true
                generation++
                state = details
            }
            return Cycle.Preflight.ALLOW
        }
        override fun dispatch(attempt: Cycle.Attempt): Cycle.Dispatch { actions++; return Cycle.Dispatch.ACCEPTED_UNVERIFIED }
    }
    val resultD = execute(validDrift)
    verify(resultD.reason == Cycle.StopReason.SIMULATED_ALREADY_OBSERVED, "D valid epoch transition can replan to observed goal, got $resultD")
    verify(resultD.replansOnDrift == 1 && actions == 0, "D should replan once, without duplicate dispatch")

    // E: even an unchanged fact with altered timestamp cannot be presented as the same snapshot version.
    var timestampReads = 0
    val rewrittenMetadata = object : Cycle.FakePort {
        override fun observe(): Core.World {
            timestampReads++
            return Core.World(20, listOf(Core.Observation(home, if (timestampReads == 1) 1000 else 1001, Core.Source.DEVICE_ADAPTER)))
        }
        override fun preflight(attempt: Cycle.Attempt, step: Core.StepProposal) = Cycle.Preflight.ALLOW
        override fun dispatch(attempt: Cycle.Attempt): Cycle.Dispatch { error("E must not dispatch") }
    }
    val resultE = execute(rewrittenMetadata)
    verify(resultE.reason == Cycle.StopReason.STALE_SNAPSHOT, "E same-epoch timestamp rewrite must be blocked")
    // F: the fake adapter can return the very same mutable list instance twice.
    // A silently appended non-precondition fact must still invalidate that epoch.
    val liveObservations = mutableListOf(Core.Observation(home, 1000L, Core.Source.DEVICE_ADAPTER))
    var aliasDispatches = 0
    val aliased = object : Cycle.FakePort {
        override fun observe() = Core.World(20, liveObservations)
        override fun preflight(attempt: Cycle.Attempt, step: Core.StepProposal): Cycle.Preflight {
            liveObservations.add(Core.Observation(fact("ui.armed", "true"), 1000L, Core.Source.DEVICE_ADAPTER))
            return Cycle.Preflight.ALLOW
        }
        override fun dispatch(attempt: Cycle.Attempt): Cycle.Dispatch { aliasDispatches++; return Cycle.Dispatch.ACCEPTED_UNVERIFIED }
    }
    val resultF = execute(aliased)
    verify(resultF.reason == Cycle.StopReason.STALE_SNAPSHOT, "F mutable list alias must not rewrite snapshot")
    verify(aliasDispatches == 0 && resultF.attempts == 0, "F mutable alias must never dispatch")

    // G: an incremented epoch with only model context is not replanning evidence.
    var modelGeneration = 20L
    var modelDispatches = 0
    val modelDrift = object : Cycle.FakePort {
        override fun observe(): Core.World = Core.World(modelGeneration, listOf(
            Core.Observation(home, 1000L, if (modelGeneration == 20L) Core.Source.DEVICE_ADAPTER
                else Core.Source.MEMORY_OR_MODEL)
        ))
        override fun preflight(attempt: Cycle.Attempt, step: Core.StepProposal): Cycle.Preflight {
            modelGeneration++
            return Cycle.Preflight.ALLOW
        }
        override fun dispatch(attempt: Cycle.Attempt): Cycle.Dispatch { modelDispatches++; return Cycle.Dispatch.ACCEPTED_UNVERIFIED }
    }
    val resultG = execute(modelDrift)
    verify(resultG.reason == Cycle.StopReason.STALE_SNAPSHOT, "G model-only updated epoch cannot drive a new plan")
    verify(modelDispatches == 0, "G model-only epoch cannot dispatch")

    println("COGNITIVE EPOCH CONSISTENCY JVM: PASS; assertions=$assertions")
}

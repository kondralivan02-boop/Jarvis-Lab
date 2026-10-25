package io.jarvis.mobile.agent.runtime.cognitive

import io.jarvis.mobile.agent.Action
import io.jarvis.mobile.agent.runtime.cognitive.GoalReasoningCore as Core
import io.jarvis.mobile.agent.runtime.cognitive.CognitiveStepHandoff as Gate

fun main() {
    var checks = 0
    fun verify(ok: Boolean, msg: String) { check(ok) { msg }; checks++ }
    val home = Core.Fact("ui.screen", "home")
    val details = Core.Fact("ui.screen", "details")
    val authorized = Core.Fact("ui.authorized", "yes")
    val open = Core.Capability("ui.open_settings", setOf(home), setOf(details), setOf("ui.screen"))
    val needConfirmation = open.copy(id = "ui.open_sensitive", requiresOwnerConfirmation = true)
    val model = Core.Observation(home, 1000, Core.Source.MEMORY_OR_MODEL)
    fun world(epoch: Long = 20, observations: List<Core.Observation> = listOf(
        Core.Observation(home, 1000, Core.Source.DEVICE_ADAPTER)
    )) = Core.World(epoch, observations)
    val binding = Gate.Binding(open, Action.InternetSettings)
    val initial = world()
    fun inspection() = Gate.Inspection(10, 7, 7, Core.Goal(setOf(details)), initial, initial,
        listOf(binding), 1000)

    verify(!Gate.LIVE_INTEGRATION_ENABLED, "Lab execution flag must remain OFF")
    verify(Gate.runtimeEntry() == Gate.Verdict.Disabled, "runtime entry must fail closed")
    val proposal = Gate.inspectReadOnly(inspection())
    verify(proposal is Gate.Verdict.RequiresNativeGate, "valid candidate needs native gate: $proposal")
    proposal as Gate.Verdict.RequiresNativeGate
    verify(proposal.action == Action.InternetSettings, "action must be typed Android Action")
    verify(proposal.capabilityId == open.id && proposal.snapshotEpoch == 20L, "step must be bound to snapshot")
    verify(!proposal.plannerRequestsOwnerConfirmation && !proposal.nativeConfirmationSatisfied &&
        !proposal.authorityGranted && !proposal.deviceEffectVerified,
        "the read-only result is neither authorization nor verified state")
    verify(proposal.predictedEffects == setOf(details), "predicted effects must be bound to capability")
    val confirmedStep = Gate.inspectReadOnly(inspection().copy(bindings =
        listOf(Gate.Binding(needConfirmation, Action.InternetSettings))))
    verify(confirmedStep is Gate.Verdict.RequiresNativeGate && confirmedStep.plannerRequestsOwnerConfirmation &&
        !confirmedStep.authorityGranted, "confirmation metadata must never confer permission")
    verify(Gate.inspectReadOnly(inspection().copy(observedCancellationEpoch = 8)) ==
        Gate.Verdict.Rejected(Gate.Rejection.CANCELLED_OR_REPLACED), "STOP must block stale task")
    verify(Gate.inspectReadOnly(inspection().copy(taskId = 0)) ==
        Gate.Verdict.Rejected(Gate.Rejection.INVALID_CONTEXT), "invalid task identity")
    verify(Gate.inspectReadOnly(inspection().copy(expectedCancellationEpoch = -1)) ==
        Gate.Verdict.Rejected(Gate.Rejection.INVALID_CONTEXT), "invalid cancellation generation")
    verify(Gate.inspectReadOnly(inspection().copy(bindings = emptyList())) ==
        Gate.Verdict.Rejected(Gate.Rejection.MISSING_BINDINGS), "empty registry is not usable")
    verify(Gate.inspectReadOnly(inspection().copy(bindings = listOf(binding, binding))) ==
        Gate.Verdict.Rejected(Gate.Rejection.MISSING_BINDINGS), "duplicate capability must block")
    verify(Gate.inspectReadOnly(inspection().copy(handoffWorld = world(epoch = 19))) ==
        Gate.Verdict.Rejected(Gate.Rejection.REWRITTEN_EPOCH), "rollback must block")
    verify(Gate.inspectReadOnly(inspection().copy(handoffWorld = world(observations = listOf(
        Core.Observation(details, 1000, Core.Source.DEVICE_ADAPTER))))) ==
        Gate.Verdict.Rejected(Gate.Rejection.REWRITTEN_EPOCH), "same-epoch fact rewrite must block")
    verify(Gate.inspectReadOnly(inspection().copy(handoffWorld = world(observations = listOf(
        Core.Observation(home, 1001, Core.Source.DEVICE_ADAPTER))))) ==
        Gate.Verdict.Rejected(Gate.Rejection.REWRITTEN_EPOCH), "same-epoch metadata rewrite must block")
    verify(Gate.inspectReadOnly(inspection().copy(handoffWorld = world(epoch = 21))) ==
        Gate.Verdict.Rejected(Gate.Rejection.WORLD_CHANGED), "higher epoch requires a new plan")
    verify(Gate.inspectReadOnly(inspection().copy(planningWorld = world(observations = listOf(model)),
        handoffWorld = world(observations = listOf(model)))) ==
        Gate.Verdict.Rejected(Gate.Rejection.STALE_OR_UNTRUSTED_OBSERVATION), "CELL/model observations do not establish reality")
    verify(Gate.inspectReadOnly(inspection().copy(nowMs = 9000)) ==
        Gate.Verdict.Rejected(Gate.Rejection.STALE_OR_UNTRUSTED_OBSERVATION), "expired readback must block")
    val contradictory = world(observations = listOf(
        Core.Observation(home, 1000, Core.Source.DEVICE_ADAPTER),
        Core.Observation(details, 1000, Core.Source.DEVICE_ADAPTER)
    ))
    verify(Gate.inspectReadOnly(inspection().copy(planningWorld = contradictory, handoffWorld = contradictory)) ==
        Gate.Verdict.Rejected(Gate.Rejection.CONTRADICTORY_WORLD), "contradictory facts must block")
    verify(Gate.inspectReadOnly(inspection().copy(goal = Core.Goal(setOf(details), setOf("ui.screen")))) ==
        Gate.Verdict.Rejected(Gate.Rejection.NO_SAFE_PLAN), "forbidden mutation cannot be planned")
    verify(Gate.inspectReadOnly(inspection().copy(goal = Core.Goal(setOf(home)))) ==
        Gate.Verdict.UnverifiedAlreadyObserved(20), "already observed is not native verification")
    // Inspecting a different observed world legitimately changes the proposed plan.
    val alternateWorld = world(observations = listOf(
        Core.Observation(home, 1000, Core.Source.DEVICE_ADAPTER),
        Core.Observation(authorized, 1000, Core.Source.DEVICE_ADAPTER)
    ))
    val secondStep = Core.Capability("ui.confirmed_step", setOf(authorized), setOf(details), setOf("ui.screen"))
    val dynamic = Gate.inspectReadOnly(inspection().copy(planningWorld = alternateWorld,
        handoffWorld = alternateWorld, bindings = listOf(binding, Gate.Binding(secondStep, Action.BluetoothSettings))))
    verify(dynamic is Gate.Verdict.RequiresNativeGate && dynamic.action == Action.BluetoothSettings,
        "goal reasoning must choose capability based on observed state, not hardcoded phrase")
    // A caller-controlled registry may change its contents after the first read.
    // The handoff must bind the action from the same snapshot used for planning.
    var registryReads = 0
    val changingRegistry = object : AbstractList<Gate.Binding>() {
        override val size: Int get() = 1
        override fun get(index: Int): Gate.Binding {
            require(index == 0)
            registryReads++
            return if (registryReads == 1) binding
                else Gate.Binding(open, Action.BluetoothSettings)
        }
    }
    val stable = Gate.inspectReadOnly(inspection().copy(bindings = changingRegistry))
    verify(stable is Gate.Verdict.RequiresNativeGate && stable.action == Action.InternetSettings,
        "mutable caller registry must not switch action after planning")
    verify(registryReads == 1, "registry must be copied once at the boundary")
    // A registry whose size changes while being copied must fail closed rather
    // than allow an unchecked action mapping or leak an indexing exception.
    val unstableRegistry = object : AbstractList<Gate.Binding>() {
        override val size: Int get() = 1
        override fun get(index: Int): Gate.Binding = throw ConcurrentModificationException(
            "caller changed registry during snapshot"
        )
    }
    val unstableVerdict = Gate.inspectReadOnly(inspection().copy(bindings = unstableRegistry))
    verify(unstableVerdict is Gate.Verdict.Rejected,
        "unstable caller registry must be rejected")
    val tornObservations = object : AbstractList<Core.Observation>() {
        override val size: Int get() = 1
        override fun get(index: Int): Core.Observation = throw ConcurrentModificationException(
            "device state changed while copying"
        )
    }
    val tornWorld = world(observations = tornObservations)
    verify(Gate.inspectReadOnly(inspection().copy(planningWorld = tornWorld,
        handoffWorld = tornWorld)) == Gate.Verdict.Rejected(Gate.Rejection.WORLD_CHANGED),
        "torn device observations must fail closed")
    // A shallow copy of Binding leaves its capability sets owned by the caller.
    // Mutating that footprint during world capture must not erase a restriction.
    val mutableFootprint = mutableSetOf("ui.screen", "ui.authorized")
    val restricted = open.copy(mutatesKeys = mutableFootprint)
    val changingObservations = object : AbstractList<Core.Observation>() {
        override val size: Int get() = 1
        override fun get(index: Int): Core.Observation {
            require(index == 0)
            mutableFootprint.remove("ui.authorized")
            return Core.Observation(home, 1000, Core.Source.DEVICE_ADAPTER)
        }
    }
    val changingWorld = world(observations = changingObservations)
    verify(Gate.inspectReadOnly(inspection().copy(
        goal = Core.Goal(setOf(details), setOf("ui.authorized")),
        bindings = listOf(Gate.Binding(restricted, Action.InternetSettings)),
        planningWorld = changingWorld, handoffWorld = changingWorld
    )) == Gate.Verdict.Rejected(Gate.Rejection.NO_SAFE_PLAN),
        "caller cannot erase a capability mutation restriction after registry capture")
    val mutableForbidden = mutableSetOf("ui.screen")
    val changingGoalWorld = world(observations = object : AbstractList<Core.Observation>() {
        override val size: Int get() = 1
        override fun get(index: Int): Core.Observation {
            require(index == 0)
            mutableForbidden.clear()
            return Core.Observation(home, 1000, Core.Source.DEVICE_ADAPTER)
        }
    })
    verify(Gate.inspectReadOnly(inspection().copy(
        goal = Core.Goal(setOf(details), mutableForbidden),
        planningWorld = changingGoalWorld, handoffWorld = changingGoalWorld
    )) == Gate.Verdict.Rejected(Gate.Rejection.NO_SAFE_PLAN),
        "caller cannot erase goal restrictions during observation capture")
    val grownObservations = mutableListOf(Core.Observation(home, 1000, Core.Source.DEVICE_ADAPTER))
    val grownWorld = world(observations = grownObservations)
    repeat(64) { grownObservations.add(grownObservations.first()) }
    verify(Gate.inspectReadOnly(inspection().copy(planningWorld = grownWorld,
        handoffWorld = grownWorld)) == Gate.Verdict.Rejected(Gate.Rejection.WORLD_CHANGED),
        "a world that outgrew its constructor bound must reject without throwing")
    println("COGNITIVE CG-03 READ-ONLY HANDOFF JVM: PASS; checks=$checks; dispatches=0; android=NOT_RUN")
}

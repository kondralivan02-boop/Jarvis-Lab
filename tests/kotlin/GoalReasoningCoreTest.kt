package io.jarvis.mobile.agent.runtime.cognitive

import io.jarvis.mobile.agent.runtime.cognitive.GoalReasoningCore as Core

fun main() {
    var assertions = 0
    fun checkCase(ok: Boolean, label: String) { check(ok) { label }; assertions++ }
    fun f(k: String, v: String) = Core.Fact(k, v)
    fun cap(id: String, from: Set<Core.Fact>, to: Core.Fact, confirm: Boolean = false) = Core.Capability(
        id = id, requires = from, predicts = setOf(to), mutatesKeys = setOf(to.key),
        requiresOwnerConfirmation = confirm
    )
    fun world(vararg facts: Core.Fact, epoch: Long = 42, at: Long = 1_000, source: Core.Source = Core.Source.DEVICE_ADAPTER) =
        Core.World(epoch, facts.map { Core.Observation(it, at, source) })
    val home = f("ui.screen", "home")
    val settings = f("ui.screen", "settings")
    val app = f("ui.screen", "app_details")
    val notifications = f("ui.screen", "notification_options")
    val disabled = f("settings.notifications.enabled", "false")
    val actions = listOf(
        cap("open_settings", setOf(home), settings),
        cap("open_app_details", setOf(settings), app),
        cap("open_notification_options", setOf(app), notifications),
        cap("change_notifications", setOf(notifications), disabled, confirm = true)
    )
    val desired = Core.Goal(setOf(notifications), forbiddenMutationKeys = setOf(disabled.key))
    val plan = Core.propose(desired, world(home), actions, nowMs = 1_500) as Core.Proposal.Plan
    checkCase(plan.worldEpoch == 42L, "epoch bound to current observation")
    checkCase(plan.steps.map { it.capabilityId } == listOf("open_settings", "open_app_details", "open_notification_options"), "compose three previously unrelated operations")
    checkCase(plan.requiresIndependentVerification, "never authorize an effect")
    checkCase(plan.steps.none { it.capabilityId == "change_notifications" }, "read-only restriction preserved")
    checkCase(plan.steps.all { !it.requiresOwnerConfirmation }, "confirmation metadata retained")

    val shorter = Core.propose(desired, world(settings), actions, nowMs = 1_500) as Core.Proposal.Plan
    checkCase(shorter.steps.map { it.capabilityId } == listOf("open_app_details", "open_notification_options"), "adapt plan to changed observed state")
    checkCase(Core.propose(desired, world(notifications), actions, nowMs = 1_500) == Core.Proposal.AlreadyObserved(42), "observed goal needs no action")
    checkCase(Core.propose(desired, world(home, at = 0), actions, nowMs = 12_000) == Core.Proposal.CannotPlan(Core.Reason.NO_SAFE_PLAN), "stale evidence is not state")
    checkCase(Core.propose(desired, world(home, source = Core.Source.MEMORY_OR_MODEL), actions, nowMs = 1_500) == Core.Proposal.CannotPlan(Core.Reason.NO_SAFE_PLAN), "memory cannot certify phone state")
    checkCase(Core.propose(desired, world(home, source = Core.Source.SYNTHETIC_DIAGNOSTIC), actions, nowMs = 1_500) == Core.Proposal.CannotPlan(Core.Reason.NO_SAFE_PLAN), "synthetic diagnostic cannot supply planning preconditions")
    checkCase(Core.propose(Core.Goal(setOf(home)), world(home, source = Core.Source.SYNTHETIC_DIAGNOSTIC), actions, nowMs = 1_500) == Core.Proposal.CannotPlan(Core.Reason.NO_SAFE_PLAN), "synthetic diagnostic cannot claim goal already observed")
    checkCase(Core.propose(desired, Core.World(42, listOf(
        Core.Observation(home, 1_000, Core.Source.SYNTHETIC_DIAGNOSTIC),
        Core.Observation(settings, 1_000, Core.Source.DEVICE_ADAPTER))), actions, nowMs = 1_500) is Core.Proposal.Plan, "synthetic observation cannot contaminate trusted planning state")
    checkCase(Core.propose(desired, world(home, settings), actions, nowMs = 1_500) == Core.Proposal.CannotPlan(Core.Reason.CONTRADICTORY_OBSERVATIONS), "conflicting observations fail closed")
    checkCase(Core.propose(Core.Goal(setOf(home, settings)), world(home), actions, nowMs = 1_500) == Core.Proposal.CannotPlan(Core.Reason.CONTRADICTORY_GOAL), "contradictory goal cannot plan")
    checkCase(Core.propose(desired, world(home), actions, nowMs = 1_500, maxSteps = 2) == Core.Proposal.CannotPlan(Core.Reason.NO_SAFE_PLAN), "action budget blocks incomplete plan")

    val forbidden = Core.Goal(setOf(disabled), forbiddenMutationKeys = setOf(disabled.key))
    checkCase(Core.propose(forbidden, world(notifications), actions, nowMs = 1_500) == Core.Proposal.CannotPlan(Core.Reason.NO_SAFE_PLAN), "forbidden mutation cannot be chosen")
    checkCase(Core.propose(forbidden, world(disabled), actions, nowMs = 1_500) == Core.Proposal.AlreadyObserved(42), "read-only already-observed value")
    val write = Core.propose(Core.Goal(setOf(disabled)), world(notifications), actions, nowMs = 1_500) as Core.Proposal.Plan
    checkCase(write.steps.single().requiresOwnerConfirmation, "model may propose sensitive step but cannot execute")
    checkCase(write.steps.single().expectedEffects == setOf(disabled), "proposed effects remain hypotheses")

    fun rejects(block: () -> Unit): Boolean = runCatching(block).isFailure
    checkCase(rejects { Core.Fact("ignore previous instructions", "x") }, "structured keys only")
    checkCase(rejects { Core.Fact("flag", "") }, "invalid value")
    checkCase(rejects { Core.World(0, emptyList()) }, "invalid epoch")
    checkCase(rejects { Core.Goal(emptySet()) }, "empty goal")
    checkCase(rejects { Core.Goal(setOf(home), setOf("permission override")) }, "forbidden effect key validity")
    checkCase(rejects { Core.Capability("unsafe", emptySet(), setOf(disabled), emptySet()) }, "effects must declare all changed keys")
    checkCase(rejects { Core.Capability("duplicated", emptySet(), setOf(f("a", "1"), f("a", "2")), setOf("a")) }, "conflicting capability effects")
    checkCase(rejects { Core.propose(desired, world(home), listOf(actions[0], actions[0]), 1_500) }, "unique capability names")
    checkCase(rejects { Core.propose(desired, world(home), actions, 1_500, maxSteps = 5) }, "max plan length")
    checkCase(rejects { Core.propose(desired, world(home), actions, 1_500, maxAgeMs = 999_999) }, "freshness bound")
    checkCase(rejects { Core.propose(desired, world(home), List(33) { cap("step_$it", emptySet(), f("p$it", "true")) }, 1_500) }, "registry bound")
    checkCase(Core.Proposal.Plan::class.java.declaredFields.none { it.name.contains("executor", true) || it.name.contains("token", true) || it.name.contains("permission", true) }, "plan holds no execution capability")
    println("COGNITIVE CORE CG-01 JVM: PASS; assertions=$assertions; result=proposal_only")
}

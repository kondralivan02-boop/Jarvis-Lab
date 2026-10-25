package io.jarvis.mobile.localbrain

import io.jarvis.mobile.agent.Action
import io.jarvis.mobile.agent.runtime.cognitive.CognitiveStepHandoff as Handoff
import io.jarvis.mobile.agent.runtime.cognitive.GoalReasoningCore as Core

/** Read-only Lab reasoning. Device facts are caller-supplied, never attested here. */
object LocalBrainGoalAdapter {
    sealed interface Verdict {
        data class Rejected(val reason:String):Verdict
        data class Hypothesis(val proposal:Core.Proposal):Verdict {
            val authorityGranted=false
            val deviceEffectVerified=false
        }
    }
    fun inspect(p:LocalBrainContract.Proposal,world:Core.World,expectedEpoch:Long,currentEpoch:Long,
                nowMs:Long,ownerReady:Boolean=false,unlocked:Boolean=false,isActive:()->Boolean):Verdict {
        if(!isActive() || expectedEpoch<0 || expectedEpoch!=currentEpoch) return Verdict.Rejected("CANCELLED")
        if(!ownerReady || !unlocked) return Verdict.Rejected("NATIVE_REVIEW_REQUIRED")
        if(p.decision!=LocalBrainContract.Decision.CANDIDATE_ONLY) return Verdict.Rejected("NOT_CANDIDATE")
        if(p.constraints.isNotEmpty() || p.missingSlots.isNotEmpty()) return Verdict.Rejected("UNRESOLVED_CONSTRAINTS")
        val fresh=world.observations.filter {
            it.source==Core.Source.DEVICE_ADAPTER &&
                it.timestampMs in 0..nowMs && nowMs-it.timestampMs<=5000
        }
        if(fresh.size!=world.observations.size || fresh.isEmpty()) return Verdict.Rejected("STALE_OR_UNTRUSTED")
        if(fresh.groupBy { it.fact.key }.any { (_,v)->v.map { it.fact.value }.distinct().size!=1 })
            return Verdict.Rejected("CONTRADICTORY_WORLD")
        val goalAndCapability = when(p.capability) {
            LocalBrainContract.Capability.VOLUME_UP, LocalBrainContract.Capability.VOLUME_DOWN -> {
                val expectedSlots=LocalBrainContract.Slots(
                    direction=if(p.capability==LocalBrainContract.Capability.VOLUME_UP)
                        LocalBrainContract.Direction.UP else LocalBrainContract.Direction.DOWN,
                    relativeSteps=1
                )
                if(p.slots!=expectedSlots) return Verdict.Rejected("INCONSISTENT_SLOTS")
                val delta=if(p.capability==LocalBrainContract.Capability.VOLUME_UP) 1 else -1
                val indexKey="audio.media.volume.index";val maximumKey="audio.media.volume.max"
                val current=fresh.singleOrNull { it.fact.key==indexKey }?.fact?.value?.toIntOrNull()
                val maximum=fresh.singleOrNull { it.fact.key==maximumKey }?.fact?.value?.toIntOrNull()
                if(current==null || maximum==null || maximum<=0 || current !in 0..maximum)
                    return Verdict.Rejected("MISSING_CONTEXT")
                val desired=Core.Fact(indexKey,(current+delta).coerceIn(0,maximum).toString())
                val capability=Core.Capability("audio.media.set_volume",
                    setOf(Core.Fact(maximumKey,maximum.toString())),setOf(desired),setOf(indexKey))
                desired to capability
            }
            LocalBrainContract.Capability.FLASHLIGHT_ON, LocalBrainContract.Capability.FLASHLIGHT_OFF -> {
                // This is a PURE contract test, not Android flashlight observation.
                // Only a future vetted native adapter may supply actual torch state.
                val intended=p.capability==LocalBrainContract.Capability.FLASHLIGHT_ON
                if(p.slots!=LocalBrainContract.Slots(enabled=intended)) return Verdict.Rejected("INCONSISTENT_SLOTS")
                val key="device.flashlight.enabled"
                val state=fresh.singleOrNull { it.fact.key==key }?.fact?.value
                if(state!="true" && state!="false") return Verdict.Rejected("MISSING_CONTEXT")
                val desired=Core.Fact(key,intended.toString())
                val capability=Core.Capability("device.flashlight.set",
                    setOf(Core.Fact(key,state)),setOf(desired),setOf(key))
                desired to capability
            }
            else -> return Verdict.Rejected("NO_NATIVE_OBSERVATION_ADAPTER")
        }
        val (desired,capability)=goalAndCapability
        val result=Core.propose(Core.Goal(setOf(desired)),world,listOf(capability),nowMs,maxSteps=4)
        if(!isActive()) return Verdict.Rejected("CANCELLED")
        return Verdict.Hypothesis(result)
    }

    /**
     * Experimental synapse, read-only. Bridges a model proposal through the
     * existing Core and Handoff contracts. Caller-supplied observation labels
     * are NOT device attestation. No Android calls, permission or dispatch.
     * The real Android adapter must independently sample/revalidate state.
     */
    fun inspectHandoffReadOnly(
        p: LocalBrainContract.Proposal,
        world: Core.World,
        taskId: Long,
        expectedEpoch: Long,
        currentEpoch: Long,
        nowMs: Long,
        ownerReady: Boolean = false,
        unlocked: Boolean = false,
        isActive: () -> Boolean
    ): Result<Handoff.Verdict> = runCatching {
        require(taskId > 0 && nowMs >= 0) { "INVALID_CONTEXT" }
        val review = inspect(p, world, expectedEpoch, currentEpoch, nowMs,
            ownerReady, unlocked, isActive)
        require(review is Verdict.Hypothesis) { "NO_SAFE_MODEL_HYPOTHESIS" }
        val plan = review.proposal as? Core.Proposal.Plan
            ?: error("NO_ACTION_PLAN")
        check(plan.steps.size == 1 && plan.worldEpoch == world.epoch) { "INVALID_PLAN" }
        val step = plan.steps.single()
        val target = step.expectedEffects.singleOrNull()
            ?: error("INVALID_EFFECT")
        val (capability, action) = when (step.capabilityId) {
            "audio.media.set_volume" -> {
                check(p.capability in setOf(LocalBrainContract.Capability.VOLUME_UP,
                    LocalBrainContract.Capability.VOLUME_DOWN) &&
                    target.key == "audio.media.volume.index") { "INVALID_VOLUME_BINDING" }
                val maximum = world.observations.singleOrNull {
                    it.fact.key == "audio.media.volume.max"
                }?.fact?.value?.toIntOrNull() ?: error("MISSING_VOLUME_MAX")
                val targetIndex = target.value.toIntOrNull() ?: error("INVALID_VOLUME_INDEX")
                check(maximum > 0 && targetIndex in 0..maximum) { "INVALID_VOLUME_RANGE" }
                // Native observer uses floor(maximum * percent / 100).
                val percent = kotlin.math.ceil(targetIndex * 100.0 / maximum).toInt()
                check(percent in 0..100 && (maximum * percent.toLong()) / 100 == targetIndex.toLong()) {
                    "UNREPRESENTABLE_VOLUME_INDEX"
                }
                Core.Capability("audio.media.set_volume",
                    setOf(Core.Fact("audio.media.volume.max", maximum.toString())),
                    setOf(target), setOf(target.key)) to Action.SetVolume(percent)
            }
            "device.flashlight.set" -> {
                val enabled = p.capability == LocalBrainContract.Capability.FLASHLIGHT_ON
                check(p.capability in setOf(LocalBrainContract.Capability.FLASHLIGHT_ON,
                    LocalBrainContract.Capability.FLASHLIGHT_OFF) &&
                    p.slots.enabled == enabled &&
                    target.key == "device.flashlight.enabled" &&
                    target.value == enabled.toString()) { "INVALID_FLASHLIGHT_BINDING" }
                val observed = world.observations.singleOrNull {
                    it.fact.key == target.key
                }?.fact?.value
                check(observed == "true" || observed == "false") { "MISSING_FLASHLIGHT_STATE" }
                Core.Capability("device.flashlight.set",
                    setOf(Core.Fact(target.key, observed ?: error("MISSING_FLASHLIGHT_STATE"))),
                    setOf(target),setOf(target.key)) to Action.SetFlashlight(enabled)
            }
            else -> error("UNSUPPORTED_BINDING")
        }
        check(isActive()) { "CANCELLED" }
        val result = Handoff.inspectReadOnly(Handoff.Inspection(
            taskId, expectedEpoch, currentEpoch, Core.Goal(setOf(target)),
            world, world, listOf(Handoff.Binding(capability, action)), nowMs
        ))
        check(isActive()) { "CANCELLED" }
        // RequiresNativeGate is ONLY a candidate for independent native checks.
        check(result is Handoff.Verdict.RequiresNativeGate &&
            !result.authorityGranted && !result.deviceEffectVerified &&
            !result.nativeConfirmationSatisfied) { "HANDOFF_REJECTED" }
        result
    }

}

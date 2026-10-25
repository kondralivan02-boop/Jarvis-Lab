package io.jarvis.mobile.agent.runtime

import android.content.Context
import io.jarvis.mobile.BuildConfig
import io.jarvis.mobile.agent.*
import io.jarvis.mobile.agent.runtime.cognitive.CognitiveAndroidVolumeObservation as Native
import io.jarvis.mobile.agent.runtime.cognitive.CognitiveStepHandoff as Handoff
import io.jarvis.mobile.agent.runtime.cognitive.CognitiveClosedLoop as Loop
import io.jarvis.mobile.agent.runtime.cognitive.GoalReasoningCore as Core
import java.util.concurrent.atomic.AtomicLong

/** Lab-only process opt-in. Suggestions go back to the EXISTING orchestrator. */
object CognitiveRuntimeFeature {
    @Volatile private var app: Context? = null
    @Volatile private var optedIn = false
    private val generation = AtomicLong()
    fun initialize(context: Context) { app = context.applicationContext }
    fun enabled() = BuildConfig.APPLICATION_ID == "io.jarvis.mobile.lab" &&
        BuildConfig.COGNITIVE_RUNTIME_ENABLED && optedIn
    fun setEnabled(value: Boolean) { optedIn = value; generation.incrementAndGet() }
    fun stamp() = generation.get()
    fun current(stamp: Long) = enabled() && generation.get() == stamp
    fun policy() = AgentExecutionPolicy.forLab(BuildConfig.APPLICATION_ID, enabled())
    fun finish(source: CognitivePlanSource, outcome: AgentOrchestrator.Outcome) {
        val id = source.taskId
        val sampledEpoch = AgentCommandCancellation.snapshot()
        val sourceActive = source.active()
        val cancelled = outcome.results.any { it.startsWith("CANCELLED") }
        val goalObserved = outcome.results.lastOrNull() == "GOAL_OBSERVED_UNATTRIBUTED"
        // Recheck STOP and write the ledger in one ordered section. A cached
        // active=true must not win over a STOP completed before this commit.
        AgentCommandCancellation.withFinalizationEpoch { currentEpoch ->
            when {
                !sourceActive || currentEpoch != sampledEpoch || cancelled -> TaskEvidenceLedger.cancelled(id)
                goalObserved -> TaskEvidenceLedger.modelReturned(id)
                outcome.pendingConfirmation != null -> TaskEvidenceLedger.pendingConfirmation(id)
                (TaskEvidenceLedger.get(id)?.actionReceipts?.failed ?: 0) > 0 -> TaskEvidenceLedger.failed(id)
                else -> TaskEvidenceLedger.blocked(id)
            }
        }
    }
    fun match(command: String): LocalCommandRouter.Match? {
        val captured = stamp()
        if (!current(captured)) return null
        val match = Regex("громкость ([0-9]{1,3}) процентов").matchEntire(command.trim().lowercase()) ?: return null
        val percent = match.groupValues[1].toInt().takeIf { it in 0..100 } ?: return null
        if (!current(captured)) return null
        return LocalCommandRouter.Match(Action.SetVolume(percent), "Целевая громкость наблюдается.", captured)
    }
    fun create(action: Action, taskId: Long, epoch: Long): CognitivePlanSource? {
        if (!enabled() || action !is Action.SetVolume) return null
        check(AgentExecutionGate.isBusy()) { "COGNITIVE_EXECUTION_GATE_REQUIRED" }
        val context = checkNotNull(app) { "COGNITIVE_CONTEXT_UNAVAILABLE" }
        val ownGeneration = stamp()
        return object : CognitivePlanSource {
            override val taskId = taskId
            private var last: Native.Preview? = null
            private var suggested: Action? = null
            override fun active() = current(ownGeneration) && AgentCommandCancellation.isActive(epoch)
            override fun next(): CognitivePlanSource.Decision {
                check(active())
                val sample = Native.inspectReadOnly(context, taskId, epoch, action.percent).getOrThrow()
                check(active())
                val snapshot = checkNotNull(Loop.inspectSnapshot(Loop.Snapshot(sample.captureId,
                    sample.capturedAtMs, mapOf("audio.media.volume.index" to sample.actualIndex.toString(),
                        "audio.media.volume.max" to sample.maximum.toString()))))
                if (sample.actualIndex == sample.targetIndex) return CognitivePlanSource.Decision.GoalObserved
                // Rolling horizon: one physical index towards the original fixed goal.
                val nextIndex = sample.actualIndex + if (sample.targetIndex > sample.actualIndex) 1 else -1
                val percent = kotlin.math.ceil(nextIndex * 100.0 / sample.maximum).toInt()
                if (percent !in 0..100 || sample.maximum * percent.toLong() / 100 != nextIndex.toLong())
                    return CognitivePlanSource.Decision.Stop("UNREPRESENTABLE_VOLUME_STEP")
                val key = "audio.media.volume.index"
                val desired = Core.Fact(key, nextIndex.toString())
                // These facts come only from the private native reader above, never a
                // caller enum, CELL, shadow proposal or model-provided snapshot.
                val world = Core.World(snapshot.epoch, snapshot.facts.map { (k, v) ->
                    Core.Observation(Core.Fact(k, v), snapshot.capturedAtMs, Core.Source.DEVICE_ADAPTER)
                })
                val capability = Core.Capability("audio.media.set_volume",
                    world.observations.map { it.fact }.toSet(), setOf(desired), setOf(key))
                val candidate = Handoff.inspectReadOnly(Handoff.Inspection(taskId, epoch,
                    AgentCommandCancellation.snapshot(), Core.Goal(setOf(desired)), world, world,
                    listOf(Handoff.Binding(capability, Action.SetVolume(percent))), snapshot.capturedAtMs))
                check(candidate is Handoff.Verdict.RequiresNativeGate && !candidate.authorityGranted &&
                    !candidate.nativeConfirmationSatisfied && !candidate.deviceEffectVerified)
                last = sample; suggested = candidate.action
                return CognitivePlanSource.Decision.Step(candidate.action, snapshot.facts.toString())
            }
            override fun stillCurrent(action: Action): Boolean {
                if (!active() || action != suggested) return false
                val before = last ?: return false
                val fresh = Native.readback(context, before).getOrThrow()
                return active() && fresh.captureId > before.captureId &&
                    fresh.actualIndex == before.actualIndex && fresh.maximum == before.maximum &&
                    fresh.capturedAtMs - before.capturedAtMs in 0..5000
            }
        }
    }
}

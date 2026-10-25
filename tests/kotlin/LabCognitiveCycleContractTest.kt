package io.jarvis.mobile.agent.runtime.cognitive

import io.jarvis.mobile.agent.runtime.TaskContext
import io.jarvis.mobile.agent.runtime.cognitive.GoalReasoningCore as Core

/**
 * HOST CONTRACT TEST, not a running Jarvis feature. Structured speech meaning
 * and device observations are test fixtures. No model, voice, CELL, Android,
 * owner gate, native dispatch, action receipt or real-world success is tested.
 */
fun main() {
    var checks = 0
    fun verify(ok: Boolean, label: String) { check(ok) { label }; checks++ }

    data class Meaning(val anchor: TaskContext.Task, val revision: Long, val downSteps: Int?,
                       val unrepresented: Boolean = false)
    data class Volume(val capture: Long, val atMs: Long, val index: Int, val max: Int)
    data class Hypothesis(val taskId: Long, val revision: Long, val capture: Long, val target: Int,
                          val symbolic: Core.Proposal.Plan) {
        val authorityGranted: Boolean get() = false
        val deviceEffectVerified: Boolean get() = false
    }

    fun clarify(frame: Meaning, steps: Int, epoch: Long): Meaning? =
        if (epoch != frame.anchor.cancellationEpoch || !TaskContext.isFresh(frame.anchor) ||
            frame.unrepresented || steps !in 1..10) null
        else frame.copy(revision = frame.revision + 1, downSteps = steps)

    fun inspect(frame: Meaning, volume: Volume, epoch: Long, now: Long): Pair<Meaning, Hypothesis>? {
        if (epoch != frame.anchor.cancellationEpoch || !TaskContext.isFresh(frame.anchor) ||
            frame.unrepresented || frame.downSteps == null || volume.capture <= 0 ||
            volume.max !in 1..100 || volume.index !in 0..volume.max ||
            volume.atMs !in 0..now || now - volume.atMs > 5_000L) return null
        val newFrame = frame.copy(revision = frame.revision + 1)
        val key = "audio.media.volume.index"
        val fact = Core.Fact(key, volume.index.toString())
        val max = Core.Fact("audio.media.volume.max", volume.max.toString())
        val target = (volume.index - frame.downSteps).coerceAtLeast(0)
        val desired = Core.Fact(key, target.toString())
        val world = Core.World(volume.capture, listOf(
            Core.Observation(fact, volume.atMs, Core.Source.DEVICE_ADAPTER),
            Core.Observation(max, volume.atMs, Core.Source.DEVICE_ADAPTER)
        ))
        val cap = Core.Capability("audio.media.set_volume", setOf(fact, max), setOf(desired), setOf(key))
        val symbolic = Core.propose(Core.Goal(setOf(desired)), world, listOf(cap), now,
            maxAgeMs = 5_000, maxSteps = 1) as? Core.Proposal.Plan ?: return null
        return newFrame to Hypothesis(frame.anchor.taskId, newFrame.revision, volume.capture, target, symbolic)
    }

    fun readback(frame: Meaning, candidate: Hypothesis, observed: Volume, epoch: Long, now: Long): String {
        if (epoch != frame.anchor.cancellationEpoch || !TaskContext.isFresh(frame.anchor)) return "CANCELLED"
        if (candidate.taskId != frame.anchor.taskId || candidate.revision != frame.revision)
            return "STALE_TASK_REVISION"
        if (observed.capture <= candidate.capture || observed.atMs !in 0..now ||
            now - observed.atMs > 5_000) return "STALE_READBACK"
        // A matching caller-supplied fixture is NOT an Android-verified action.
        return if (observed.index == candidate.target) "UNVERIFIED_MATCH" else "UNVERIFIED_MISMATCH"
    }

    val epoch = 9L
    val opened = TaskContext.begin(epoch)
    val queued = requireNotNull(TaskContext.advance(opened, TaskContext.Stage.QUEUED))
    val inspecting = requireNotNull(TaskContext.advance(queued, TaskContext.Stage.INSPECTING))
    val initial = Meaning(inspecting, revision = 1L, downSteps = null)
    verify(!initial.anchor.authorityGranted && !TaskContext.authorityFor(opened.taskId),
        "shadow task never grants native authority")
    verify(initial.downSteps == null, "first utterance leaves required quantity unknown")
    verify(inspect(initial, Volume(11, 1_000, 8, 15), epoch, 1_100) == null,
        "missing quantity must not default to one")
    verify(clarify(initial, 0, epoch) == null, "zero quantity rejected")
    verify(clarify(initial, 2, epoch + 1) == null, "clarification after STOP epoch rejected")
    val amended = requireNotNull(clarify(initial, 2, epoch))
    verify(amended.anchor.taskId == initial.anchor.taskId && amended.revision > initial.revision,
        "second turn keeps the same task identity and advances fixture revision")
    verify(amended.downSteps == 2, "quantity is retained exactly")

    val (firstFrame, first) = requireNotNull(inspect(amended, Volume(11, 1_000, 8, 15), epoch, 1_100))
    verify(first.target == 6 && first.symbolic.steps.single().capabilityId == "audio.media.set_volume",
        "existing GoalReasoningCore proposes an exact two-step target")
    verify(!first.authorityGranted && !first.deviceEffectVerified && first.symbolic.requiresIndependentVerification,
        "symbolic goal does not grant execution or proof")

    // Independent app changes media volume while the task is waiting.
    val (updated, second) = requireNotNull(inspect(firstFrame, Volume(12, 1_200, 5, 15), epoch, 1_250))
    verify(second.target == 3 && updated.revision > firstFrame.revision,
        "new observation changes target and revision")
    verify(readback(updated, first, Volume(13, 1_350, 3, 15), epoch, 1_400) == "STALE_TASK_REVISION",
        "old proposal cannot be revived by a matching readback")
    verify(readback(updated, second, Volume(13, 1_350, 3, 15), epoch, 1_400) == "UNVERIFIED_MATCH",
        "matching fixture is not confirmed device execution")
    verify(readback(updated, second, Volume(14, 1_350, 4, 15), epoch, 1_400) == "UNVERIFIED_MISMATCH",
        "mismatching readback does not claim success")
    verify(readback(updated, second, Volume(12, 1_200, 3, 15), epoch, 1_400) == "STALE_READBACK",
        "readback must be newer than candidate observation")
    verify(readback(updated, second, Volume(13, 1_350, 3, 15), epoch + 1, 1_400) == "CANCELLED",
        "STOP epoch blocks readback acceptance")
    verify(inspect(updated, Volume(12, 1_200, 5, 15), epoch, 10_000) == null,
        "expired observation is not current state")
    verify(inspect(updated.copy(unrepresented = true), Volume(14, 1_350, 5, 15), epoch, 1_400) == null,
        "unrepresented modifier blocks proposal")
    verify(inspect(updated, Volume(14, 1_350, 5, 15), epoch + 1, 1_400) == null,
        "STOP epoch blocks new planning")
    // At already-minimum volume, existing core returns AlreadyObserved, not a plan.
    verify(inspect(updated, Volume(15, 1_500, 0, 15), epoch, 1_550) == null,
        "already-at-boundary observation never creates a redundant action plan")
    // Do not publish a synthetic observation as a real device effect.
    verify(TaskContext.publish(inspecting, epoch)?.taskId == opened.taskId,
        "existing shadow context publishes only its same task id")
    val replacement = TaskContext.begin(epoch)
    verify(!TaskContext.isFresh(inspecting) && TaskContext.isFresh(replacement),
        "replaced request invalidates stale shadow work")
    verify(readback(updated, second, Volume(16, 1_600, 3, 15), epoch, 1_650) == "CANCELLED",
        "replaced context invalidates fake evidence")
    TaskContext.invalidateAll()
    verify(TaskContext.current() == null && !TaskContext.authorityFor(opened.taskId),
        "cleanup leaves no task or restored permission")
    println("LAB COGNITIVE CONTRACT GATE: $checks/$checks PASS; fixture_only; native_dispatch=OFF")
}

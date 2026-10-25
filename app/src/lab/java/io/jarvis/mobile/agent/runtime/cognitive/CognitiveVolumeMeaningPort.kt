package io.jarvis.mobile.agent.runtime.cognitive

/**
 * Stage C: narrow, read-only grounding of structured *user* meaning.
 * The shape mirrors TaskContext.Meaning from the pinned shadow experiment.
 * An Android observation source label is caller-declared, NOT attestation.
 * No provider, memory, neural model, OwnerGate or Android executor is called.
 */
object CognitiveVolumeMeaningPort {
    const val LIVE_INTEGRATION_ENABLED: Boolean = false
    fun runtimeEntry(): Verdict = Verdict.Disabled

    data class MeaningFields(
        val downSteps: Int?,
        val conditions: List<String>,
        val negations: Set<String>,
        val order: List<String>,
        val unsupported: Set<String>
    )

    data class LiveState(
        val active: Boolean,
        val cancellationEpoch: Long,
        val sessionGeneration: Long,
        val requestGeneration: Long,
        val meaningRevision: Long
    )

    data class Input(
        val continuity: TaskContinuityBridge.Verdict.Continuity,
        val meaning: MeaningFields,
        val world: GoalReasoningCore.World,
        val nowMs: Long,
        val current: LiveState
    )

    enum class Rejection {
        STALE_TASK, NON_USER_MEANING, MISSING_QUANTITY, UNSUPPORTED_MEANING,
        UNRESOLVED_CONSTRAINTS, STALE_OR_UNTRUSTED_WORLD, INVALID_VOLUME_WORLD
    }

    sealed interface Verdict {
        data object Disabled : Verdict
        data class Rejected(val reason: Rejection) : Verdict
        /** Symbolic candidate only; the observed label and meaning are not authenticated. */
        class Candidate internal constructor(
            val goal: GoalReasoningCore.Goal,
            val capability: GoalReasoningCore.Capability,
            val worldEpoch: Long,
            val shadowTaskId: Long,
            val meaningRevision: Long
        ) : Verdict {
            val authorityGranted: Boolean = false
            val deviceEffectVerified: Boolean = false
            val taskCompleted: Boolean = false
        }
    }

    private const val INDEX = "audio.media.volume.index"
    private const val MAXIMUM = "audio.media.volume.max"
    private const val MAX_AGE_MS = 5_000L
    private const val MAX_WORLD_OBSERVATIONS = 64

    /** Fail closed when any condition, negation, ordering or unsupported term is not grounded. */
    fun inspect(input: Input): Verdict {
        val c = input.continuity
        val live = input.current
        if (c.handoffIfCurrent(live.active, live.cancellationEpoch, live.sessionGeneration,
                live.requestGeneration, live.meaningRevision) == null)
            return Verdict.Rejected(Rejection.STALE_TASK)
        if (c.meaningOrigin != TaskContinuityBridge.MeaningOrigin.USER_TURN)
            return Verdict.Rejected(Rejection.NON_USER_MEANING)
        val meaning = input.meaning
        if (meaning.unsupported.isNotEmpty())
            return Verdict.Rejected(Rejection.UNSUPPORTED_MEANING)
        if (meaning.conditions.isNotEmpty() || meaning.negations.isNotEmpty() || meaning.order.isNotEmpty())
            return Verdict.Rejected(Rejection.UNRESOLVED_CONSTRAINTS)
        val steps = meaning.downSteps
        if (steps == null || steps !in 1..10)
            return Verdict.Rejected(Rejection.MISSING_QUANTITY)
        val now = input.nowMs
        // World.init only validates a caller-owned list at construction time.
        // Keep reads bounded and reject changes observed across two passes.
        // This is consistency checking, not an atomic device-state snapshot.
        val source = input.world.observations
        val observations = try {
            val count = source.size
            if (count !in 1..MAX_WORLD_OBSERVATIONS)
                return Verdict.Rejected(Rejection.STALE_OR_UNTRUSTED_WORLD)
            val snapshot = ArrayList<GoalReasoningCore.Observation>(count)
            for (index in 0 until count) snapshot.add(source[index])
            if (source.size != count)
                return Verdict.Rejected(Rejection.STALE_OR_UNTRUSTED_WORLD)
            for (index in 0 until count) {
                if (source[index] != snapshot[index])
                    return Verdict.Rejected(Rejection.STALE_OR_UNTRUSTED_WORLD)
            }
            if (source.size != count)
                return Verdict.Rejected(Rejection.STALE_OR_UNTRUSTED_WORLD)
            snapshot
        } catch (_: ConcurrentModificationException) {
            return Verdict.Rejected(Rejection.STALE_OR_UNTRUSTED_WORLD)
        } catch (_: IndexOutOfBoundsException) {
            return Verdict.Rejected(Rejection.STALE_OR_UNTRUSTED_WORLD)
        }
        if (now < 0L || observations.any {
                it.source != GoalReasoningCore.Source.DEVICE_ADAPTER ||
                    it.timestampMs < 0L || it.timestampMs > now || now - it.timestampMs > MAX_AGE_MS
            }) return Verdict.Rejected(Rejection.STALE_OR_UNTRUSTED_WORLD)
        // Only one observation for each required value; no conflict resolution by guessing.
        val byKey = observations.groupBy { it.fact.key }
        val current = byKey[INDEX]?.singleOrNull()?.fact?.value?.toIntOrNull()
        val maximum = byKey[MAXIMUM]?.singleOrNull()?.fact?.value?.toIntOrNull()
        if (byKey.any { (_, v) -> v.map { it.fact.value }.distinct().size != 1 } ||
            current == null || maximum == null || maximum !in 1..100 || current !in 0..maximum)
            return Verdict.Rejected(Rejection.INVALID_VOLUME_WORLD)
        val desired = GoalReasoningCore.Fact(INDEX, (current - steps).coerceAtLeast(0).toString())
        return Verdict.Candidate(
            goal = GoalReasoningCore.Goal(setOf(desired)),
            capability = GoalReasoningCore.Capability(
                id = "audio.media.set_volume",
                requires = setOf(GoalReasoningCore.Fact(INDEX, current.toString()),
                    GoalReasoningCore.Fact(MAXIMUM, maximum.toString())),
                predicts = setOf(desired),
                mutatesKeys = setOf(INDEX)
            ),
            worldEpoch = input.world.epoch,
            shadowTaskId = c.shadow.taskId,
            meaningRevision = c.shadow.meaningRevision
        )
    }
}

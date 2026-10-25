package io.jarvis.mobile.agent.runtime.cognitive

import io.jarvis.mobile.agent.runtime.TaskContext

/**
 * Stage-C-only source binding: the current TaskContext meaning, not a caller's
 * separately reconstructed MeaningFields, feeds the existing volume meaning port.
 * No Android dispatch, memory access, permission, or production runtime entry.
 * The resulting candidate is still untrusted and requires native revalidation.
 */
object CognitiveMeaningSnapshotBridge {
    const val LIVE_INTEGRATION_ENABLED = false
    fun runtimeEntry(): CognitiveVolumeMeaningPort.Verdict = CognitiveVolumeMeaningPort.Verdict.Disabled

    fun inspectCurrent(
        continuity: TaskContinuityBridge.Verdict.Continuity,
        token: TaskContext.MeaningToken,
        world: GoalReasoningCore.World,
        nowMs: Long,
        current: CognitiveVolumeMeaningPort.LiveState
    ): CognitiveVolumeMeaningPort.Verdict {
        val rejectStale = CognitiveVolumeMeaningPort.Verdict.Rejected(
            CognitiveVolumeMeaningPort.Rejection.STALE_TASK)
        val shadow = continuity.shadow
        if (token.taskId != shadow.taskId ||
            token.generation != shadow.requestGeneration ||
            token.epoch != shadow.cancellationEpoch ||
            token.revision != shadow.meaningRevision ||
            current.meaningRevision != token.revision ||
            continuity.handoffIfCurrent(current.active, current.cancellationEpoch,
                current.sessionGeneration, current.requestGeneration,
                current.meaningRevision) == null) return rejectStale

        if (continuity.meaningOrigin != TaskContinuityBridge.MeaningOrigin.USER_TURN)
            return CognitiveVolumeMeaningPort.Verdict.Rejected(
                CognitiveVolumeMeaningPort.Rejection.NON_USER_MEANING)
        val snapshot = TaskContext.meaning(token, current.cancellationEpoch) ?: return rejectStale
        if (snapshot.turns.isEmpty() || snapshot.turns.any { it.origin != TaskContext.Origin.USER_TURN })
            return CognitiveVolumeMeaningPort.Verdict.Rejected(
                CognitiveVolumeMeaningPort.Rejection.NON_USER_MEANING)
        val m = snapshot.meaning
        val candidate = CognitiveVolumeMeaningPort.inspect(CognitiveVolumeMeaningPort.Input(
            continuity = continuity,
            meaning = CognitiveVolumeMeaningPort.MeaningFields(
                m.downSteps, m.conditions, m.negations, m.order, m.unsupported),
            world = world, nowMs = nowMs, current = current
        ))
        // A clarification, STOP or superseding task during inspection invalidates
        // even a read-only candidate. A subsequent native gate must recheck again.
        if (TaskContext.meaning(token, current.cancellationEpoch) !== snapshot ||
            continuity.handoffIfCurrent(current.active, current.cancellationEpoch,
                current.sessionGeneration, current.requestGeneration,
                current.meaningRevision) == null) return rejectStale
        return candidate
    }
}

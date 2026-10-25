package io.jarvis.mobile.agent.runtime

import io.jarvis.mobile.agent.Action
import io.jarvis.mobile.agent.AgentOrchestrator
import io.jarvis.mobile.agent.LocalCommandRouter
import io.jarvis.mobile.diagnostics.OpenAiCommandMetrics
import io.jarvis.mobile.openai.OpenAiSession
import io.jarvis.mobile.storage.ConversationStore
import java.util.concurrent.atomic.AtomicReference

/**
 * Shared command path for UI and voice. Stage 1 does not persist tasks;
 * lifecycle, cancellation, and Android execution gates remain in the callers.
 */
object AgentRuntime {
    data class LocalOutcome(
        val result: Result<String>,
        val reply: String,
        val evidence: io.jarvis.mobile.diagnostics.VoiceTaskTrace.Evidence
    )

    private val state = AtomicReference(AgentState())
    private val cognitiveTaskIds = java.util.concurrent.atomic.AtomicLong(1_000_000_000L)

    /**
     * Э2.5: production TaskStateSource lives privately inside CognitiveShadowPort.
     * AgentRuntime refuses to observe unless the production engine still reports
     * runtime-owned identity (not merely hasTaskStateSource).
     */
    private fun rejectUnlessRuntimeTaskSourceBound(): CognitiveShadowPort.Observation.Rejected? {
        if (!CognitiveShadowPort.isRuntimeTaskSourceBound()) {
            return CognitiveShadowPort.Observation.Rejected("TASK_SOURCE_NOT_RUNTIME_BOUND")
        }
        return null
    }

    /** Existing Android routes only. Experimental CG-03 capabilities remain OFF. */
    private fun stagedInLab() = io.jarvis.mobile.BuildConfig.APPLICATION_ID.endsWith(".lab") &&
        io.jarvis.mobile.BuildConfig.TASK_FLOW_ENABLED

    private fun stageEvidence(evidence: io.jarvis.mobile.diagnostics.VoiceTaskTrace.Evidence): TaskFlowCoordinator.Evidence =
        when (evidence) {
            io.jarvis.mobile.diagnostics.VoiceTaskTrace.Evidence.STATE_CONFIRMED ->
                TaskFlowCoordinator.Evidence.CONFIRMED_BY_EXISTING_VERIFIER
            io.jarvis.mobile.diagnostics.VoiceTaskTrace.Evidence.BLOCKED -> TaskFlowCoordinator.Evidence.BLOCKED
            io.jarvis.mobile.diagnostics.VoiceTaskTrace.Evidence.FAILED -> TaskFlowCoordinator.Evidence.FAILED
            io.jarvis.mobile.diagnostics.VoiceTaskTrace.Evidence.CANCELLED -> TaskFlowCoordinator.Evidence.CANCELLED
            else -> TaskFlowCoordinator.Evidence.UNVERIFIED
        }

    private fun stoppedResult(stopped: TaskFlowCoordinator.Outcome.Stopped): Result<String> =
        if (stopped.reason == TaskFlowCoordinator.Stop.CANCELLED)
            Result.failure(java.util.concurrent.CancellationException("Task cancelled; native side effect may have started=" + stopped.dispatchMayHaveHappened))
        else Result.failure(SecurityException("Task preflight stopped: " + stopped.reason.name))

    fun snapshot(): AgentState = state.get()

    /** Explicit shadow connector; no automatic text parsing, routing or Android dispatch. */
    fun beginShadowMeaning(task: TaskContext.Task, meaning: TaskContext.Meaning,
        turn: TaskContext.Turn): TaskContext.MeaningSnapshot? {
        if (!io.jarvis.mobile.BuildConfig.APPLICATION_ID.endsWith(".lab") ||
            !LocalBrainShadowObserver.enabled()) return null
        val epoch = io.jarvis.mobile.agent.AgentCommandCancellation.snapshot()
        val result = TaskContext.beginMeaning(task, meaning, turn, epoch) ?: return null
        val fresh = result.takeIf { LocalBrainShadowObserver.enabled() &&
            io.jarvis.mobile.agent.AgentCommandCancellation.isActive(epoch) &&
            TaskContext.isMeaningFresh(it.token, epoch) } ?: return null
        // Э2.1: observe existing structured meaning only — never parse command text.
        if (fresh.meaning.downSteps != null && CognitiveShadowPort.enabled()) {
            observeExistingStructuredVolumeMeaning(
                volumeIndex = null, volumeMax = null, shouldContinue = { true }
            )
        }
        return fresh
    }

    fun clarifyShadowMeaning(token: TaskContext.MeaningToken, downSteps: Int,
        turn: TaskContext.Turn): TaskContext.MeaningSnapshot? {
        if (!io.jarvis.mobile.BuildConfig.APPLICATION_ID.endsWith(".lab") ||
            !LocalBrainShadowObserver.enabled()) return null
        val epoch = io.jarvis.mobile.agent.AgentCommandCancellation.snapshot()
        val result = TaskContext.clarifyMeaning(token, downSteps, turn, epoch) ?: return null
        val fresh = result.takeIf { LocalBrainShadowObserver.enabled() &&
            io.jarvis.mobile.agent.AgentCommandCancellation.isActive(epoch) &&
            TaskContext.isMeaningFresh(it.token, epoch) } ?: return null
        if (fresh.meaning.downSteps != null && CognitiveShadowPort.enabled()) {
            observeExistingStructuredVolumeMeaning(
                volumeIndex = null, volumeMax = null, shouldContinue = { true }
            )
        }
        return fresh
    }

    fun matchLocal(command: String, hasAttachment: Boolean = false, observeShadow: Boolean = true): LocalCommandRouter.Match? {
        if (hasAttachment) return null
        val epoch = io.jarvis.mobile.agent.AgentCommandCancellation.snapshot()
        // Read-only shadow only. When a sink is installed, the observer opens a
        // TaskContext whose taskId is not this cancellation epoch and is not an
        // Android observation number. The shadow result cannot select the route.
        if (observeShadow) LocalBrainShadowObserver.observe(command, epoch) {
            io.jarvis.mobile.agent.AgentCommandCancellation.isActive(epoch)
        }
        // Cognitive Core shadow (Э2.1): OFF unless adapter installed. Never builds
        // meaning from [command] text. Only observes an already-structured TaskContext
        // meaning (e.g. after beginShadowMeaning/clarify). Cannot select this route.
        if (observeShadow && CognitiveShadowPort.enabled()) {
            observeExistingStructuredVolumeMeaning(
                volumeIndex = null, volumeMax = null, shouldContinue = {
                    io.jarvis.mobile.agent.AgentCommandCancellation.isActive(epoch)
                }
            )
        }
        // The hypothesis is deliberately NOT used to choose this route.
        return CognitiveRuntimeFeature.match(command) ?: LocalCommandRouter.match(command)
    }

    /**
     * Э2.1: observe the **existing** TaskContext task + meaning. Does not call
     * [TaskContext.begin] or [TaskContext.cancel]. Without a live structured
     * volume meaning (downSteps), returns [CognitiveShadowPort.Observation.Skipped].
     * Optional [volumeIndex]/[volumeMax] are **caller-supplied volume hints**:
     * [callerSuppliedVolumeHint]=true → always SYNTHETIC_DIAGNOSTIC / factEligible=false
     * and may only tighten verify (e.g. forbid DEVICE_ADAPTER_CLAIM). Volume
     * STALE_VOLUME / VOLUME_SOURCE_REPLACED still apply. Without hints, volume
     * comes from the trusted-currency sample (Android read or diagnostic provider).
     */
    fun observeExistingStructuredVolumeMeaning(
        volumeIndex: Int?,
        volumeMax: Int?,
        originUserTurn: Boolean = true,
        shouldContinue: () -> Boolean = { true }
    ): CognitiveShadowPort.Observation {
        if (!CognitiveShadowPort.enabled()) return CognitiveShadowPort.Observation.Disabled
        if (!originUserTurn) return CognitiveShadowPort.Observation.Rejected("NON_USER_ORIGIN")
        val epoch = io.jarvis.mobile.agent.AgentCommandCancellation.snapshot()
        if (!io.jarvis.mobile.agent.AgentCommandCancellation.isActive(epoch) || !shouldContinue()) {
            return CognitiveShadowPort.Observation.Rejected("CANCELLED_BEFORE")
        }
        return runCatching {
            val task = TaskContext.current()
                ?: return@runCatching CognitiveShadowPort.Observation.Skipped
            if (!TaskContext.isFresh(task)) {
                return@runCatching CognitiveShadowPort.Observation.Rejected("STALE_TASK")
            }
            val snap = TaskContext.currentMeaningIfFresh(epoch)
                ?: return@runCatching CognitiveShadowPort.Observation.Skipped
            val steps = snap.meaning.downSteps
                ?: return@runCatching CognitiveShadowPort.Observation.Skipped
            if (snap.turns.any { it.origin != TaskContext.Origin.USER_TURN }) {
                return@runCatching CognitiveShadowPort.Observation.Rejected("NON_USER_ORIGIN")
            }
            // Э2.5: identity check — never accept a foreign/mutated production source.
            rejectUnlessRuntimeTaskSourceBound()?.let { return@runCatching it }
            val hintIndex = volumeIndex
            val hintMax = volumeMax
            val callerVolumeHint = hintIndex != null && hintMax != null
            val preCurrency = CognitiveShadowPort.sampleTrustedCurrency()
                ?: return@runCatching CognitiveShadowPort.Observation.Rejected("UNAVAILABLE_TASK_STATE")
            preCurrency.requireComplete()?.let {
                return@runCatching CognitiveShadowPort.Observation.Rejected(it)
            }
            val facts = when {
                hintIndex != null && hintMax != null -> hintIndex to hintMax
                else -> {
                    val idx = preCurrency.volumeIndex
                    val mx = preCurrency.volumeMax
                    if (idx != null && mx != null) idx to mx else null
                }
            }
            val index = facts?.first
            val max = facts?.second
            if (index == null || max == null || max <= 0 || index !in 0..max) {
                // Structured meaning exists, but no volume world provider/facts.
                // Do not invent device observations from free text.
                return@runCatching CognitiveShadowPort.Observation.Skipped
            }
            val volume = CognitiveShadowPort.VolumeHint(steps, index, max)
            // Per-call liveness stays on this observation's stillActive only.
            CognitiveShadowPort.observe(
                CognitiveShadowPort.Request(
                    currency = preCurrency,
                    volume = volume,
                    originUserTurn = true,
                    callerSuppliedVolumeHint = callerVolumeHint
                )
            ) {
                io.jarvis.mobile.agent.AgentCommandCancellation.isActive(task.cancellationEpoch) &&
                    shouldContinue() &&
                    TaskContext.isFresh(task) &&
                    TaskContext.isMeaningFresh(snap.token, task.cancellationEpoch)
            }
        }.getOrElse { CognitiveShadowPort.Observation.Rejected("RUNTIME_ERROR") }
    }

    /**
     * Diagnostic helper: caller must already own a live TaskContext meaning.
     * Prefer [observeExistingStructuredVolumeMeaning]. Kept name for Lab UI scripts.
     */
    fun observeCognitiveVolumeShadow(
        volume: CognitiveShadowPort.VolumeHint,
        originUserTurn: Boolean = true,
        shouldContinue: () -> Boolean = { true }
    ): CognitiveShadowPort.Observation =
        observeExistingStructuredVolumeMeaning(
            volumeIndex = volume.volumeIndex,
            volumeMax = volume.volumeMax,
            originUserTurn = originUserTurn,
            shouldContinue = shouldContinue
        )

    fun confirm(
        orchestrator: AgentOrchestrator,
        action: Action,
        allowAndroidActions: Boolean,
        confirmationTicket: io.jarvis.mobile.agent.ConfirmationTicketGate.Ticket
    ): Result<String> {
        val dispatch = {
            orchestrator.executeConfirmed(
                action, allowAndroidActions,
                cameraCaptureConfirmed = confirmationTicket.cameraCaptureAuthorized,
                confirmationTicket = confirmationTicket,
                expectedEpoch = confirmationTicket.cancellationEpoch
            )
        }
        val result = if (stagedInLab()) {
            when (val stage = TaskFlowCoordinator.run(
                request = TaskFlowCoordinator.Request(TaskFlowCoordinator.Route.CONFIRMED_ACTION, confirmationTicket.cancellationEpoch),
                currentEpoch = io.jarvis.mobile.agent.AgentCommandCancellation::snapshot,
                isActive = { true },
                preflight = { if (allowAndroidActions) TaskFlowCoordinator.Preflight.ALLOW else TaskFlowCoordinator.Preflight.BLOCK },
                dispatch = dispatch,
                verify = { stageEvidence(CompletionVerifier.local(action, it, "Результат подтверждён").evidence) }
            )) {
                is TaskFlowCoordinator.Outcome.Delivered -> stage.value
                is TaskFlowCoordinator.Outcome.Stopped -> stoppedResult(stage)
            }
        } else dispatch()
        if (io.jarvis.mobile.agent.AgentCommandCancellation.isActive(confirmationTicket.cancellationEpoch)) {
            val verdict = CompletionVerifier.local(action, result, result.getOrDefault("Результат подтверждён"))
            io.jarvis.mobile.ui.RuntimePresentation.result(verdict.evidence, verdict.reply, confirmationTicket.cancellationEpoch)
        }
        publish(AgentEvent(AgentEvent.Kind.CONFIRM_ATTEMPTED, 0))
        return result
    }

    fun executeLocal(
        orchestrator: AgentOrchestrator,
        store: ConversationStore,
        command: String,
        match: LocalCommandRouter.Match,
        allowAndroidActions: Boolean,
        diagnosticVoiceTaskId: Long? = null,
        shouldContinue: () -> Boolean
    ): LocalOutcome {
        val presentationEpoch = io.jarvis.mobile.agent.AgentCommandCancellation.snapshot()
        // Check cancellation before dispatch, not only before publishing the result.
        if (!shouldContinue()) {
            val cancelled = Result.failure<String>(
                java.util.concurrent.CancellationException("Local command cancelled before dispatch")
            )
            val verdict = CompletionVerifier.local(match.action, cancelled, match.successReply)
            return LocalOutcome(cancelled, verdict.reply, verdict.evidence)
        }
        fun cancelledExperiment(): LocalOutcome {
            val cancelled = Result.failure<String>(java.util.concurrent.CancellationException("Cognitive opt-in generation changed"))
            val verdict = CompletionVerifier.local(match.action, cancelled, match.successReply)
            return LocalOutcome(cancelled, verdict.reply, verdict.evidence)
        }
        val experimentGeneration = match.cognitiveGeneration
        // The Lab generation belongs to this local match, not to a later opt-in.
        val taskActive = { shouldContinue() &&
            (experimentGeneration == null || CognitiveRuntimeFeature.current(experimentGeneration)) }
        if (experimentGeneration != null && !CognitiveRuntimeFeature.current(experimentGeneration)) return cancelledExperiment()
        io.jarvis.mobile.ui.RuntimePresentation.command(command, presentationEpoch, taskActive)
        val cognitive = if (experimentGeneration == null) null else CognitiveRuntimeFeature.create(match.action,
            diagnosticVoiceTaskId ?: cognitiveTaskIds.incrementAndGet(), presentationEpoch)
        if (experimentGeneration != null && (cognitive == null || !CognitiveRuntimeFeature.current(experimentGeneration))) return cancelledExperiment()
        val experimentalPolicy = CognitiveRuntimeFeature.policy()
        val dispatch = {
            if (cognitive == null) orchestrator.executeConfirmed(match.action, allowAndroidActions, expectedEpoch=presentationEpoch)
            else {
                val outcome = orchestrator.run(session = null, model = "", userText = command,
                    allowAndroidActions = allowAndroidActions, stepSource = cognitive,
                    diagnosticVoiceTaskId = diagnosticVoiceTaskId,
                    executionPolicy = experimentalPolicy, shouldContinue = taskActive)
                CognitiveRuntimeFeature.finish(cognitive, outcome)
                when {
                    !cognitive.active() || outcome.results.any { it.startsWith("CANCELLED") } ->
                        Result.failure(java.util.concurrent.CancellationException("Cognitive task cancelled"))
                    outcome.results.lastOrNull() == "GOAL_OBSERVED_UNATTRIBUTED" -> Result.success(outcome.reply)
                    outcome.results.lastOrNull() == "STOPPED: EXECUTION_FAILED" ->
                        Result.failure(IllegalStateException("Cognitive native action failed"))
                    else -> Result.failure(SecurityException(outcome.results.lastOrNull() ?: "COGNITIVE_STOPPED"))
                }
            }
        }
        val result = if (stagedInLab()) {
            when (val stage = TaskFlowCoordinator.run(
                request = TaskFlowCoordinator.Request(TaskFlowCoordinator.Route.LOCAL, presentationEpoch),
                currentEpoch = io.jarvis.mobile.agent.AgentCommandCancellation::snapshot,
                isActive = taskActive,
                preflight = { if (allowAndroidActions) TaskFlowCoordinator.Preflight.ALLOW else TaskFlowCoordinator.Preflight.BLOCK },
                dispatch = dispatch,
                verify = { stageEvidence(CompletionVerifier.local(match.action, it, match.successReply).evidence) }
            )) {
                is TaskFlowCoordinator.Outcome.Delivered -> stage.value
                is TaskFlowCoordinator.Outcome.Stopped -> stoppedResult(stage)
            }
        } else dispatch()
        val verdict = CompletionVerifier.local(match.action, result, match.successReply)
        val reply = if (cognitive != null && result.isSuccess) result.getOrThrow() else verdict.reply
        if (taskActive() && io.jarvis.mobile.agent.AgentCommandCancellation.isActive(presentationEpoch)) {
            io.jarvis.mobile.ui.RuntimePresentation.result(verdict.evidence, reply, presentationEpoch)
            OpenAiCommandMetrics.record(requestCount = 0, rateLimited = false)
            store.append("user", command)
            store.append("assistant", reply)
            publish(AgentEvent(AgentEvent.Kind.LOCAL_RETURNED, 0))
        }
        return LocalOutcome(result, reply, verdict.evidence)
    }

    fun plan(
        orchestrator: AgentOrchestrator,
        store: ConversationStore,
        session: OpenAiSession,
        model: String,
        command: String,
        allowAndroidActions: Boolean,
        attachmentName: String? = null,
        attachmentText: String? = null,
        attachmentImageDataUrls: List<String> = emptyList(),
        diagnosticVoiceTaskId: Long? = null,
        shouldContinue: () -> Boolean
    ): AgentOrchestrator.Outcome {
        val presentationEpoch = io.jarvis.mobile.agent.AgentCommandCancellation.snapshot()
        val experimentStamp = CognitiveRuntimeFeature.stamp()
        val experimentalPolicy = CognitiveRuntimeFeature.policy()
        val taskActive = { shouldContinue() && (!experimentalPolicy.expanded || CognitiveRuntimeFeature.current(experimentStamp)) }
        io.jarvis.mobile.ui.RuntimePresentation.command(command, presentationEpoch, taskActive)
        val dispatch = {
            orchestrator.run(
                session = session,
                model = model,
                userText = command,
                conversation = store.asPairs(16),
                allowAndroidActions = allowAndroidActions,
                attachmentName = attachmentName,
                attachmentText = attachmentText,
                attachmentImageDataUrls = attachmentImageDataUrls,
                shouldContinue = taskActive,
                executionPolicy = experimentalPolicy,
                diagnosticVoiceTaskId = diagnosticVoiceTaskId
            )
        }
        val outcome = if (stagedInLab()) {
            when (val stage = TaskFlowCoordinator.run(
                request = TaskFlowCoordinator.Request(TaskFlowCoordinator.Route.PLANNER, presentationEpoch),
                currentEpoch = io.jarvis.mobile.agent.AgentCommandCancellation::snapshot,
                isActive = taskActive,
                // Planning text is allowed without device-action authority;
                // each native action inside the existing planner still checks OwnerGate.
                preflight = { TaskFlowCoordinator.Preflight.ALLOW },
                dispatch = dispatch,
                verify = { if (it.pendingConfirmation != null) TaskFlowCoordinator.Evidence.AWAITING_CONFIRMATION
                    else TaskFlowCoordinator.Evidence.UNVERIFIED }
            )) {
                is TaskFlowCoordinator.Outcome.Delivered -> stage.value
                is TaskFlowCoordinator.Outcome.Stopped -> AgentOrchestrator.Outcome(
                    reply = "", results = listOf("TASK_STOPPED:" + stage.reason.name)
                )
            }
        } else dispatch()
        if (taskActive() && io.jarvis.mobile.agent.AgentCommandCancellation.isActive(presentationEpoch)) {
            if (outcome.pendingConfirmation != null) {
                io.jarvis.mobile.ui.RuntimePresentation.response(outcome.confirmationText ?: "Нужно подтверждение", presentationEpoch)
            } else if (outcome.results.isEmpty()) {
                io.jarvis.mobile.ui.RuntimePresentation.response(outcome.reply, presentationEpoch)
            } else {
                // Planner text is never evidence of Android success. Preserve typed local receipts;
                // aggregate cloud execution conservatively until every step has a verifier.
                io.jarvis.mobile.ui.RuntimePresentation.cloudResult(outcome.reply, outcome.results, presentationEpoch)
            }
            OpenAiCommandMetrics.record(
                requestCount = outcome.openAiRequestCount,
                rateLimited = outcome.results.any { it.startsWith("OPENAI_RATE_LIMIT:") }
            )
            val storedUser = if (attachmentName.isNullOrBlank()) {
                command
            } else {
                command + "\n[Вложение: " + attachmentName + "]"
            }
            store.append("user", storedUser)
            if (outcome.reply.isNotBlank()) store.append("assistant", outcome.reply)
            publish(AgentEvent(AgentEvent.Kind.PLANNER_RETURNED, outcome.openAiRequestCount))
        }
        return outcome
    }

    private fun publish(event: AgentEvent) {
        state.updateAndGet { current ->
            current.copy(sequence = current.sequence + 1L, lastEvent = event)
        }
    }
}

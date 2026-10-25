package io.jarvis.mobile.agent

import io.jarvis.mobile.openai.OpenAiClient
import io.jarvis.mobile.diagnostics.VoiceDiagnosticSession
import io.jarvis.mobile.diagnostics.LocalActionEvidence
import io.jarvis.mobile.diagnostics.AgentStepTelemetry
import io.jarvis.mobile.diagnostics.VoiceTaskTrace
import io.jarvis.mobile.agent.runtime.TaskEvidenceLedger
import io.jarvis.mobile.agent.intent.IntentClassifier
import io.jarvis.mobile.agent.intent.IntentActionGuard
import io.jarvis.mobile.openai.OpenAiHttpException
import io.jarvis.mobile.openai.OpenAiSession
import org.json.JSONObject

class AgentOrchestrator(
    private val engine: ActionEngine,
    private val client: OpenAiClient
) {
    data class Outcome(
        val reply: String,
        val results: List<String>,
        val pendingConfirmation: Action? = null,
        val confirmationText: String? = null,
        val openAiRequestCount: Int = 0,
        val operationBinding: OperationBinding? = null,
        val operationPreflightDenied: OperationPreflight.Denial? = null
    )

    fun executeConfirmed(
        action: Action,
        allowAndroidActions: Boolean,
        cameraCaptureConfirmed: Boolean = false,
        confirmationTicket: ConfirmationTicketGate.Ticket? = null,
        expectedEpoch: Long = AgentCommandCancellation.snapshot()
    ): Result<String> {
        if (!allowAndroidActions) {
            return Result.failure(
                SecurityException(
                    "Confirmed Android action refused: owner authorization is no longer valid"
                )
            )
        }
        return engine.execute(action, cameraCaptureConfirmed, confirmationTicket, expectedEpoch)
    }

    fun run(
        session: OpenAiSession?,
        model: String,
        userText: String,
        conversation: List<Pair<String, String>> = emptyList(),
        allowAndroidActions: Boolean = true,
        attachmentName: String? = null,
        attachmentText: String? = null,
        attachmentImageDataUrls: List<String> = emptyList(),
        diagnosticVoiceTaskId: Long? = null,
        stepSource: CognitivePlanSource? = null,
        executionPolicy: AgentExecutionPolicy = AgentExecutionPolicy.stable(),
        shouldContinue: () -> Boolean = { true }
    ): Outcome {
        val presentationEpoch = AgentCommandCancellation.snapshot()
        val policy = if (io.jarvis.mobile.BuildConfig.APPLICATION_ID == "io.jarvis.mobile.lab" &&
            executionPolicy.expanded) executionPolicy else AgentExecutionPolicy.stable()
        if (stepSource != null && !policy.expanded) return Outcome(
            "Когнитивный эксперимент выключен.", listOf("BLOCKED: cognitive experiment OFF"))
        val maxActions = if (policy.expanded) policy.maxActions else MAX_ANDROID_ACTIONS
        val maxRounds = if (policy.expanded) policy.maxRounds else MAX_PLANNER_ROUNDS
        val budget = policy.budget()
        val evidenceTaskId = diagnosticVoiceTaskId ?: stepSource?.taskId
        if (stepSource != null) {
            TaskEvidenceLedger.begin(stepSource.taskId)
            TaskEvidenceLedger.route(stepSource.taskId, TaskEvidenceLedger.Route.LOCAL)
        }
        fun active() = shouldContinue() && AgentCommandCancellation.isActive(presentationEpoch) &&
            (stepSource?.active() ?: true)
        // Per-call flight-recorder ID is independent of voice task IDs.
        val timingRunId = AgentStepTelemetry.beginRun()
        val commandIntent = IntentClassifier.classify(userText)
        if (commandIntent.ambiguousCapture) {
            return Outcome(
                reply = "Уточни: сделать фотографию камерой или снимок экрана?",
                results = listOf("INTENT_AMBIGUOUS: capture target unspecified"),
                openAiRequestCount = 0
            )
        }
        val results = mutableListOf<String>()
        var finalReply = ""
        var previousResult: String? = null
        var previousAction: Action? = null
        var openAiRequestCount = 0
        var executedActions = 0
        val actionHistory = mutableListOf<String>()
        var hadActionFailure = false
        var explicitPhotoCapturesRemaining =
            if (userExplicitlyRequestedPhoto(userText)) 1 else 0

        fun stopped(reason: String) = Outcome(
            "Задача остановлена без подтверждённого завершения: $reason.",
            results + "STOPPED: $reason", openAiRequestCount = openAiRequestCount)

        val recordOpenAiRequest = {
            budget.beforeCloud(openAiRequestCount)?.let { throw AgentExecutionPolicy.Exhausted(it) }
            if (!active()) throw java.util.concurrent.CancellationException("Planner cancelled")
            openAiRequestCount += 1
        }

        for (round in 0 until maxRounds) {
            budget.check()?.let { return stopped(it) }
            if (diagnosticVoiceTaskId != null) VoiceDiagnosticSession.recordStage(
                VoiceDiagnosticSession.Stage.PLANNER_ROUND,
                "task=$diagnosticVoiceTaskId round=${round + 1} action_count=$executedActions"
            )
            if (!active()) {
                results += "CANCELLED: command lifecycle ended"
                return Outcome(
                    reply = "",
                    results = results,
                    openAiRequestCount = openAiRequestCount
                )
            }

            val actionBudgetExhausted =
                executedActions >= maxActions
            io.jarvis.mobile.ui.RuntimePresentation.thinking(presentationEpoch)
            val cognitiveDecision = try { stepSource?.next() }
            catch (_: java.util.concurrent.CancellationException) {
                return Outcome("", results + "CANCELLED: cognitive observation", openAiRequestCount = openAiRequestCount)
            } catch (_: Exception) { return stopped("OBSERVATION_UNAVAILABLE") }
            if (!active()) return Outcome("", results + "CANCELLED: cognitive lifecycle", openAiRequestCount = openAiRequestCount)
            when (cognitiveDecision) {
                CognitivePlanSource.Decision.GoalObserved -> {
                    // Only the owning runtime may finalize after its last STOP check.
                    // GoalObserved is an unattributed state candidate, not a device receipt.
                    return Outcome(
                        "Целевое состояние наблюдается. Выполнено шагов: $executedActions. Причинность отдельно не подтверждена.",
                        results + "GOAL_OBSERVED_UNATTRIBUTED", openAiRequestCount = openAiRequestCount)
                }
                is CognitivePlanSource.Decision.Stop -> return stopped(cognitiveDecision.reason)
                else -> Unit
            }

            val requestText = if (round == 0) {
                userText
            } else {
                buildString {
                    append("Original user request: ")
                    append(userText)
                    append("\nPrevious Android action result: ")
                    append(previousResult.orEmpty())
                    if (actionHistory.isNotEmpty()) {
                        append("\nExecuted Android action history:")
                        actionHistory.forEachIndexed { index, entry ->
                            append("\n")
                            append(index + 1)
                            append(". ")
                            append(entry)
                        }
                        append(
                            "\nDo not repeat an already completed step unless the current screen proves it failed."
                        )
                    }
                    append("\nThe screen has been observed again. Continue only if another action is needed.")
                    if (actionBudgetExhausted) {
                        append(
                            "\nNo more Android actions may be executed for this command. " +
                                "Only decide whether the original request is already complete."
                        )
                    }
                }
            }

            val screenSummary = if (stepSource != null) "" else AgentStepTelemetry.measure(
                timingRunId, round + 1, executedActions,
                AgentStepTelemetry.Stage.SCREEN_OBSERVATION
            ) {
                observeScreenAfterTransition(
                    previousAction = previousAction,
                    previousResult = previousResult,
                    shouldContinue = ::active
                )
            }
            // Package observation confirms only foreground transition, not
            // success of the original multi-step user request.
            val transitionObserved = when {
                previousAction is Action.OpenApp &&
                    previousResult?.startsWith("App launch request sent for ") == true ->
                    appLaunchVerified(previousResult, screenSummary)
                previousAction is Action.OpenNotification &&
                    previousResult?.startsWith("Notification open request sent for ") == true ->
                    notificationOpenVerified(previousResult, screenSummary)
                else -> null
            }
            if (transitionObserved != null) {
                AgentStepTelemetry.record(
                    timingRunId, round + 1, executedActions,
                    AgentStepTelemetry.Stage.TRANSITION_CHECK, 0L,
                    if (transitionObserved) AgentStepTelemetry.Outcome.TARGET_OBSERVED
                    else AgentStepTelemetry.Outcome.TARGET_NOT_OBSERVED
                )
            }
            val screenImage = if (
                stepSource == null && engine.shouldUseVision(
                    screenSummary,
                    previousResult
                )
            ) {
                AgentStepTelemetry.measure(
                    timingRunId, round + 1, executedActions,
                    AgentStepTelemetry.Stage.VISION_CAPTURE
                ) { engine.captureVisionFrame() }
            } else {
                null
            }

            val raw = if (stepSource != null) null else try {
                AgentStepTelemetry.measure(
                    timingRunId, round + 1, executedActions,
                    AgentStepTelemetry.Stage.CLOUD_REQUEST
                ) {
                if (screenImage != null) {
                    runCatching {
                        client.askForActionPlan(
                            session = requireNotNull(session),
                            model = model,
                            userText = requestText,
                            screenSummary = screenSummary,
                            conversation = conversation,
                            screenImageJpegBase64 = screenImage,
                            attachmentName = if (round == 0) attachmentName else null,
                            attachmentText = if (round == 0) attachmentText else null,
                            attachmentImageDataUrls = if (round == 0) attachmentImageDataUrls else emptyList(),
                            onHttpAttempt = recordOpenAiRequest
                        )
                    }.getOrElse {
                        if (!shouldRetryWithoutVision(it)) {
                            throw it
                        }
                        client.askForActionPlan(
                            session = requireNotNull(session),
                            model = model,
                            userText = requestText,
                            screenSummary = screenSummary,
                            conversation = conversation,
                            attachmentName = if (round == 0) attachmentName else null,
                            attachmentText = if (round == 0) attachmentText else null,
                            attachmentImageDataUrls = if (round == 0) attachmentImageDataUrls else emptyList(),
                            onHttpAttempt = recordOpenAiRequest
                        )
                    }
                } else {
                    client.askForActionPlan(
                        session = requireNotNull(session),
                        model = model,
                        userText = requestText,
                        screenSummary = screenSummary,
                        conversation = conversation,
                        attachmentName = if (round == 0) attachmentName else null,
                        attachmentText = if (round == 0) attachmentText else null,
                        attachmentImageDataUrls = if (round == 0) attachmentImageDataUrls else emptyList(),
                        onHttpAttempt = recordOpenAiRequest
                    )
                }
                }
            } catch (limit: AgentExecutionPolicy.Exhausted) {
                return stopped(limit.reason)
            } catch (error: OpenAiHttpException) {
                if (error.statusCode == 429) {
                    val retryAfter =
                        error.retryAfterMillis
                            ?.toString()
                            ?: "unknown"
                    results +=
                        "OPENAI_RATE_LIMIT: retry_after_ms=" +
                            retryAfter
                    return Outcome(
                        reply =
                            "OpenAI временно ограничил запросы. " +
                                "Повтори чуть позже.",
                        results = results,
                        openAiRequestCount =
                            openAiRequestCount
                    )
                }
                throw error
            }

            if (!active()) {
                results += "CANCELLED: command lifecycle ended"
                return Outcome(
                    reply = "",
                    results = results,
                    openAiRequestCount = openAiRequestCount
                )
            }

            val root = raw?.let { JSONObject(it) }
            val plannedReply = root?.optString("reply", "").orEmpty()
            val actions = root?.optJSONArray("actions")

            if (stepSource == null && (actions == null || actions.length() == 0)) {
                if (diagnosticVoiceTaskId != null) VoiceDiagnosticSession.recordStage(
                    VoiceDiagnosticSession.Stage.PLANNER_FINISHED,
                    "task=$diagnosticVoiceTaskId action_count=$executedActions verification=not_inferred"
                )
                val previousFailed =
                    previousResult
                        ?.startsWith("ERROR:") ==
                        true

                val appOpenNeedsVerification =
                    previousAction is Action.OpenApp &&
                        previousResult
                            ?.startsWith(
                                "App launch request sent for "
                            ) ==
                            true

                if (
                    appOpenNeedsVerification &&
                    !appLaunchVerified(
                        previousResult = previousResult,
                        screenSummary = screenSummary
                    )
                ) {
                    results +=
                        "UNVERIFIED_APP_OPEN: " +
                            if (screenSummary.isBlank()) {
                                "accessibility unavailable"
                            } else {
                                "target package not observed"
                            }

                    return Outcome(
                        reply =
                            if (screenSummary.isBlank()) {
                                "Запрос на запуск приложения отправлен, " +
                                    "но проверить открытие не удалось: " +
                                    "Accessibility недоступен."
                            } else {
                                "Запрос на запуск приложения отправлен, " +
                                    "но целевой экран не подтверждён."
                            },
                        results = results,
                        openAiRequestCount =
                            openAiRequestCount
                    )
                }

                val notificationOpenNeedsVerification =
                    previousAction is Action.OpenNotification &&
                        previousResult
                            ?.startsWith(
                                "Notification open request sent for "
                            ) ==
                            true

                if (
                    notificationOpenNeedsVerification &&
                    !notificationOpenVerified(
                        previousResult = previousResult,
                        screenSummary = screenSummary
                    )
                ) {
                    results +=
                        "UNVERIFIED_NOTIFICATION_OPEN: " +
                            if (screenSummary.isBlank()) {
                                "accessibility unavailable"
                            } else {
                                "target package not observed"
                            }

                    return Outcome(
                        reply =
                            if (screenSummary.isBlank()) {
                                "Запрос на открытие уведомления отправлен, " +
                                    "но проверить открытие не удалось: " +
                                    "Accessibility недоступен."
                            } else {
                                "Запрос на открытие уведомления отправлен, " +
                                    "но целевой экран не подтверждён."
                            },
                        results = results,
                        openAiRequestCount =
                            openAiRequestCount
                    )
                }

                val dispatchOnlyReply =
                    when {
                        previousResult?.startsWith(
                            "Alarm setup request sent for "
                        ) == true ->
                            "Запрос на установку будильника отправлен Android. " +
                                "Создание пока не подтверждено."

                        previousResult?.startsWith(
                            "Timer start request sent for "
                        ) == true ->
                            "Запрос на запуск таймера отправлен Android. " +
                                "Запуск пока не подтвержден."

                        previousResult?.startsWith(
                            "Call request sent to "
                        ) == true ->
                            "Запрос на звонок передан приложению телефона. " +
                                "Состояние вызова пока не подтверждено."

                        previousResult?.startsWith(
                            "Open request sent for "
                        ) == true ->
                            "Запрос на открытие системного экрана отправлен Android. " +
                                "Открытие пока не подтверждено."

                        previousResult?.startsWith(
                            "SMS composer request sent for "
                        ) == true ->
                            "Запрос на открытие редактора SMS отправлен Android. " +
                                "Открытие и отправка сообщения не подтверждены."

                        previousResult?.startsWith(
                            "Calendar event editor request sent for "
                        ) == true ->
                            "Запрос на открытие редактора события отправлен Android. " +
                                "Создание события пока не подтверждено."

                        else -> null
                    }

                finalReply = when {
                    hadActionFailure || previousFailed ->
                        "Не удалось выполнить одно из действий"

                    dispatchOnlyReply != null ->
                        dispatchOnlyReply

                    policy.expanded && executedActions > 0 ->
                        "Модель завершила план после $executedActions действий. " +
                            "Выполнение всей пользовательской цели независимо не подтверждено."

                    else ->
                        CloudNoActionReply.resolve(
                            plannedReply = plannedReply,
                            labPackage = io.jarvis.mobile.BuildConfig.APPLICATION_ID.endsWith(".lab")
                        )
                }

                return Outcome(
                    reply = finalReply,
                    results = results,
                    openAiRequestCount =
                        openAiRequestCount
                )
            }

            val pendingAppOpenVerification =
                previousAction is Action.OpenApp &&
                    previousResult
                        ?.startsWith(
                            "App launch request sent for "
                        ) ==
                        true

            if (
                pendingAppOpenVerification &&
                !appLaunchVerified(
                    previousResult = previousResult,
                    screenSummary = screenSummary
                )
            ) {
                results +=
                    "UNVERIFIED_APP_OPEN: " +
                        if (screenSummary.isBlank()) {
                            "accessibility unavailable"
                        } else {
                            "target package not observed before next action"
                        }

                return Outcome(
                    reply =
                        if (screenSummary.isBlank()) {
                            "Запрос на запуск приложения отправлен, " +
                                "но продолжить управление нельзя: " +
                                "Accessibility недоступен."
                        } else {
                            "Запрос на запуск приложения отправлен, " +
                                "но целевой экран не подтверждён. " +
                                "Следующее действие не выполнено."
                        },
                    results = results,
                    openAiRequestCount =
                        openAiRequestCount
                )
            }

            val pendingNotificationOpenVerification =
                previousAction is Action.OpenNotification &&
                    previousResult
                        ?.startsWith(
                            "Notification open request sent for "
                        ) ==
                        true

            if (
                pendingNotificationOpenVerification &&
                !notificationOpenVerified(
                    previousResult = previousResult,
                    screenSummary = screenSummary
                )
            ) {
                results +=
                    "UNVERIFIED_NOTIFICATION_OPEN: " +
                        if (screenSummary.isBlank()) {
                            "accessibility unavailable"
                        } else {
                            "target package not observed before next action"
                        }

                return Outcome(
                    reply =
                        if (screenSummary.isBlank()) {
                            "Запрос на открытие уведомления отправлен, " +
                                "но продолжить управление нельзя: " +
                                "Accessibility недоступен."
                        } else {
                            "Запрос на открытие уведомления отправлен, " +
                                "но целевой экран не подтверждён. " +
                                "Следующее действие не выполнено."
                        },
                    results = results,
                    openAiRequestCount =
                        openAiRequestCount
                )
            }

            if (actions != null && actions.length() > 1) {
                results += "MODEL_WARNING: only the first action was accepted"
            }

            val obj = actions?.optJSONObject(0)
            if (stepSource == null && obj == null) return Outcome(
                    reply = "Не удалось разобрать следующий шаг",
                    results = results + "ERROR: malformed planner action",
                    openAiRequestCount =
                        openAiRequestCount
                )
            val parsedAction = (cognitiveDecision as? CognitivePlanSource.Decision.Step)?.action
                ?: obj?.let { parseAction(it) }
                ?: return Outcome(
                    reply = "Получено неизвестное действие",
                    results = results + "ERROR: unknown planner action",
                    openAiRequestCount =
                        openAiRequestCount
                )

            val action = try { engine.canonicalAction(parsedAction) } catch (_: Exception) {
                return Outcome("Не удалось однозначно определить получателя", results + "PREFLIGHT_ERROR: invalid recipient", openAiRequestCount=openAiRequestCount)
            }

            if (
                isRedundantOpenApp(
                    action = action,
                    previousAction = previousAction,
                    previousResult = previousResult,
                    screenSummary = screenSummary
                )
            ) {
                val skipped =
                    "SKIPPED_DUPLICATE_OPEN_APP: " +
                        (action as Action.OpenApp).appName
                results += skipped
                previousResult = skipped
                continue
            }

            if (executedActions >= maxActions) {
                results += "STOPPED: maximum Android actions reached"
                return Outcome(
                    reply =
                        "Остановился после максимального числа Android-действий без подтверждённого завершения",
                    results = results,
                    openAiRequestCount = openAiRequestCount
                )
            }

            budget.beforeAction(action,
                (cognitiveDecision as? CognitivePlanSource.Decision.Step)?.observationKey ?: (screenSummary +
                    if (previousAction != null && previousResult != null &&
                        LocalActionEvidence.classify(previousAction, Result.success(previousResult)) == VoiceTaskTrace.Evidence.STATE_CONFIRMED)
                        "\nnative_readback=" + previousResult else ""),
                executedActions)?.let { return stopped(it) }

            if (!allowAndroidActions) {
                results += "ACTIONS_DISABLED: enrollment build"
                return Outcome(
                    reply =
                        "Android action was not executed: " +
                            "this enrollment build keeps device control disabled",
                    results = results,
                    openAiRequestCount =
                        openAiRequestCount
                )
            }

            val actionPreflight =
                engine.preflightConfirmation(action)

            if (actionPreflight.isFailure) {
                val message =
                    actionPreflight.exceptionOrNull()
                        ?.message
                        .orEmpty()
                results +=
                    "PREFLIGHT_ERROR: " +
                        message.ifBlank {
                            "unknown preflight failure"
                        }

                return Outcome(
                    reply =
                        preflightFailureReply(
                            action = action,
                            message = message
                        ),
                    results = results,
                    openAiRequestCount =
                        openAiRequestCount
                )
            }

            val isCameraCapture =
                engine.isCameraCaptureAction(action)
            val mismatch = IntentActionGuard.mismatch(commandIntent, action, isCameraCapture)
            if (mismatch != null) {
                results += "SEMANTIC_MISMATCH: " + mismatch
                return Outcome(
                    reply = "Команда не выполнена: предложенное действие не соответствует запросу.",
                    results = results,
                    openAiRequestCount = openAiRequestCount
                )
            }
            // A changing, locked or unknown UI target is a refusal, not a worker crash.
            // Do not mask cancellation, retry an action, or weaken OwnerGate.
            val preflight = OperationPreflight.inspect(::active) {
                val confirmationBinding = engine.operationBinding(action)
                val confirmation = engine.confirmationText(
                    action = action,
                    cameraCaptureAuthorized =
                        isCameraCapture &&
                            explicitPhotoCapturesRemaining > 0
                )
                // An approval is bound to the same observed screen and exact target.
                if (confirmation != null && confirmationBinding != engine.operationBinding(action)) {
                    throw SecurityException("OPERATION_CONTEXT_CHANGED")
                }
                confirmationBinding to confirmation
            }
            val (confirmationBinding, confirmation) = when (preflight) {
                is OperationPreflight.Decision.Ready -> preflight.value
                OperationPreflight.Decision.Cancelled -> return Outcome(
                    reply = "",
                    results = results + "CANCELLED: preflight lifecycle ended",
                    openAiRequestCount = openAiRequestCount
                )
                is OperationPreflight.Decision.Blocked -> return Outcome(
                    reply = "Не могу безопасно проверить текущий экран или цель действия. Действие не выполнено.",
                    results = results + "BLOCKED: operation preflight denied",
                    openAiRequestCount = openAiRequestCount,
                    operationPreflightDenied = preflight.denial
                )
            }
            if (confirmation != null) {
                results += "CONFIRMATION_REQUIRED"
                return Outcome(
                    reply = "",
                    results = results,
                    pendingConfirmation = action,
                    confirmationText = confirmation,
                    openAiRequestCount = openAiRequestCount,
                    operationBinding = confirmationBinding
                )
            }

            if (!active()) {
                results += "CANCELLED: command lifecycle ended before Android action"
                return Outcome(
                    reply = "",
                    results = results,
                    openAiRequestCount = openAiRequestCount
                )
            }

            budget.check()?.let { return stopped(it) }
            if (stepSource != null) {
                val current = try { stepSource.stillCurrent(action) }
                catch (_: Exception) { return stopped("OBSERVATION_UNAVAILABLE") }
                if (!active()) return Outcome("", results + "CANCELLED: before native dispatch", openAiRequestCount = openAiRequestCount)
                if (!current) {
                    results += "REPLAN: native state changed before dispatch"
                    continue // No action sent; the same bounded loop captures a fresh world.
                }
            }
            budget.check()?.let { return stopped(it) }
            if (!active()) return Outcome("", results + "CANCELLED: before native dispatch", openAiRequestCount = openAiRequestCount)

            // Only the flashlight Boolean is non-sensitive and essential to
            // distinguish an incorrect ON plan from an OFF plan. Never log
            // arbitrary Android action arguments.
            val diagnosticActionType = when (action) {
                is Action.SetFlashlight -> "SetFlashlight(enabled=${action.enabled})"
                else -> action.javaClass.simpleName
            }
            if (diagnosticVoiceTaskId != null) VoiceDiagnosticSession.recordStage(
                VoiceDiagnosticSession.Stage.ACTION_DISPATCH,
                "task=$diagnosticVoiceTaskId action=$diagnosticActionType number=${executedActions + 1}"
            )
            val execution = AgentStepTelemetry.measure(
                timingRunId, round + 1, executedActions + 1,
                AgentStepTelemetry.Stage.ACTION_DISPATCH
            ) { executeConfirmed(action, allowAndroidActions = allowAndroidActions, expectedEpoch=presentationEpoch) }
            val typedEvidence = LocalActionEvidence.classify(action, execution)
            AgentStepTelemetry.record(
                timingRunId, round + 1, executedActions + 1,
                AgentStepTelemetry.Stage.ACTION_EVIDENCE, 0L,
                when (typedEvidence) {
                    VoiceTaskTrace.Evidence.STATE_CONFIRMED -> AgentStepTelemetry.Outcome.STATE_CONFIRMED
                    VoiceTaskTrace.Evidence.RETURNED_UNVERIFIED -> AgentStepTelemetry.Outcome.RETURNED_UNVERIFIED
                    VoiceTaskTrace.Evidence.FAILED -> AgentStepTelemetry.Outcome.FAILED
                    VoiceTaskTrace.Evidence.BLOCKED -> AgentStepTelemetry.Outcome.BLOCKED
                    VoiceTaskTrace.Evidence.CANCELLED -> AgentStepTelemetry.Outcome.CANCELLED
                    VoiceTaskTrace.Evidence.NONE -> AgentStepTelemetry.Outcome.RETURNED_UNVERIFIED
                }
            )
            if (evidenceTaskId != null) {
                TaskEvidenceLedger.recordActionResult(evidenceTaskId, action, execution)
            }
            if (diagnosticVoiceTaskId != null) VoiceDiagnosticSession.recordStage(
                VoiceDiagnosticSession.Stage.ACTION_RESULT,
                "task=$diagnosticVoiceTaskId action=$diagnosticActionType evidence=${typedEvidence.name}"
            )
            val resultText = execution.fold(
                onSuccess = { it },
                onFailure = { "ERROR: " + (it.message ?: "unknown Android action failure") }
            )
            results += resultText
            actionHistory +=
                action.javaClass.simpleName + ": " +
                    resultText.take(ACTION_HISTORY_RESULT_CHARS)
            if (execution.isFailure) {
                hadActionFailure = true
            }
            previousResult = resultText
            previousAction = action
            executedActions += 1
            if (policy.expanded && execution.isFailure) return stopped("EXECUTION_FAILED")
            if (
                execution.isSuccess &&
                isCameraCapture &&
                explicitPhotoCapturesRemaining > 0
            ) {
                explicitPhotoCapturesRemaining -= 1
            }

            AgentStepTelemetry.measure(
                timingRunId, round + 1, executedActions,
                AgentStepTelemetry.Stage.UI_SETTLE
            ) {
                Thread.sleep(
                    if (execution.isFailure) FAILURE_SETTLE_DELAY_MS
                    else UI_SETTLE_DELAY_MS
                )
            }
        }

        results += "STOPPED: maximum planner rounds reached"
        return Outcome(
            reply = "Остановился после максимального числа проверок без подтверждённого завершения",
            results = results,
            openAiRequestCount =
                openAiRequestCount
        )
    }

    private fun userExplicitlyRequestedPhoto(text: String): Boolean {
        val normalized = text
            .lowercase()
            .replace('ё', 'е')

        val requestMatches =
            PHOTO_REQUEST_PATTERNS
                .asSequence()
                .flatMap { it.findAll(normalized) }
                .sortedBy { it.range.first }
                .toList()

        if (requestMatches.isEmpty()) {
            return false
        }

        return requestMatches.any { requestMatch ->
            val prefix =
                normalized
                    .substring(
                        maxOf(
                            0,
                            requestMatch.range.first -
                                PHOTO_NEGATION_LOOKBACK_CHARS
                        ),
                        requestMatch.range.first
                    )
                    .trimEnd()

            !PHOTO_NEGATION_PATTERNS.any {
                it.containsMatchIn(prefix)
            }
        }
    }

    private fun observeScreenAfterTransition(
        previousAction: Action?,
        previousResult: String?,
        shouldContinue: () -> Boolean
    ): String {
        var summary = engine.screenSummary()

        val pendingAppOpen =
            previousAction is Action.OpenApp &&
                previousResult
                    ?.startsWith(
                        "App launch request sent for "
                    ) ==
                    true

        val pendingNotificationOpen =
            previousAction is Action.OpenNotification &&
                previousResult
                    ?.startsWith(
                        "Notification open request sent for "
                    ) ==
                    true

        if (!pendingAppOpen && !pendingNotificationOpen) {
            return summary
        }

        val deadlineNanos =
            System.nanoTime() +
                TRANSITION_VERIFY_TIMEOUT_MS * 1_000_000L

        while (shouldContinue()) {
            val verified =
                when {
                    pendingAppOpen ->
                        appLaunchVerified(
                            previousResult = previousResult,
                            screenSummary = summary
                        )

                    pendingNotificationOpen ->
                        notificationOpenVerified(
                            previousResult = previousResult,
                            screenSummary = summary
                        )

                    else -> true
                }

            if (
                verified ||
                System.nanoTime() >= deadlineNanos
            ) {
                return summary
            }

            Thread.sleep(
                TRANSITION_VERIFY_POLL_MS
            )
            summary = engine.screenSummary()
        }

        return summary
    }

    private fun appLaunchVerified(
        previousResult: String?,
        screenSummary: String
    ): Boolean {
        val prefix = "App launch request sent for "
        val packageName =
            previousResult
                ?.takeIf { it.startsWith(prefix) }
                ?.removePrefix(prefix)
                ?.substringBefore(" |")
                ?.trim()
                .orEmpty()

        if (
            packageName.isBlank() ||
            screenSummary.isBlank()
        ) {
            return false
        }

        return screenSummaryPackageNames(
            screenSummary
        ).any {
            it.equals(packageName, ignoreCase = true)
        }
    }

    private fun notificationOpenVerified(
        previousResult: String?,
        screenSummary: String
    ): Boolean {
        val prefix =
            "Notification open request sent for "
        val packageName =
            previousResult
                ?.takeIf { it.startsWith(prefix) }
                ?.removePrefix(prefix)
                ?.trim()
                .orEmpty()

        if (
            packageName.isBlank() ||
            screenSummary.isBlank()
        ) {
            return false
        }

        return screenSummaryPackageNames(
            screenSummary
        ).any {
            it.equals(packageName, ignoreCase = true)
        }
    }

    private fun screenSummaryPackageNames(
        screenSummary: String
    ): Sequence<String> =
        SCREEN_SUMMARY_PACKAGE_PATTERN
            .findAll(screenSummary)
            .map { it.groupValues[1] }

    private fun preflightFailureReply(
        action: Action,
        message: String
    ): String {
        if (action !is Action.DismissNotification) {
            return "Не удалось подготовить действие"
        }

        return when {
            message.startsWith(
                "Notification not found:"
            ) ->
                "Уведомление уже отсутствует или не найдено."

            message.startsWith(
                "Notification query is ambiguous"
            ) ->
                "Нашлось несколько подходящих уведомлений. " +
                    "Нужно указать точнее."

            message.startsWith(
                "Notification is not clearable:"
            ) ->
                "Android пометил это уведомление как неснимаемое."

            else ->
                "Не удалось подготовить удаление уведомления."
        }
    }

    private fun isRedundantOpenApp(
        action: Action,
        previousAction: Action?,
        previousResult: String?,
        screenSummary: String
    ): Boolean {
        if (action !is Action.OpenApp) return false
        val previous =
            previousAction as? Action.OpenApp
                ?: return false
        if (
            previous.appName.equals(
                action.appName,
                ignoreCase = true
            ).not()
        ) {
            return false
        }

        return previousResult
            ?.startsWith("App launch request sent for ") ==
            true &&
            appLaunchVerified(
                previousResult = previousResult,
                screenSummary = screenSummary
            )
    }

    private fun shouldRetryWithoutVision(
        error: Throwable
    ): Boolean {
        if (error !is OpenAiHttpException) {
            return false
        }

        return error.statusCode == 400 ||
            error.statusCode == 415 ||
            error.statusCode == 422
    }

    private fun parseAction(o: JSONObject): Action? = when (o.optString("type")) {
        "open_app" -> Action.OpenApp(o.getString("app"))
        "home" -> Action.Home
        "back" -> Action.Back
        "recents" -> Action.Recents
        "notifications" -> Action.Notifications
        "read_notifications" -> Action.ReadNotifications
        "open_notification" -> Action.OpenNotification(o.getString("query"))
        "dismiss_notification" -> Action.DismissNotification(o.getString("query"))
        "notification_access_settings" -> Action.NotificationAccessSettings
        "quick_settings" -> Action.QuickSettings
        "lock_screen" -> Action.LockScreen
        "power_dialog" -> Action.PowerDialog
        "system_screenshot" -> Action.SystemScreenshot
        "internet_settings" -> Action.InternetSettings
        "bluetooth_settings" -> Action.BluetoothSettings
        "display_settings" -> Action.DisplaySettings
        "sound_settings" -> Action.SoundSettings
        "tap" -> Action.Tap(o.getDouble("x").toFloat(), o.getDouble("y").toFloat())
        "swipe" -> Action.Swipe(
            o.getDouble("fromX").toFloat(),
            o.getDouble("fromY").toFloat(),
            o.getDouble("toX").toFloat(),
            o.getDouble("toY").toFloat(),
            o.optLong("durationMs", 450L)
        )
        "click_text" -> Action.ClickText(o.getString("text"))
        "click_view_id" -> Action.ClickViewId(o.getString("viewId"))
        "type_text" -> Action.TypeText(o.getString("text"))
        "type_view_id" -> Action.TypeViewId(o.getString("viewId"), o.getString("text"))
        "scroll_forward" -> Action.ScrollForward
        "scroll_backward" -> Action.ScrollBackward
        "read_clipboard" -> Action.ReadClipboard
        "set_clipboard" -> Action.SetClipboard(o.getString("text"))
        "set_volume" -> Action.SetVolume(o.getInt("percent"))
        "set_flashlight" -> Action.SetFlashlight(o.getBoolean("enabled"))
        "set_alarm" -> Action.SetAlarm(o.getInt("hour"), o.getInt("minute"), o.optString("message", ""))
        "set_timer" -> Action.SetTimer(o.getInt("seconds"), o.optString("message", ""))
        "show_alarms" -> Action.ShowAlarms
        "show_timers" -> Action.ShowTimers
        "open_calendar" -> Action.OpenCalendar
        "create_calendar_event" -> Action.CreateCalendarEvent(
            title = o.getString("title"),
            startLocal = o.getString("startLocal"),
            durationMinutes = o.getInt("durationMinutes"),
            location = o.optString("location", ""),
            description = o.optString("description", "")
        )
        "media_play_app" -> Action.MediaPlayApp(o.getString("app"))
        "media_play_pause" -> Action.MediaPlayPause
        "media_next" -> Action.MediaNext
        "media_previous" -> Action.MediaPrevious
        "compose_sms_contact" -> Action.ComposeSmsContact(o.getString("name"), o.getString("text"))
        "compose_sms_number" -> Action.ComposeSmsNumber(o.getString("number"), o.getString("text"))
        "call_contact" -> Action.CallContact(o.getString("name"))
        "call_number" -> Action.CallNumber(o.getString("number"))
        else -> null
    }

    companion object {
        private val PHOTO_NEGATION_PATTERNS = listOf(
            Regex("""(?:^|\s)(?:не|не надо|не нужно|не делай|не делайте)$"""),
            Regex("""(?:^|\s)(?:do not|don't|dont|never|no need to)$""")
        )
        private const val PHOTO_NEGATION_LOOKBACK_CHARS = 24

        private val PHOTO_REQUEST_PATTERNS = listOf(
            Regex("""\b(сфотографируй|сфоткай|сними\s+фото|сделай\s+(мне\s+)?фото|сделай\s+снимок)\b"""),
            Regex("""\b(take|make|shoot)\s+(a\s+)?(photo|picture)\b""")
        )

        private val SCREEN_SUMMARY_PACKAGE_PATTERN =
            Regex("""(?:^|[\s|])pkg=([A-Za-z0-9_]+(?:\.[A-Za-z0-9_]+)+)(?=$|[\s|])""")

        private const val MAX_ANDROID_ACTIONS = 4
        private const val MAX_PLANNER_ROUNDS =
            MAX_ANDROID_ACTIONS + 1
        private const val UI_SETTLE_DELAY_MS = 300L
        private const val FAILURE_SETTLE_DELAY_MS = 180L
        private const val ACTION_HISTORY_RESULT_CHARS = 700
        private const val TRANSITION_VERIFY_TIMEOUT_MS = 2_500L
        private const val TRANSITION_VERIFY_POLL_MS = 120L
    }
}

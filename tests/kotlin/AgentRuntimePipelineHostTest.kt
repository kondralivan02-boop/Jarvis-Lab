package io.jarvis.mobile.agent.runtime

import io.jarvis.mobile.BuildConfig
import io.jarvis.mobile.agent.*
import io.jarvis.mobile.diagnostics.*
import io.jarvis.mobile.openai.OpenAiSession
import io.jarvis.mobile.storage.ConversationStore
import io.jarvis.mobile.ui.RuntimePresentation

fun main() {
    var checks = 0
    fun checkIt(cond: Boolean, reason: String) { check(cond) { reason }; checks++ }
    val engine = AgentOrchestrator()
    fun store() = ConversationStore()
    val action = Action.SetFlashlight(true)
    val match = LocalCommandRouter.Match(action, "Включено")
    BuildConfig.APPLICATION_ID = "io.jarvis.mobile.lab"
    AgentCommandCancellation.epoch = 7
    val localStore = store()
    val good = AgentRuntime.executeLocal(engine, localStore, "фонарик", match, true) { true }
    checkIt(good.result.isSuccess, "Lab local action through existing orchestrator")
    checkIt(engine.localCalls == 1, "Exactly one native action")
    checkIt(localStore.entries.size == 2, "Result and command stored only on success")
    checkIt(good.evidence == VoiceTaskTrace.Evidence.STATE_CONFIRMED, "Existing typed evidence passes")
    // A successful Android dispatch without a whitelisted native readback
    // must NOT be promoted to confirmed, even though Result.isSuccess is true.
    engine.localReturn = Result.success("Back gesture dispatched")
    val unverified = AgentRuntime.executeLocal(engine, store(), "назад",
        LocalCommandRouter.Match(Action.Back, "Вернулся назад"), true) { true }
    checkIt(unverified.result.isSuccess, "Android returned without independent readback")
    checkIt(unverified.evidence == VoiceTaskTrace.Evidence.RETURNED_UNVERIFIED,
        "Real CompletionVerifier must refuse fake successful completion")
    checkIt(unverified.reply == "Команда отправлена, но результат не подтверждён.",
        "User-facing reply cannot assert an unverified state")
    engine.localReturn = Result.success("Flashlight on confirmed")
    val priorDispatches = engine.localCalls
    val blocked = AgentRuntime.executeLocal(engine, store(), "фонарик", match, false) {true}
    checkIt(blocked.result.isFailure && blocked.result.exceptionOrNull() is SecurityException, "Owner denial must fail closed")
    checkIt(engine.localCalls == priorDispatches, "Denied owner must not enter orchestrator")
    val cancelled = AgentRuntime.executeLocal(engine, store(), "фонарик", match, true) {false}
    checkIt(cancelled.result.exceptionOrNull() is java.util.concurrent.CancellationException, "Stale task cannot dispatch")
    checkIt(engine.localCalls == priorDispatches, "Cancelled task cannot execute")
    engine.onLocal = { AgentCommandCancellation.epoch++ }
    val staleStore = store()
    val beforePresentation = RuntimePresentation.results
    val stop = AgentRuntime.executeLocal(engine, staleStore, "фонарик", match, true) {true}
    checkIt(stop.result.exceptionOrNull() is java.util.concurrent.CancellationException, "STOP during dispatch must suppress success")
    checkIt(staleStore.entries.isEmpty(), "STOP prevents conversation writes")
    checkIt(RuntimePresentation.results == beforePresentation, "STOP prevents stale UI success")
    checkIt(engine.localCalls == priorDispatches + 1, "STOP cannot undo already invoked action")
    engine.onLocal = null
    AgentCommandCancellation.epoch = 7
    val pendingTicket = ConfirmationTicketGate.Ticket(7L, false)
    val confirmDenied = AgentRuntime.confirm(engine, action, false, pendingTicket)
    checkIt(confirmDenied.exceptionOrNull() is SecurityException, "Confirmed route must still check owner")
    checkIt(engine.localCalls == priorDispatches + 1, "Denied confirmation cannot dispatch")
    val confirmAllowed = AgentRuntime.confirm(engine, action, true, pendingTicket)
    checkIt(confirmAllowed.isSuccess && engine.localCalls == priorDispatches + 2, "Confirmed route is gated then executed once")
    val planStore = store()
    val plan = AgentRuntime.plan(engine, planStore, OpenAiSession(), "test-model", "сложная задача", false, shouldContinue = {true})
    checkIt(plan.reply == "Ответ" && engine.planCalls == 1, "Planner may respond while native actions denied")
    checkIt(planStore.entries.size == 2, "Cloud response follows existing store behavior")
    engine.cloudReturn = AgentOrchestrator.Outcome("Подтвердить?", emptyList(), action, "Подтверди", 1)
    val pending = AgentRuntime.plan(engine, store(), OpenAiSession(), "test", "сложная", true, shouldContinue = {true})
    checkIt(pending.pendingConfirmation == action, "Planner confirmation stays pending")
    engine.onPlan = { AgentCommandCancellation.epoch++ }
    val stalePlanStore = store()
    val beforeReply = RuntimePresentation.replies
    val stalePlan = AgentRuntime.plan(engine, stalePlanStore, OpenAiSession(), "test", "сложная", true, shouldContinue = {true})
    checkIt(stalePlan.results.firstOrNull() == "TASK_STOPPED:CANCELLED", "Late planner result discarded")
    checkIt(stalePlanStore.entries.isEmpty(), "No persistence of stale cloud result")
    checkIt(RuntimePresentation.replies == beforeReply, "No stale cloud speech/UI response")
    engine.onPlan = null
    AgentCommandCancellation.epoch = 7
    val stableCount = engine.localCalls
    BuildConfig.APPLICATION_ID = "io.jarvis.mobile"
    val stable = AgentRuntime.executeLocal(engine, store(), "фонарик", match, true) {true}
    checkIt(stable.result.isSuccess && engine.localCalls == stableCount + 1, "Stable route remains unchanged")
    checkIt(AgentRuntime.snapshot().sequence > 0, "Existing AgentState sequence retained")
    // Feature flag defaults OFF in production Gradle; emulate a Lab build
    // without explicit trial opt-in and retain the original native path.
    BuildConfig.APPLICATION_ID = "io.jarvis.mobile.lab"
    BuildConfig.TASK_FLOW_ENABLED = false
    val beforeOff = engine.localCalls
    val off = AgentRuntime.executeLocal(engine, store(), "фонарик", match, true) {true}
    checkIt(off.result.isSuccess && engine.localCalls == beforeOff + 1,
        "Lab with experimental flag OFF preserves existing route")
    checkIt(!TaskFlowCoordinator::class.java.name.isBlank(), "Coordinator remains present for controlled trials")
    println("AGENT RUNTIME PIPELINE HOST: PASS; assertions=$checks; android=NOT_RUN; stubs=YES")
}

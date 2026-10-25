package io.jarvis.mobile.agent.runtime
import io.jarvis.mobile.agent.Action
import io.jarvis.mobile.agent.AgentCommandCancellation
import io.jarvis.mobile.agent.ConfirmationTicketGate
import io.jarvis.mobile.agent.AgentOrchestrator
import io.jarvis.mobile.agent.LocalCommandRouter
import io.jarvis.mobile.diagnostics.OpenAiCommandMetrics
import io.jarvis.mobile.diagnostics.VoiceTaskTrace
import io.jarvis.mobile.storage.ConversationStore

fun main() {
    var checks=0
    fun verify(condition: Boolean, description: String) { check(condition){description}; checks++ }
    val orchestrator=AgentOrchestrator()
    val store=ConversationStore()
    val match=LocalCommandRouter.Match(Action.Home, "Главный экран открыт")
    val before=AgentRuntime.snapshot().sequence
    val cancelled=AgentRuntime.executeLocal(orchestrator,store,"домой",match,true) {false}
    verify(orchestrator.calls == 0, "cancelled request must not dispatch")
    verify(cancelled.result.isFailure, "cancel must return failure")
    verify(cancelled.evidence==VoiceTaskTrace.Evidence.CANCELLED, "typed cancelled evidence")
    verify(cancelled.reply=="Команда отменена.","no false success")
    verify(store.entries.isEmpty(),"cancelled command not stored")
    verify(OpenAiCommandMetrics.calls==0,"cancelled command not counted")
    verify(AgentRuntime.snapshot().sequence==before,"cancelled command not published")
    val live=AgentRuntime.executeLocal(orchestrator,store,"домой",match,true) {true}
    verify(orchestrator.calls==1,"live action dispatched once")
    verify(live.evidence==VoiceTaskTrace.Evidence.RETURNED_UNVERIFIED,"home remains unverified")
    verify(store.entries.size==2,"live request stored")
    verify(OpenAiCommandMetrics.calls==1,"live metric recorded")
    val denied=AgentRuntime.executeLocal(orchestrator,store,"домой",match,false) {true}
    verify(denied.evidence==VoiceTaskTrace.Evidence.BLOCKED,"owner denied")
    verify(orchestrator.calls==2,"owner gate still checked on live commands")
    val tap = Action.Tap(12f, 30f)
    for ((prompt, cameraAllowed) in listOf(
        "Подтвердить нажатие по координатам на нераспознанную область" to false,
        "Подтвердить съёмку фотографии" to true
    )) {
        val ticket = requireNotNull(ConfirmationTicketGate.issue(
            tap, AgentCommandCancellation.snapshot(), prompt
        ))
        verify(ConfirmationTicketGate.consume(ticket, tap), "consume scoped ticket")
        AgentRuntime.confirm(orchestrator, tap, true, ticket)
        verify(orchestrator.lastCameraCaptureConfirmed == cameraAllowed,
            "runtime forwards only the ticket's camera privilege")
    }
    AgentRuntime.plan(orchestrator,store,io.jarvis.mobile.openai.OpenAiSession(),"model","voice",true,
        diagnosticVoiceTaskId=71L,shouldContinue={true})
    verify(orchestrator.lastDiagnosticVoiceTaskId==71L,"voice task correlation forwarded")
    AgentRuntime.plan(orchestrator,store,io.jarvis.mobile.openai.OpenAiSession(),"model","text",true,
        shouldContinue={true})
    verify(orchestrator.lastDiagnosticVoiceTaskId==null,"text planning does not reuse voice task id")
    val callsBeforeShadow = orchestrator.calls
    LocalBrainShadowObserver.install(null)
    verify(AgentRuntime.matchLocal("домой") == LocalCommandRouter.match("домой"),
        "shadow off keeps the normal local command")
    verify(AgentRuntime.matchLocal("какой сегодня курс") == null,
        "shadow off does not invent a command")
    verify(AgentRuntime.matchLocal("домой", hasAttachment = true) == null,
        "attachments stay off the local route")
    verify(TaskContext.current() == null, "shadow off allocates no task")
    verify(orchestrator.calls == callsBeforeShadow, "shadow off does not execute")
    var seenTask = 0L
    var seenEpoch = -1L
    LocalBrainShadowObserver.install { _, task, _ ->
        seenTask = task.taskId
        seenEpoch = task.cancellationEpoch
        error("shadow failure must not change routing")
    }
    verify(AgentRuntime.matchLocal("включи фонарик") == LocalCommandRouter.match("включи фонарик"),
        "a shadow sink cannot change command selection")
    verify(seenTask > 0L && seenTask != seenEpoch, "shadow task id is not the cancellation epoch")
    verify(!TaskContext.authorityFor(seenTask), "shadow task id grants no Android authority")
    verify(orchestrator.calls == callsBeforeShadow, "shadow observation does not execute")
    LocalBrainShadowObserver.install(null)
    verify(TaskContext.current() == null, "turning shadow off drops the live task")
    println("AgentRuntimeCancellation: $checks/$checks PASS")
}

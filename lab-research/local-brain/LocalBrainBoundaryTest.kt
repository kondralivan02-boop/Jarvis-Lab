import io.jarvis.mobile.localbrain.LocalBrainContract as Contract
import io.jarvis.mobile.localbrain.LocalBrainGoalAdapter as Adapter
import io.jarvis.mobile.agent.runtime.LocalBrainShadowObserver as Observer
import io.jarvis.mobile.agent.runtime.cognitive.GoalReasoningCore as Core

fun main() {
    var checks=0
    fun expect(ok:Boolean) { check(ok);checks++ }
    // These typed world fixtures are SYNTHETIC host inputs, not device observations.
    val now=10000L
    fun world(time:Long=now,source:Core.Source=Core.Source.DEVICE_ADAPTER)=Core.World(5,listOf(
        Core.Observation(Core.Fact("audio.media.volume.index","4"),time,source),
        Core.Observation(Core.Fact("audio.media.volume.max","10"),time,source)))
    val candidate=Contract.Proposal(Contract.SpeechAct.COMMAND,Contract.Capability.VOLUME_UP,Contract.Decision.CANDIDATE_ONLY,slots=Contract.Slots(direction=Contract.Direction.UP,relativeSteps=1))
    fun inspect(w:Core.World=world(),current:Long=5,owner:Boolean=true,unlocked:Boolean=true,active:()->Boolean={true}) =
        Adapter.inspect(candidate,w,5,current,now,owner,unlocked,active)
    val result=inspect() as Adapter.Verdict.Hypothesis
    val plan=result.proposal as Core.Proposal.Plan
    expect(plan.steps.size==1 && plan.steps.first().capabilityId=="audio.media.set_volume")
    expect(plan.steps.first().expectedEffects.single().value=="5")
    expect(plan.steps.size<=4 && !result.authorityGranted && !result.deviceEffectVerified)
    expect(inspect(current=6) is Adapter.Verdict.Rejected)
    expect(inspect(owner=false) is Adapter.Verdict.Rejected)
    expect(inspect(unlocked=false) is Adapter.Verdict.Rejected)
    expect(inspect(active={false}) is Adapter.Verdict.Rejected)
    expect(inspect(w=world(1)) is Adapter.Verdict.Rejected)
    expect(inspect(w=world(now+1)) is Adapter.Verdict.Rejected)
    expect(inspect(w=world(source=Core.Source.MEMORY_OR_MODEL)) is Adapter.Verdict.Rejected)
    expect(inspect(w=Core.World(5,emptyList())) is Adapter.Verdict.Rejected)
    var activeChecks=0
    expect(inspect(active={ ++activeChecks==1 }) is Adapter.Verdict.Rejected)
    val unsupported=candidate.copy(capability=Contract.Capability.FLASHLIGHT_ON)
    expect(Adapter.inspect(unsupported,world(),5,5,now,true,true,{true}) is Adapter.Verdict.Rejected)
    // Neural candidate → existing goal core → existing read-only handoff.
    // Synthetic world only. No Android authority is ever granted.
    fun synapse(p:Contract.Proposal=candidate,w:Core.World=world(),current:Long=5,
                owner:Boolean=true,active:()->Boolean={true}) =
        Adapter.inspectHandoffReadOnly(p,w,17,5,current,now,owner,true,active)
    val link=synapse().getOrThrow()
    expect(link is io.jarvis.mobile.agent.runtime.cognitive.CognitiveStepHandoff.Verdict.RequiresNativeGate)
    link as io.jarvis.mobile.agent.runtime.cognitive.CognitiveStepHandoff.Verdict.RequiresNativeGate
    expect(link.capabilityId=="audio.media.set_volume" &&
        link.action==io.jarvis.mobile.agent.Action.SetVolume(50))
    expect(!link.authorityGranted && !link.deviceEffectVerified && !link.nativeConfirmationSatisfied)
    expect(io.jarvis.mobile.agent.runtime.cognitive.CognitiveStepHandoff.runtimeEntry()==
        io.jarvis.mobile.agent.runtime.cognitive.CognitiveStepHandoff.Verdict.Disabled)
    val down=candidate.copy(capability=Contract.Capability.VOLUME_DOWN,slots=Contract.Slots(direction=Contract.Direction.DOWN,relativeSteps=1))
    val downLink=synapse(p=down).getOrThrow() as
        io.jarvis.mobile.agent.runtime.cognitive.CognitiveStepHandoff.Verdict.RequiresNativeGate
    expect(downLink.action==io.jarvis.mobile.agent.Action.SetVolume(30))
    // Fail closed on inconsistent model-supplied slots, even when capability is recognized.
    val wrongDirection=candidate.copy(slots=Contract.Slots(direction=Contract.Direction.DOWN,relativeSteps=1))
    val wrongSteps=candidate.copy(slots=Contract.Slots(direction=Contract.Direction.UP,relativeSteps=2))
    val missingSlots=candidate.copy(slots=Contract.Slots())
    val extraVolumeSlot=candidate.copy(slots=Contract.Slots(enabled=true,direction=Contract.Direction.UP,relativeSteps=1))
    for (bad in listOf(wrongDirection,wrongSteps,missingSlots,extraVolumeSlot)) {
        expect(Adapter.inspect(bad,world(),5,5,now,true,true,{true}) is Adapter.Verdict.Rejected)
        expect(synapse(p=bad).isFailure)
    }
    val mismatchedDown=down.copy(slots=Contract.Slots(direction=Contract.Direction.UP,relativeSteps=1))
    expect(synapse(p=mismatchedDown).isFailure)
    val vetoedCandidate=candidate.copy(constraints=setOf("negation"))
    val incompleteCandidate=candidate.copy(missingSlots=setOf("target"))
    for (bad in listOf(vetoedCandidate,incompleteCandidate)) {
        expect(Adapter.inspect(bad,world(),5,5,now,true,true,{true}) is Adapter.Verdict.Rejected)
        expect(synapse(p=bad).isFailure)
    }
    expect(synapse(current=6).isFailure)
    expect(synapse(owner=false).isFailure)
    expect(synapse(active={false}).isFailure)
    expect(synapse(w=world(time=now-6000)).isFailure)
    expect(synapse(w=world(source=Core.Source.MEMORY_OR_MODEL)).isFailure)
    expect(synapse(p=unsupported).isFailure)
    expect(synapse(w=Core.World(5,listOf(
        Core.Observation(Core.Fact("audio.media.volume.index","10"),now,Core.Source.DEVICE_ADAPTER),
        Core.Observation(Core.Fact("audio.media.volume.max","10"),now,Core.Source.DEVICE_ADAPTER)))).isFailure)
    val highResolution=Core.World(5,listOf(
        Core.Observation(Core.Fact("audio.media.volume.index","1"),now,Core.Source.DEVICE_ADAPTER),
        Core.Observation(Core.Fact("audio.media.volume.max","300"),now,Core.Source.DEVICE_ADAPTER)))
    expect(synapse(w=highResolution).isFailure) // 2/300 cannot be represented by percent
    var checksBeforeStop=0
    expect(synapse(active={ ++checksBeforeStop < 3 }).isFailure)
    // Experimental flashlight synapse: a synthetic observation, NEVER a native torch read.
    val torchKey="device.flashlight.enabled"
    fun torchWorld(value:String="false",time:Long=now,source:Core.Source=Core.Source.DEVICE_ADAPTER) =
        Core.World(6,listOf(Core.Observation(Core.Fact(torchKey,value),time,source)))
    val torchOn=Contract.Proposal(Contract.SpeechAct.COMMAND,Contract.Capability.FLASHLIGHT_ON,
        Contract.Decision.CANDIDATE_ONLY,slots=Contract.Slots(enabled=true))
    val torchOff=torchOn.copy(capability=Contract.Capability.FLASHLIGHT_OFF,
        slots=Contract.Slots(enabled=false))
    fun torch(p:Contract.Proposal=torchOn,w:Core.World=torchWorld(),epoch:Long=5,
              owner:Boolean=true,unlocked:Boolean=true,active:()->Boolean={true}) =
        Adapter.inspectHandoffReadOnly(p,w,18,5,epoch,now,owner,unlocked,active)
    val onHandoff=torch().getOrThrow() as
        io.jarvis.mobile.agent.runtime.cognitive.CognitiveStepHandoff.Verdict.RequiresNativeGate
    expect(onHandoff.capabilityId=="device.flashlight.set" &&
        onHandoff.action==io.jarvis.mobile.agent.Action.SetFlashlight(true))
    expect(!onHandoff.authorityGranted && !onHandoff.deviceEffectVerified &&
        !onHandoff.nativeConfirmationSatisfied)
    val offHandoff=torch(p=torchOff,w=torchWorld("true")).getOrThrow() as
        io.jarvis.mobile.agent.runtime.cognitive.CognitiveStepHandoff.Verdict.RequiresNativeGate
    expect(offHandoff.action==io.jarvis.mobile.agent.Action.SetFlashlight(false))
    expect(!offHandoff.authorityGranted && !offHandoff.deviceEffectVerified)
    // Already enabled/disabled never becomes a new Android action candidate.
    expect(torch(w=torchWorld("true")).isFailure)
    expect(torch(p=torchOff,w=torchWorld("false")).isFailure)
    expect(torch(w=torchWorld("unknown")).isFailure)
    expect(torch(w=torchWorld(time=now-5001)).isFailure)
    expect(torch(w=torchWorld(time=now+1)).isFailure)
    expect(torch(w=torchWorld(source=Core.Source.MEMORY_OR_MODEL)).isFailure)
    expect(torch(w=Core.World(6,emptyList())).isFailure)
    expect(torch(w=Core.World(6,listOf(
        Core.Observation(Core.Fact(torchKey,"false"),now,Core.Source.DEVICE_ADAPTER),
        Core.Observation(Core.Fact(torchKey,"true"),now,Core.Source.DEVICE_ADAPTER)))).isFailure)
    expect(torch(p=torchOn.copy(slots=Contract.Slots(enabled=false))).isFailure)
    expect(torch(p=torchOn.copy(slots=Contract.Slots())).isFailure)
    expect(torch(p=torchOn.copy(constraints=setOf("forbidden"))).isFailure)
    expect(torch(p=torchOn.copy(missingSlots=setOf("device"))).isFailure)
    expect(torch(p=torchOn.copy(slots=Contract.Slots(enabled=true,direction=Contract.Direction.UP))).isFailure)
    expect(torch(p=torchOn.copy(slots=Contract.Slots(enabled=true,relativeSteps=1))).isFailure)
    expect(torch(p=candidate).isFailure) // A volume suggestion cannot trigger torch.
    expect(torch(epoch=6).isFailure)
    expect(torch(owner=false).isFailure)
    expect(torch(unlocked=false).isFailure)
    expect(torch(active={false}).isFailure)
    var lateTorch=0
    expect(torch(active={ ++lateTorch < 3 }).isFailure)
    expect(io.jarvis.mobile.agent.runtime.cognitive.CognitiveStepHandoff.runtimeEntry()==
        io.jarvis.mobile.agent.runtime.cognitive.CognitiveStepHandoff.Verdict.Disabled)
    // Real shadow identity: not the cancellation epoch and not the observation epoch.
    // The neural handoff still receives no Android authority.
    val shadowTask = io.jarvis.mobile.agent.runtime.TaskContext.begin(5)
    expect(shadowTask.taskId > 0 && shadowTask.cancellationEpoch == 5L &&
        shadowTask.taskId != shadowTask.cancellationEpoch && shadowTask.requestGeneration > 0)
    expect(shadowTask.taskId != world().epoch)
    expect(!shadowTask.authorityGranted &&
        !io.jarvis.mobile.agent.runtime.TaskContext.authorityFor(shadowTask.taskId))
    val identified = Adapter.inspectHandoffReadOnly(
        candidate, world(), shadowTask.taskId, shadowTask.cancellationEpoch, 5, now, true, true, { true }
    ).getOrThrow() as io.jarvis.mobile.agent.runtime.cognitive.CognitiveStepHandoff.Verdict.RequiresNativeGate
    expect(identified.taskId == shadowTask.taskId && identified.cancellationEpoch == 5L)
    expect(identified.snapshotEpoch == world().epoch && identified.taskId != identified.snapshotEpoch)
    expect(!identified.authorityGranted && !identified.deviceEffectVerified &&
        !identified.nativeConfirmationSatisfied)
    // OFF does not read input activity, load any model, enqueue or affect a route.
    val observerEpoch = io.jarvis.mobile.agent.AgentCommandCancellation.snapshot()
    var read=0;var calls=0
    Observer.install(null);Observer.observe("включи свет",observerEpoch) {read++;true}
    expect(read==0 && calls==0)
    Observer.install { _,_,_ ->calls++ }
    Observer.observe("",observerEpoch) {true};Observer.observe("а".repeat(129),observerEpoch) {true}
    expect(calls==0)
    Observer.observe("фонарь",observerEpoch) {false};expect(calls==0)
    Observer.observe("фонарь",observerEpoch + 1) {true};expect(calls==0)
    Observer.observe("фонарь",observerEpoch) {true};expect(calls==1)
    var oldActive:(()->Boolean)?=null
    Observer.install { _,_,valid ->oldActive=valid }
    Observer.observe("первый",observerEpoch) {true}
    val first=oldActive!!;expect(first())
    Observer.observe("второй",observerEpoch) {true};expect(!first())
    val second=oldActive!!;Observer.install(null);expect(!second())
    Observer.install { _,_,_ ->error("optional backend failed") }
    expect(runCatching { Observer.observe("фонарь",observerEpoch) {true} }.isSuccess)
    expect(runCatching { Observer.observe("фонарь",observerEpoch) {error("cancel callback failed")} }.isSuccess)
    Observer.install(null)
    expect(Contract.Decision.entries.none { it.name in setOf("AUTHORIZED","EXECUTED","SUCCESS") })
    println("LOCAL BRAIN BOUNDARY: $checks/$checks PASS; synthetic worlds only, no Android dispatch")
}

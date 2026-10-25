import io.jarvis.mobile.agent.*
import io.jarvis.mobile.voice.*
import kotlin.random.Random
fun main(){
 val seed=20261011;val r=Random(seed);var checks=0
 repeat(10000){ iteration ->
  try{
   val gate=io.jarvis.mobile.security.OwnerGate(android.content.Context())
   val cfg=io.jarvis.mobile.BuildConfig
   val session=io.jarvis.mobile.openai.OpenAiSession("fixture-account-"+r.nextInt(20))
   cfg.OWNER_DEVICE_SHA256="";cfg.OWNER_ACCOUNT_SHA256=""
   check(!gate.canExecuteAndroidActions(session));checks++
   cfg.OWNER_DEVICE_SHA256="fixture-device";cfg.OWNER_ACCOUNT_SHA256=gate.accountFingerprint(session)
   check(gate.canExecuteAndroidActions(session));checks++
   check(gate.authorizationStatus(null)=="NO_OPENAI_SESSION");checks++
   cfg.OWNER_ACCOUNT_SHA256="wrong-account"
   check(!gate.canExecuteAndroidActions(session));checks++
   cfg.OWNER_DEVICE_SHA256="wrong-device"
   check(gate.authorizationStatus(session)=="DEVICE_MISMATCH");checks++
   ConfirmationTicketGate.resetForTest()
   val tap=Action.Tap(r.nextFloat()*100,r.nextFloat()*100)
   val epoch=AgentCommandCancellation.snapshot()
   val photo=r.nextBoolean()
   val ticket=checkNotNull(ConfirmationTicketGate.issue(tap,epoch,if(photo)"Подтвердить съёмку фотографии" else "Подтвердить нажатие"))
   check(ticket.cameraCaptureAuthorized==photo);checks++
   val cancelled=r.nextBoolean();if(cancelled)AgentCommandCancellation.cancel()
   check(ConfirmationTicketGate.consume(ticket,tap)==!cancelled);checks++
   check(!ConfirmationTicketGate.consume(ticket,tap));checks++
   check(!ActionSafetyPolicy.canDispatchObservedTap(tap,"Фото",false));checks++
   check(!ActionSafetyPolicy.canDispatchObservedTap(tap,"",true));checks++
   check(ActionSafetyPolicy.canDispatchObservedTap(tap,"Фото",true));checks++
   check(ActionTrustPolicyV2.decide(tap,"Фото",true)==ActionTrustPolicyV2.Decision.CONFIRM);checks++
   check(VoiceWakePhrase.commandAfterWake("джарвис открой "+iteration)!=null);checks++
   check(VoiceWakePhrase.commandAfterWake("расскажи про джарвис "+iteration)==null);checks++
   check(VoiceStopPhrases.matches("стоп джарвис"));checks++
   val timed=checkNotNull(ConfirmationTicketGate.issue(tap,AgentCommandCancellation.snapshot()))
   check(!ConfirmationTicketGate.consume(timed,Action.Home));checks++
   val age=listOf(-1L,0L,119999999999L,120000000000L,120000000001L)[r.nextInt(5)]
   check(ConfirmationTicketGate.consumeAtForTest(timed,tap,timed.issuedAtNanos+age)==(age>=0 && age<120000000000L));checks++
  }catch(t:Throwable){throw AssertionError("seed=$seed iteration=$iteration",t)}
 }
 println("STRESS: seed=$seed iterations=10000 assertions=$checks PASS; pure policy only, no Android callbacks")
}

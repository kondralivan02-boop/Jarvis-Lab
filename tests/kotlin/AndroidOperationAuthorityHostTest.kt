package io.jarvis.mobile.agent
import android.content.Context
import android.content.TestPlatform
fun main() {
 val ctx=Context(); var count=0
 fun test(name:String,f:()->Unit) {
  ConfirmationTicketGate.resetForTest();TestPlatform.applicationId="io.jarvis.mobile.lab";TestPlatform.owner=true;TestPlatform.session=true
  TestPlatform.permission=true;TestPlatform.locked=false;TestPlatform.target="target"
  f();count++;println("PASS: $name")
 }
 fun approved(action:Action):ConfirmationTicketGate.Ticket {
  val b=AndroidOperationAuthority.snapshot(ctx,action)
  val t=checkNotNull(ConfirmationTicketGate.issue(action,AgentCommandCancellation.snapshot(),AndroidOperationAuthority.confirmationText(action,"button"),b))
  check(ConfirmationTicketGate.consume(t,action));return t
 }
 fun run(a:Action,t:ConfirmationTicketGate.Ticket?=null,f:(Boolean)->Result<String> = {Result.success("sent")}) =
  AndroidOperationAuthority.execute(ctx,a,t,AgentCommandCancellation.snapshot(),f)
 test("non-Lab owner checked at native root") { TestPlatform.applicationId="io.jarvis.mobile";TestPlatform.owner=false;var called=false
  check(run(Action.Home) { called=true;Result.success("sent") }.exceptionOrNull() is SecurityException);check(!called) }
 test("non-Lab missing owner session denied") { TestPlatform.applicationId="io.jarvis.mobile";TestPlatform.session=false;check(run(Action.Home).isFailure) }
 test("DiagnosticsLab does not inherit local Lab authority") {
  TestPlatform.applicationId="io.jarvis.mobile.diagnostics.lab";TestPlatform.session=false;check(run(Action.Home).isFailure)
 }
 test("Lab offline actions do not require cloud session or device binding") {
  TestPlatform.session=false;TestPlatform.owner=false;check(run(Action.Home).isSuccess)
  check(run(Action.SetFlashlight(true)).isSuccess)
 }
 test("raw service and native calls without lease denied") {
  check(runCatching { AndroidOperationAuthority.requireServiceDispatch(ctx,Action.Home) }.isFailure)
  check(runCatching { AndroidOperationAuthority.requireNativeDispatch(ctx,Action.Home) }.isFailure) }
 test("sensitive read requires actual accepted ticket") { check(run(Action.ReadNotifications).isFailure) }
 test("scope exact and service lease once") { check(run(Action.Home) {
  check(runCatching { AndroidOperationAuthority.requireServiceDispatch(ctx,Action.Back) }.isFailure)
  AndroidOperationAuthority.requireServiceDispatch(ctx,Action.Home)
  check(runCatching { AndroidOperationAuthority.requireServiceDispatch(ctx,Action.Home) }.isFailure)
  Result.success("sent") }.isSuccess) }
 test("permission change burns confirmation") {
  val a=Action.ReadNotifications;val t=approved(a);TestPlatform.permission=false
  check(run(a,t).isFailure);TestPlatform.permission=true;check(run(a,t).isFailure) }
 test("target changes after confirmation denied") {
  val a=Action.ReadNotifications;val t=approved(a);TestPlatform.target="changed";check(run(a,t).isFailure) }
 test("lease removed on executor exception") {
  check(run(Action.Home) { throw IllegalStateException("synthetic") }.isFailure)
  check(runCatching { AndroidOperationAuthority.requireNativeDispatch(ctx,Action.Home) }.isFailure)
  check(run(Action.Home).isSuccess) }
 test("nested execution denied without losing outer lease") {
  check(run(Action.Home) {
   check(run(Action.Back).isFailure);AndroidOperationAuthority.requireServiceDispatch(ctx,Action.Home);Result.success("sent")
  }.isSuccess) }
 test("lock blocks UI but preserves allowed non-UI control") {
  TestPlatform.locked=true;check(run(Action.Home).isFailure);check(run(Action.SetFlashlight(false)).isSuccess) }
 test("generic confirmation grants no photo authority") {
  val a=Action.ReadNotifications;val t=approved(a)
  check(run(a,t) { photo -> check(!photo && !AndroidOperationAuthority.photoAuthorized());Result.success("sent") }.isSuccess)
 }
 test("photo authority only for shutter-specific accepted operation") {
  val a=Action.ClickViewId("camera:id/shutter_button");val t=approved(a)
  check(t.cameraCaptureAuthorized)
  check(run(a,t) { photo -> check(photo && AndroidOperationAuthority.photoAuthorized());Result.success("sent") }.isSuccess)
  check(!AndroidOperationAuthority.photoAuthorized())
 }
 test("STOP during dispatch blocks service use") {
  check(run(Action.Home) { AgentCommandCancellation.cancel()
   check(runCatching { AndroidOperationAuthority.requireServiceDispatch(ctx,Action.Home) }.isFailure);Result.success("sent") }.isSuccess)
 }
 test("STOP blocks delayed native API after initial authorization") {
  val result=run(Action.Home) { AgentCommandCancellation.cancel();AndroidOperationAuthority.revalidateNative(ctx);Result.success("sent") }
  check(result.exceptionOrNull() is java.util.concurrent.CancellationException)
 }
 test("permission changes block delayed native API") {
  check(run(Action.Home) { TestPlatform.permission=false;AndroidOperationAuthority.revalidateNative(ctx);Result.success("sent") }.isFailure)
 }
 test("resolved notification must match approved object") {
  val a=Action.ReadNotifications;val t=approved(a)
  check(run(a,t) { AndroidOperationAuthority.requireBoundContext("substituted");Result.success("sent") }.isFailure)
 }
 test("app launch window event does not cancel an unconfirmed media operation") {
  check(run(Action.MediaPlayApp("org.synthetic.player")) {
   ConfirmationTicketGate.invalidateForWindowChange() // expected launch transition, not STOP
   AndroidOperationAuthority.revalidateNative(ctx);Result.success("sent")
  }.isSuccess)
 }
 test("non-window revocation blocks unconfirmed compound operation") {
  check(run(Action.MediaPlayApp("org.synthetic.player")) {
   ConfirmationTicketGate.invalidateAll();AndroidOperationAuthority.revalidateNative(ctx);Result.success("sent")
  }.isFailure)
 }
 test("window event still revokes confirmed operation before native use") {
  val a=Action.ReadNotifications;val t=approved(a)
  check(run(a,t) { ConfirmationTicketGate.invalidateAll();AndroidOperationAuthority.revalidateNative(ctx);Result.success("sent") }.isFailure)
 }
 println("ANDROID AUTHORITY HOST STUB: $count PASS; Android runtime NOT RUN")
}

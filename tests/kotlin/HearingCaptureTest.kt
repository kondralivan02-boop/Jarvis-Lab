import io.jarvis.mobile.hearing.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
fun main(){
 val ring=PcmRing(3);ring.append(shortArrayOf(1,2,3,4,5),5);check(ring.snapshot().contentEquals(shortArrayOf(3,4,5)))
 ring.clear();check(ring.size==0)
 var checks=2
 repeat(3){
  val stopped=CountDownLatch(1);var released=false
  val engine=PcmCapture {object:PcmSource{
   override fun start(){}
   override fun read(buffer:ShortArray):Int{stopped.await();return -1}
   override fun stop(){stopped.countDown()}
   override fun close(){released=true}
  }}
  val done=CountDownLatch(1)
  check(engine.start(30){check(released);check(!engine.isBusy());check(!PcmCapture.anyBusy());done.countDown()});checks++
  check(!engine.start(30){});checks++
  check(done.await(2,TimeUnit.SECONDS));checks++
  engine.close();check(!engine.start(30){});checks++
 }
 // One global capture lease; explicit cancellation releases before fallback/TTS.
 val readEntered=CountDownLatch(1);val stopRead=CountDownLatch(1);val captureEnded=CountDownLatch(1)
 var sourceClosed=false
 val capture=PcmCapture {object:PcmSource {
  override fun start(){}
  override fun read(b:ShortArray):Int{readEntered.countDown();stopRead.await();return -1}
  override fun stop(){stopRead.countDown()}
  override fun close(){sourceClosed=true}
 }}
 capture.start {check(sourceClosed && !PcmCapture.anyBusy());captureEnded.countDown()}
 check(readEntered.await(2,TimeUnit.SECONDS));checks++
 val competing=PcmCapture {throw IllegalStateException("must not acquire source")}
 check(!competing.start{});checks++
 capture.cancel() // same close-before-TTS barrier used by service
 check(captureEnded.await(2,TimeUnit.SECONDS));checks++
 capture.close();competing.close()
 val blocked=CountDownLatch(1);val released=CountDownLatch(1);var staleCallback=false
 val dying=PcmCapture {object:PcmSource {
  override fun start(){}
  override fun read(b:ShortArray):Int{blocked.await();return -1}
  override fun stop(){blocked.countDown()}
  override fun close(){released.countDown()}
 }}
 dying.start{staleCallback=true};dying.close()
 check(released.await(2,TimeUnit.SECONDS));checks++
 check(!staleCallback);checks++
 val failed=PcmCapture {throw IllegalStateException("missing source")};val done=CountDownLatch(1)
 failed.start {check(it.error);done.countDown()};check(done.await(2,TimeUnit.SECONDS));checks++;failed.close()
 val segmenter=EnergySegments()
 repeat(10){check(segmenter.accept(ShortArray(320),320)==null)};checks++
 val loud=ShortArray(320){1000}
 repeat(3){segmenter.accept(loud,320)}
 var ended:ShortArray?=null
 repeat(10){ended=segmenter.accept(ShortArray(320),320)?:ended}
 check(ended!=null && ended!!.size<=48000);checks++
 check(segmenter.finish()==null);checks++
 val longSpeech=EnergySegments();var completed=0
 repeat(200){longSpeech.accept(loud,320)?.let{check(it.size<=48000);completed++}}
 check(completed>=1);checks++
 println("Hearing capture JVM: $checks checks PASS; no Android microphone exercised")
}

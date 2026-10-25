import io.jarvis.mobile.hearing.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

fun main() {
 var passed=0
 fun test(name:String, block:()->Unit){block();passed++;println("PASS $name")}
 fun await(l:CountDownLatch){check(l.await(3,TimeUnit.SECONDS))}
 class Backend: HearingBackend {
  var input:ShortArray?=null;var closed=false
  override fun begin(){}
  override fun accept(frame:ShortArray):ShortArray?=frame.copyOf().also { input=it }
  override fun decode(segment:ShortArray)="Джарвис выключи фонарик"
  override fun reset(){}
  override fun close(){closed=true}
 }
 test("speech indicator follows backend evidence and clears before decoding") {
  val done=CountDownLatch(1);val activity=mutableListOf<Boolean>();var recognizing=false
  val engine=HearingEngine({object:PcmSource{
   override fun start(){}
   override fun read(buffer:ShortArray):Int{buffer.fill(1);return buffer.size}
   override fun stop(){}
   override fun close(){}
  }},{object:HearingBackend by Backend(){
   override fun speechActive()=true
   override fun decode(segment:ShortArray):String{check(activity.last()==false && recognizing);return "тест"}
  }},onSpeechActivity={activity+=it},onRecognizing={recognizing=true})
  engine.start{check(activity==listOf(true,false));done.countDown()};await(done);engine.close()
 }
 test("bounded neural segmentation, silence and max utterance discard") {
  val gate=NeuralSpeechSegments();val frame=ShortArray(512){2000}
  repeat(20){check(gate.accept(frame,0f)==null)}
  repeat(3){check(gate.accept(frame,0.9f)==null)}
  var segment:ShortArray?=null
  repeat(40){segment=gate.accept(frame,0f)?:segment}
  check(segment!=null && segment!!.size<=160000)
  gate.reset();repeat(400){check(gate.accept(frame,1f)==null)}
  check(gate.truncated==1)
  repeat(40){check(gate.accept(frame,0f)==null)}
  check(gate.accept(frame,Float.NaN)==null)
 }
 test("source release precedes inference and callback; segment zeroized") {
  var released=false;val done=CountDownLatch(1);val backend=Backend()
  val engine=HearingEngine({object:PcmSource{
   override fun start(){}
   override fun read(buffer:ShortArray):Int{buffer.fill(7);return buffer.size}
   override fun stop(){}
   override fun close(){released=true}
  }},{object:HearingBackend by backend{
   override fun decode(segment:ShortArray):String{check(released && !PcmCapture.anyBusy());return backend.decode(segment)}
  }})
  check(engine.start {check(released && it.text.endsWith("выключи фонарик"));check(backend.input!!.all{it==0.toShort()});done.countDown()})
  await(done);engine.close()
 }
 test("cancel blocked read, no stale result, global microphone exclusion") {
  val reading=CountDownLatch(1);val stop=CountDownLatch(1);val done=CountDownLatch(1);var released=false
  val engine=HearingEngine({object:PcmSource{
   override fun start(){}
   override fun read(buffer:ShortArray):Int{reading.countDown();stop.await();return -1}
   override fun stop(){stop.countDown()}
   override fun close(){released=true}
  }},{Backend()})
  engine.start{check(it.cancelled && it.text.isEmpty() && released);done.countDown()};await(reading)
  val competitor=PcmCapture{error("must not acquire")};check(!competitor.start{})
  engine.cancel();await(done);engine.close();competitor.close()
 }
 test("timeout unblocks source without fabricated transcript") {
  val stop=CountDownLatch(1);val done=CountDownLatch(1)
  val engine=HearingEngine({object:PcmSource{
   override fun start(){}
   override fun read(buffer:ShortArray):Int{stop.await();return -1}
   override fun stop(){stop.countDown()}
   override fun close(){}
  }},{Backend()})
  engine.start(30){check(it.cancelled && !it.error && it.text.isEmpty());done.countDown()};await(done);engine.close()
 }
 test("missing model releases lease and reports actual failure") {
  val done=CountDownLatch(1)
  val engine=HearingEngine({error("must not open microphone")},{throw java.io.FileNotFoundException("model")})
  engine.start{check(it.error && it.text.isEmpty() && !PcmCapture.anyBusy());done.countDown()};await(done);engine.close()
 }
 test("close during model load suppresses callback, releases backend") {
  val loading=CountDownLatch(1);val resume=CountDownLatch(1);val released=CountDownLatch(1)
  val engine=HearingEngine({error("cancelled before capture")},{
   loading.countDown();resume.await();object:HearingBackend by Backend(){override fun close(){released.countDown()}}
  })
  engine.start{error("stale callback")};await(loading);engine.close();resume.countDown();await(released)
  check(!engine.start{})
 }
 test("cancel during inference suppresses late command and wipes samples") {
  val decoding=CountDownLatch(1);val resume=CountDownLatch(1);val done=CountDownLatch(1);val b=Backend()
  val engine=HearingEngine({object:PcmSource{
   override fun start(){}
   override fun read(buffer:ShortArray):Int{buffer.fill(1);return buffer.size}
   override fun stop(){}
   override fun close(){}
  }},{object:HearingBackend by b{override fun decode(segment:ShortArray):String{decoding.countDown();resume.await();return "опасная команда"}}})
  engine.start{check(it.cancelled && it.text.isEmpty());check(b.input!!.all{it==0.toShort()});done.countDown()}
  await(decoding);engine.cancel();resume.countDown();await(done);engine.close()
 }
 test("missing or corrupt actual model asset fails before native initialization") {
  check(runCatching { HearingModelIntegrity.verify { throw java.io.FileNotFoundException("missing") } }.isFailure)
  check(runCatching { HearingModelIntegrity.verify { java.io.ByteArrayInputStream(byteArrayOf(1,2,3)) } }.isFailure)
 }
 test("close blocked read releases source and backend without callback") {
  val reading=CountDownLatch(1);val stop=CountDownLatch(1);val closed=CountDownLatch(1);var released=false
  val engine=HearingEngine({object:PcmSource{
   override fun start(){}
   override fun read(buffer:ShortArray):Int{reading.countDown();stop.await();return -1}
   override fun stop(){stop.countDown()}
   override fun close(){released=true}
  }},{object:HearingBackend by Backend(){override fun close(){check(released);closed.countDown()}}})
  engine.start{error("closed callback")};await(reading);engine.close();await(closed)
 }
 test("repeated turns reuse one backend and release every source") {
  var models=0;var releases=0
  val engine=HearingEngine({object:PcmSource{
   override fun start(){}
   override fun read(buffer:ShortArray):Int{buffer.fill(9);return buffer.size}
   override fun stop(){}
   override fun close(){releases++}
  }},{models++;Backend()})
  repeat(3){val done=CountDownLatch(1);check(engine.start{check(!it.error);done.countDown()});await(done)}
  check(models==1 && releases==3);engine.close()
 }
 test("cold-start callbacks only mark microphone after first real samples") {
   val events=java.util.Collections.synchronizedList(mutableListOf<String>())
   val done=CountDownLatch(1)
   val engine=HearingEngine({object:PcmSource{
     override fun start(){events+="source-start"}
     override fun read(buffer:ShortArray):Int{buffer.fill(7);return buffer.size}
     override fun stop(){}
     override fun close(){}
   }},{Backend()},onBackendReady={events+="model-ready"},
     onCaptureStarted={events+="microphone-started"},
     onFirstPcmFrame={events+="first-pcm"})
   check(engine.start {check(events.toList()==listOf("model-ready","source-start","microphone-started","first-pcm"));done.countDown()})
   await(done);engine.close()
 }
 test("cancel acquisition completes before loader and late backend closes once") {
  val entered=CountDownLatch(1);val release=CountDownLatch(1);val done=CountDownLatch(1)
  val disposed=CountDownLatch(1);val closes=java.util.concurrent.atomic.AtomicInteger()
  val engine=HearingEngine({error("no capture after cancel")},{
   entered.countDown();check(release.await(3,TimeUnit.SECONDS))
   object:HearingBackend by Backend(){override fun close(){closes.incrementAndGet();disposed.countDown()}}
  })
  try {
   check(engine.start{check(it.cancelled && it.text.isEmpty());done.countDown()});await(entered)
   check(!PcmCapture.anyBusy()) { "model acquisition must not reserve microphone" }
   engine.cancel();await(done);check(!engine.isBusy())
   repeat(50){check(!engine.start{error("queued stale turn")})}
  } finally {engine.close();release.countDown();await(disposed)}
  check(closes.get()==1 && !PcmCapture.anyBusy())
 }
 test("acquisition timeout is independent of capture and preserves another microphone lease") {
  val entered=CountDownLatch(1);val release=CountDownLatch(1);val done=CountDownLatch(1)
  val disposed=CountDownLatch(1);val reading=CountDownLatch(1);val stop=CountDownLatch(1)
  val captureDone=CountDownLatch(1);val calls=java.util.concurrent.atomic.AtomicInteger()
  val engine=HearingEngine({error("timed out loader must not capture")},{
   entered.countDown();check(release.await(3,TimeUnit.SECONDS))
   object:HearingBackend by Backend(){override fun close(){disposed.countDown()}}
  },backendTimeoutMs=100)
  val replacement=HearingEngine({error("duplicate source")},{error("duplicate backend")})
  val capture=PcmCapture{object:PcmSource{
   override fun start(){}
   override fun read(buffer:ShortArray):Int{reading.countDown();stop.await();return -1}
   override fun stop(){stop.countDown()}
   override fun close(){}
  }}
  try {
   check(engine.start(30_000){check(it.cancelled && it.text.isEmpty());calls.incrementAndGet();done.countDown()})
   await(entered);check(!replacement.start{})
   check(capture.start(1000){captureDone.countDown()});await(reading)
   await(done);check(!engine.isBusy() && PcmCapture.anyBusy())
   release.countDown();await(disposed)
   engine.close();check(PcmCapture.anyBusy()) { "late cleanup released another capture's lease" }
   capture.cancel();await(captureDone);check(calls.get()==1)
  } finally {release.countDown();engine.close();replacement.close();capture.close()}
 }
 println("Hearing engine JVM: $passed scenarios PASS; fake source/backend, not ASR accuracy")
}

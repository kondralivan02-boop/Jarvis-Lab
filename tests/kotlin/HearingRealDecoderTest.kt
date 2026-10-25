import io.jarvis.mobile.hearing.*
import io.jarvis.mobile.voice.VoiceWakePhrase
import io.jarvis.mobile.voice.VoiceStopPhrases
import java.io.File
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.AudioFormat
fun main(args:Array<String>) {
 HearingModelIntegrity.verify { File(it).inputStream() }
 val start=System.nanoTime()
 val backend=LabHearingBackend(android.content.Context())
 println("REAL native model load_ms="+(System.nanoTime()-start)/1_000_000)
 var failures=0;var correct=0
 val expected=mapOf("piper-on.wav" to "джарвис включи фонарик", "piper-off.wav" to "джарвис выключи фонарик",
  "piper-stop.wav" to "стоп джарвис", "piper-hi.wav" to "джарвис", "piper-no-wake.wav" to "в комнате тихо",
  "hearing-wake-on.wav" to "джарвис включи фонарик", "hearing-wake-off.wav" to "джарвис выключи фонарик",
  "hearing-stop.wav" to "стоп джарвис", "0.wav" to "я тебя люблю",
  "1.wav" to "родион потапыч высчитывал каждый новый вершок углубления и давно определил про себя")
 fun normalized(s:String)=s.lowercase().replace(Regex("[^\\p{L}\\p{N}]+")," ").trim()
 try {
  backend.begin()
  repeat(64){check(backend.accept(ShortArray(512))==null)}
  println("PASS real Silero silence rejection")
  for(path in args){
   val wav=AudioSystem.getAudioInputStream(File(path))
   check(wav.format.channels==1 && wav.format.sampleSizeInBits==16 && !wav.format.isBigEndian)
   val rate=wav.format.sampleRate.toDouble();val raw=wav.use{it.readBytes()}
   val count=raw.size/2
   val samples=ShortArray((count.toDouble()*16000/rate).toInt()) { j ->
    val i=(j*rate/16000).toInt().coerceAtMost(count-1)*2
    (((raw[i+1].toInt() and 255) shl 8) or (raw[i].toInt() and 255)).toShort()
   }
   val padded=ShortArray(samples.size+32000);samples.copyInto(padded)
   println("REFERENCE full-file=${File(path).name} text=${backend.decode(samples)}")
   backend.begin();var segments=0;val texts=mutableListOf<String>()
   for(offset in 0..padded.size-512 step 512){
    val frame=padded.copyOfRange(offset,offset+512)
    val segment=backend.accept(frame);frame.fill(0)
    if(segment!=null){
     println("SEGMENT samples=${segment.size} end_sample=${offset+512}")
     val t=System.nanoTime();val text=backend.decode(segment);segment.fill(0);segments++
     println("REAL ASR fixture=${File(path).name} decode_ms=${(System.nanoTime()-t)/1_000_000} text=$text")
     texts.add(text)
    }
   }
   val actual=normalized(texts.joinToString(" "))
   val target=checkNotNull(expected[File(path).name]){"Unlabelled fixture"}
   val phraseOk=actual==target
   val routingOk=when(File(path).name){
    "piper-on.wav", "hearing-wake-on.wav" -> VoiceWakePhrase.commandAfterWake(actual)=="включи фонарик"
    "piper-off.wav", "hearing-wake-off.wav" -> VoiceWakePhrase.commandAfterWake(actual)=="выключи фонарик"
    "piper-stop.wav", "hearing-stop.wav" -> VoiceStopPhrases.matches(actual)
    "piper-hi.wav" -> VoiceWakePhrase.commandAfterWake(actual)==""
    else -> VoiceWakePhrase.commandAfterWake(actual)==null
   }
   if(phraseOk && routingOk){correct++;println("PHRASE/WAKE PASS ${File(path).name}")}
   else {failures++;println("PHRASE/WAKE FAIL ${File(path).name}: expected=$target actual=$actual routing=$routingOk")}
   println(File("/proc/self/status").readLines().filter{it.startsWith("VmRSS:") || it.startsWith("VmHWM:")}.joinToString("; "))
   samples.fill(0);padded.fill(0);raw.fill(0)
  }
 } finally { backend.close() }
 println("Real Silero + Russian Zipformer inference executed; phrase correctness PASS=$correct FAIL=$failures; not device accuracy")
 check(failures==0){"Labelled ASR phrase regressions failed"}
}

package io.jarvis.mobile.hearing

import android.content.Context
import io.jarvis.mobile.voice.VoiceStartupTrace
import com.k2fsa.sherpa.onnx.*

/** Official sherpa-onnx / Silero v5.1 / Russian Vosk Zipformer INT8. Worker-only. */
class LabHearingBackend(context: Context) : HearingBackend {
    private var speech = false
    override fun speechActive() = speech
    init {
        context.assets?.let { manager ->
            HearingModelIntegrity.verify { manager.open(it) }
            VoiceStartupTrace.mark(VoiceStartupTrace.Stage.ASSETS_VERIFIED)
        }
    }
    private val segments=NeuralSpeechSegments()
    private val vadContext=FloatArray(64)
    private val vad=Vad(context.assets,VadModelConfig(
        sileroVadModelConfig=SileroVadModelConfig(model="hearing/silero_vad.onnx"),numThreads=1))
    init { VoiceStartupTrace.mark(VoiceStartupTrace.Stage.VAD_READY) }
    private val recognizer:OnlineRecognizer
    init {
        try {
            recognizer=OnlineRecognizer(context.assets,OnlineRecognizerConfig(
                modelConfig=OnlineModelConfig(
                    transducer=OnlineTransducerModelConfig(
                        encoder="hearing/encoder.int8.onnx",decoder="hearing/decoder.onnx",joiner="hearing/joiner.int8.onnx"),
                    tokens="hearing/tokens.txt",numThreads=2,debug=false,provider="cpu",modelType="zipformer2"),
                enableEndpoint=false))
            VoiceStartupTrace.mark(VoiceStartupTrace.Stage.ASR_READY)
        } catch(t:Throwable) { vad.release();throw t }
    }
    override fun begin() = reset()
    override fun accept(frame:ShortArray):ShortArray? {
        // Silero v5.1 official wrapper: 64 previous samples + 512 samples at 16 kHz.
        val floats=FloatArray(576)
        vadContext.copyInto(floats)
        for(i in frame.indices) floats[i+64]=frame[i]/32768f
        return try {
            val probability=vad.compute(floats)
            speech = probability.isFinite() && probability >= 0.5f
            floats.copyInto(vadContext,0,512,576)
            segments.accept(frame,probability)
        } finally { floats.fill(0f) }
    }
    override fun decode(segment:ShortArray):String {
        val floats=FloatArray(segment.size){segment[it]/32768f}
        val stream=recognizer.createStream()
        return try {
            stream.acceptWaveform(floats,16000)
            stream.acceptWaveform(FloatArray(12800),16000)
            stream.inputFinished()
            while(recognizer.isReady(stream)) recognizer.decode(stream)
            recognizer.getResult(stream).text.trim()
        } finally { floats.fill(0f);stream.release() }
    }
    override fun reset() { speech=false;segments.reset();vadContext.fill(0f);vad.reset() }
    override fun close() { segments.reset();vadContext.fill(0f);try { recognizer.release() } finally { vad.release() } }
}

package io.jarvis.mobile.hearing

/** Segmentation uses a supplied neural VAD probability, never energy as speech evidence. */
class NeuralSpeechSegments {
    private val preroll=PcmRing(5120)
    private val utterance=ShortArray(160000)
    private var size=0
    private var speechFrames=0
    private var quietFrames=0
    private var dropping=false
    var truncated=0;private set
    fun accept(frame:ShortArray, probability:Float):ShortArray? {
        require(frame.size==512)
        val speech=probability.isFinite() && probability>=0.5f
        if(dropping) {
            if(speech) quietFrames=0 else quietFrames++
            if(quietFrames>=40) reset()
            return null
        }
        if(size==0) {
            preroll.append(frame,frame.size)
            speechFrames=if(speech) speechFrames+1 else 0
            if(speechFrames>=3) {
                val pre=preroll.snapshot();pre.copyInto(utterance);size=pre.size;pre.fill(0);preroll.clear()
            }
            return null
        }
        if(size+frame.size>utterance.size) {
            reset();dropping=true;truncated++ // Never execute a clipped half-command.
            return null
        }
        frame.copyInto(utterance,size);size+=frame.size
        quietFrames=if(speech) 0 else quietFrames+1
        if(quietFrames<40) return null
        val segment=utterance.copyOf(size);reset();return segment
    }
    fun reset() { preroll.clear();utterance.fill(0);size=0;speechFrames=0;quietFrames=0;dropping=false }
}

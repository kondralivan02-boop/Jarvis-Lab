package io.jarvis.mobile.hearing

/** Experimental energy gate, NOT a verified human-speech/wake classifier. */
class EnergySegments {
    private val preroll=PcmRing(2560) // 160ms at16kHz
    private val segment=ShortArray(48000) // at most3s
    private var length=0;private var high=0;private var silence=0
    var maxRms=0.0;private set
    fun accept(frame:ShortArray,count:Int):ShortArray?{
        require(count in 1..frame.size)
        var energy=0.0;repeat(count){energy+=frame[it].toDouble()*frame[it]}
        val rms=kotlin.math.sqrt(energy/count);maxRms=maxOf(maxRms,rms)
        preroll.append(frame,count)
        val loud=rms>=500.0
        if(length==0){
            high=if(loud)high+1 else 0
            if(high<3)return null
            val pre=preroll.snapshot();pre.copyInto(segment);length=pre.size;pre.fill(0);silence=0
        }else{
            val n=minOf(count,segment.size-length);frame.copyInto(segment,length,0,n);length+=n
            silence=if(loud)0 else silence+1
        }
        return if(length==segment.size || silence>=10)finish() else null
    }
    fun finish():ShortArray?{
        val result=if(length>0)segment.copyOf(length) else null
        segment.fill(0);preroll.clear();length=0;high=0;silence=0
        return result
    }
}

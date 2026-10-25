package io.jarvis.mobile.hearing

/** Fixed-size PCM memory, oldest samples overwritten; never persists audio. */
class PcmRing(val capacity: Int) {
    init { require(capacity > 0) }
    private val samples = ShortArray(capacity)
    private var cursor = 0
    var size = 0; private set
    @Synchronized fun append(input: ShortArray, count: Int) {
        require(count in 0..input.size)
        repeat(count) { samples[cursor] = input[it]; cursor = (cursor + 1) % capacity; size = minOf(capacity,size+1) }
    }
    @Synchronized fun snapshot(): ShortArray = ShortArray(size) { samples[(cursor-size+capacity+it)%capacity] }
    @Synchronized fun clear() { samples.fill(0); cursor=0; size=0 }
}

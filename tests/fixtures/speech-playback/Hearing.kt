package io.jarvis.mobile.hearing

/** Fail if denied/OFF tests accidentally enter real model or microphone construction. */
class AndroidPcmSource(context: android.content.Context) : PcmSource {
    init { error("No microphone expected") }
    override fun start() = Unit
    override fun read(buffer: ShortArray) = 0
    override fun stop() = Unit
    override fun close() = Unit
}
class LabHearingBackend(context: android.content.Context) : HearingBackend {
    init { error("No model expected") }
    override fun begin() = Unit
    override fun accept(frame: ShortArray): ShortArray? = null
    override fun decode(segment: ShortArray) = ""
    override fun reset() = Unit
    override fun close() = Unit
}

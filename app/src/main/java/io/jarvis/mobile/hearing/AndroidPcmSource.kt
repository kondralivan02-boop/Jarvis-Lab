package io.jarvis.mobile.hearing

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder

class AndroidPcmSource(private val context: android.content.Context) : PcmSource {
    private fun permission() {
        if(context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
            throw SecurityException("Microphone permission required")
    }
    private val record: AudioRecord
    init {
        if(context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
            throw SecurityException("Microphone permission required")
        val minimum=AudioRecord.getMinBufferSize(16000,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT)
        check(minimum>0 && minimum<=262144) { "Unsupported bounded PCM configuration" }
        record=AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,16000,
            AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT,maxOf(minimum,1280))
        if(record.state!=AudioRecord.STATE_INITIALIZED){record.release();error("AudioRecord initialization failed")}
    }
    override fun start() {
        if(context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
            throw SecurityException("Microphone permission required")
        record.startRecording()
        check(record.recordingState==AudioRecord.RECORDSTATE_RECORDING) { "AudioRecord did not enter recording state" }
    }
    override fun read(buffer: ShortArray): Int = record.read(buffer,0,buffer.size,AudioRecord.READ_BLOCKING)
    override fun stop() { if(record.recordingState==AudioRecord.RECORDSTATE_RECORDING)record.stop() }
    override fun close() = record.release()
}

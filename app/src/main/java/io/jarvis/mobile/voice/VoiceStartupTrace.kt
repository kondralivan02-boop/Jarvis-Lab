package io.jarvis.mobile.voice

/**
 * Process-local, passive startup timing. Fixed stage names and monotonic
 * durations only: no audio, transcripts, commands, owner IDs or credentials.
 * This is display/diagnostic evidence, never an authorization signal.
 */
object VoiceStartupTrace {
    enum class Stage {
        SERVICE_CREATED, FOREGROUND_READY, LISTEN_REQUESTED,
        PREWARM_REUSED, PREWARM_WAITED,
        ASSETS_VERIFIED, VAD_READY, ASR_READY,
        MODEL_READY, MICROPHONE_STARTED, FIRST_PCM, SYSTEM_READY
    }

    private var startedNanos: Long? = null
    private val stages = LinkedHashMap<Stage, Long>()

    @Synchronized
    fun begin(nowNanos: Long = System.nanoTime()) {
        startedNanos = nowNanos
        stages.clear()
    }

    @Synchronized
    fun mark(stage: Stage, nowNanos: Long = System.nanoTime()) {
        val start = startedNanos ?: return
        if (!stages.containsKey(stage)) {
            stages[stage] = ((nowNanos - start) / 1_000_000L).coerceAtLeast(0L)
        }
    }

    @Synchronized
    fun isListeningReady(): Boolean =
        stages.containsKey(Stage.FIRST_PCM) || stages.containsKey(Stage.SYSTEM_READY)

    @Synchronized
    fun diagnostic(): String {
        if (startedNanos == null) return "not measured"
        val ready = stages[Stage.FIRST_PCM] ?: stages[Stage.SYSTEM_READY]
        val measurements = Stage.entries.mapNotNull { stage ->
            stages[stage]?.let { "${stage.name.lowercase()}_ms=$it" }
        }
        return ("tap_to_listening_ms=" + (ready?.toString() ?: "pending") +
            "; " + measurements.joinToString(" ")).trimEnd()
    }
}

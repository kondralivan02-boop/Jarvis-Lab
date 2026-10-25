package io.jarvis.mobile.lab

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import io.jarvis.mobile.agent.runtime.AndroidVolumeSampler
import io.jarvis.mobile.agent.runtime.CognitiveShadowPort
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lab-only, explicitly triggered device observation of the E3.1b volume reader.
 *
 * This screen neither runs the cognitive agent nor grants an action capability.
 * The platform reader is bound only for one sample and always detached afterward.
 * Port.sampleVolumeFacts() may fall back to a diagnostic provider on read failure,
 * so equality with the independently observed platform value is NOT proof of
 * trusted provenance or fact eligibility.
 */
class LabVolumeProbeActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())
    private val running = AtomicBoolean(false)
    @Volatile private var visible = false
    private lateinit var resultView: TextView
    private lateinit var sampleButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 24)
        }
        layout.addView(TextView(this).apply {
            text = "Jarvis Lab — E3.1b: громкость (только чтение)"
            textSize = 19f
        })
        layout.addView(TextView(this).apply {
            text = "Ручной тест Android AudioManager. Никаких Android-действий, " +
                "разрешений доверия или запуска когнитивного агента."
        })
        sampleButton = Button(this).apply {
            text = "Прочитать текущую громкость"
            setOnClickListener { sampleOnce() }
        }
        layout.addView(sampleButton)
        resultView = TextView(this).apply {
            text = "Нажмите кнопку, затем измените громкость и повторите замер."
            setTextIsSelectable(true)
        }
        layout.addView(resultView)
        setContentView(layout)
    }

    override fun onStart() {
        super.onStart()
        visible = true
    }

    override fun onStop() {
        visible = false
        AndroidVolumeSampler.unbind()
        super.onStop()
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun sampleOnce() {
        if (!running.compareAndSet(false, true)) return
        sampleButton.isEnabled = false
        resultView.text = "Считывание…"
        worker.execute {
            var bindResult = "NOT_RUN"
            var wasBound = false
            var portReading: Pair<Int, Int>? = null
            var directReading: Pair<Int, Int>? = null
            var failure: String? = null
            var detached = "NOT_RUN"
            try {
                val app = applicationContext
                bindResult = AndroidVolumeSampler.bind(app)
                wasBound = AndroidVolumeSampler.isBound()
                if (bindResult == "PLATFORM_VOLUME_BOUND_TRUST_CLOSED") {
                    portReading = CognitiveShadowPort.sampleVolumeFacts()
                    val audio = app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                    if (audio != null) {
                        val level = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                        val maximum = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                        if (maximum > 0 && level in 0..maximum) {
                            directReading = level to maximum
                        }
                    }
                }
            } catch (error: Exception) {
                failure = error.javaClass.simpleName
            } finally {
                detached = AndroidVolumeSampler.unbind()
            }
            val report = buildString {
                appendLine("bind=$bindResult; wasBound=$wasBound")
                appendLine("portRead=$portReading; platformRead=$directReading")
                appendLine("valuesEqual=${portReading != null && portReading == directReading}")
                appendLine("detach=$detached")
                if (failure != null) appendLine("error=$failure")
                appendLine("SOURCE PROVENANCE: NOT VERIFIED BY THIS SCREEN")
                appendLine("factEligible=false; trusted path HOLD; no dispatch")
            }
            ui.post {
                running.set(false)
                if (visible && !isFinishing && !isDestroyed) {
                    resultView.text = report
                    sampleButton.isEnabled = true
                }
            }
        }
    }
}

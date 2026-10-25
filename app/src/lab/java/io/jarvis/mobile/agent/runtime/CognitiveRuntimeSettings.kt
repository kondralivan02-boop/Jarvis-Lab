package io.jarvis.mobile.agent.runtime

import android.content.Context
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import io.jarvis.mobile.BuildConfig

object CognitiveRuntimeSettings {
    fun attach(context: Context, panel: LinearLayout) {
        if (BuildConfig.APPLICATION_ID != "io.jarvis.mobile.lab" || !BuildConfig.COGNITIVE_RUNTIME_ENABLED) return
        CognitiveRuntimeFeature.initialize(context)
        panel.addView(TextView(context).apply {
            text = "Cognitive Core: испытание цели «громкость N процентов». Расширенный бюджет облачных задач. " +
                "После перезапуска — OFF. Полномочия и подтверждения проверяет штатный исполнитель."
        })
        panel.addView(Switch(context).apply {
            text = "Cognitive Core и расширенный бюджет — эксперимент"
            isChecked = CognitiveRuntimeFeature.enabled()
            setOnCheckedChangeListener { _, enabled -> CognitiveRuntimeFeature.setEnabled(enabled) }
        })
    }
}

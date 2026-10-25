package io.jarvis.mobile.cell

import android.app.Activity
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView

/** No IO on the settings thread. Enabling only changes the in-memory guard. */
object CellSettings {
    fun attach(activity: Activity, panel: LinearLayout) {
        val store = LabCellMemory.get(activity)
        val status = TextView(activity).apply {
            text = "Экспериментальная память CELL. Контекст не подключён к командам. После остановки процесса — OFF."
            setTextColor(android.graphics.Color.LTGRAY)
            textSize = 12f
        }
        panel.addView(Switch(activity).apply {
            text = "Память CELL (экспериментальная)"
            isChecked = store.enabled()
            setOnCheckedChangeListener { button, on ->
                try { if (on) store.enable() else store.disable() }
                catch (_: Exception) { button.isChecked = false }
            }
        })
        panel.addView(status)
    }
}

package io.jarvis.mobile.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.View

/** Only the real TTS callback changes luminance; no perpetual animation or polling here. */
class VoiceOrbView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    var speaking = false
        set(value) { if (field != value) { field = value; invalidate() } }
    override fun onDraw(canvas: Canvas) {
        val x = width / 2f
        val y = height / 2f
        val radius = minOf(width, height) * .42f
        if (radius <= 0f) return
        val glow = if (speaking) Color.rgb(104, 168, 167) else Color.rgb(55, 85, 91)
        paint.shader = RadialGradient(x, y, radius, intArrayOf(glow, Color.TRANSPARENT),
            floatArrayOf(0f, 1f), Shader.TileMode.CLAMP)
        canvas.drawCircle(x, y, radius, paint)
        paint.shader = null
        paint.color = if (speaking) Color.rgb(137, 190, 185) else Color.rgb(80, 110, 115)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = resources.displayMetrics.density
        canvas.drawCircle(x, y, radius * .43f, paint)
        paint.style = Paint.Style.FILL
    }
}

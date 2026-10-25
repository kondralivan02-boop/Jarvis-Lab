package io.jarvis.mobile.accessibility

import android.app.KeyguardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import io.jarvis.mobile.BuildConfig
import io.jarvis.mobile.ui.RuntimePresentation

/**
 * Visible, non-interactive screen outline and label for Jarvis work outside its UI.
 * Does not capture screen contents, request overlay permission, or authorize actions.
 * Owned by an enabled AccessibilityService. Hidden on lockscreen/screen-off/service loss.
 */
internal class JarvisOutsideActionOverlay(private val service: JarvisAccessibilityService) {
    private val handler = Handler(Looper.getMainLooper())
    private val refreshRunnable = Runnable { render() }
    @Volatile private var attached = false
    private var frame: ActionFrame? = null
    @Volatile private var lastActionVisibleUntilMs = 0L

    fun attach() {
        attached = true
        requestRefresh()
    }

    /** Called as each RuntimePresentation state is committed, including rapid actions. */
    fun onPhaseChanged(phase: RuntimePresentation.Phase) {
        if (phase == RuntimePresentation.Phase.EXECUTING)
            lastActionVisibleUntilMs = SystemClock.elapsedRealtime() + MIN_ACTION_VISIBLE_MS
        if (phase == RuntimePresentation.Phase.IDLE)
            lastActionVisibleUntilMs = 0L
        requestRefresh()
    }

    fun requestRefresh() {
        handler.removeCallbacks(refreshRunnable)
        if (attached) handler.post(refreshRunnable)
    }

    fun detach() {
        attached = false
        handler.removeCallbacks(refreshRunnable)
        hide()
    }

    fun hide() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { hide() }
            return
        }
        frame?.let { overlay ->
            runCatching { service.getSystemService(WindowManager::class.java).removeView(overlay) }
        }
        frame = null
    }

    private fun render() {
        if (!attached || JarvisAccessibilityService.instance !== service) {
            hide()
            return
        }

        val phase = RuntimePresentation.snapshot().phase
        val now = SystemClock.elapsedRealtime()
        val activity = when {
            phase == RuntimePresentation.Phase.EXECUTING ->
                JarvisOutsideActionIndicatorPolicy.Activity.DISPATCHING
            phase == RuntimePresentation.Phase.THINKING ->
                JarvisOutsideActionIndicatorPolicy.Activity.PLANNING
            now < lastActionVisibleUntilMs ->
                JarvisOutsideActionIndicatorPolicy.Activity.DISPATCHING
            else -> JarvisOutsideActionIndicatorPolicy.Activity.NONE
        }

        val screenOn = runCatching {
            service.getSystemService(PowerManager::class.java)?.isInteractive == true
        }.getOrDefault(false)
        val unlocked = runCatching {
            service.getSystemService(KeyguardManager::class.java)?.let {
                !it.isDeviceLocked && !it.isKeyguardLocked
            } == true
        }.getOrDefault(false)
        val foreground = runCatching {
            service.rootInActiveWindow?.packageName?.toString()
        }.getOrNull()

        val show = JarvisOutsideActionIndicatorPolicy.shouldShow(
            isLab = BuildConfig.APPLICATION_ID.endsWith(".lab"),
            accessibilityConnected = true,
            screenInteractive = screenOn,
            deviceUnlocked = unlocked,
            foregroundPackage = foreground,
            ownPackage = service.packageName,
            activity = activity
        )
        if (!show) hide()
        else {
            val overlay = frame ?: ActionFrame(service).also { view ->
                val params = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT
                ).apply { gravity = Gravity.TOP or Gravity.START }
                if (runCatching {
                        service.getSystemService(WindowManager::class.java).addView(view, params)
                    }.isSuccess) frame = view
            }
            if (frame === overlay) overlay.setActivity(activity)
        }
        // Poll only while an action or planner phase is active or its short evidence
        // marker is pending; no permanent background 500 ms timer.
        if (attached && activity != JarvisOutsideActionIndicatorPolicy.Activity.NONE)
            handler.postDelayed(refreshRunnable, 500L)
    }

    private class ActionFrame(context: Context) : FrameLayout(context) {
        private val density = resources.displayMetrics.density
        private fun dp(n: Int): Int = (n * density + 0.5f).toInt()
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(3).toFloat()
        }
        private var currentActivity = JarvisOutsideActionIndicatorPolicy.Activity.NONE
        private val caption = TextView(context).apply {
            setTextColor(Color.WHITE)
            textSize = 12f
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }

        init {
            setWillNotDraw(false)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            isClickable = false
            isFocusable = false
            addView(caption, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END
            ).apply {
                topMargin = dp(56)
                marginEnd = dp(12)
            })
        }

        fun setActivity(activity: JarvisOutsideActionIndicatorPolicy.Activity) {
            if (currentActivity == activity) return
            currentActivity = activity
            caption.text = JarvisOutsideActionIndicatorPolicy.label(activity).orEmpty()
            val accent = if (activity == JarvisOutsideActionIndicatorPolicy.Activity.DISPATCHING)
                Color.rgb(245, 171, 74) else Color.rgb(79, 184, 174)
            stroke.color = accent
            caption.background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(Color.argb(232, 24, 29, 37))
                setStroke(dp(1), accent)
            }
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val half = stroke.strokeWidth / 2f
            canvas.drawRoundRect(
                RectF(half, half, width - half, height - half),
                dp(8).toFloat(), dp(8).toFloat(), stroke
            )
        }
    }

    private companion object { const val MIN_ACTION_VISIBLE_MS = 1_500L }
}

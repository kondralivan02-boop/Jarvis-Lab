package io.jarvis.mobile.vision

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Base64
import io.jarvis.mobile.MainActivity
import java.io.ByteArrayOutputStream

class ScreenCaptureService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var displayManager: DisplayManager

    private val displayListener =
        object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit

            override fun onDisplayChanged(displayId: Int) {
                if (projection == null) return

                mainHandler.post {
                    runCatching {
                        resizeCaptureSurfaceIfNeeded()
                    }
                }
            }
        }

    private var projection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private var width = 0
    private var height = 0
    private var densityDpi = 0

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()

        displayManager = getSystemService(
            DisplayManager::class.java
        )
        displayManager.registerDisplayListener(
            displayListener,
            mainHandler
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                releaseProjection(stopMediaProjection = true)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_START -> {
                val resultCode = intent.getIntExtra(
                    EXTRA_RESULT_CODE,
                    Activity.RESULT_CANCELED
                )
                val data = projectionData(intent)

                if (resultCode != Activity.RESULT_OK || data == null) {
                    stopSelf()
                    return START_NOT_STICKY
                }

                startAsForeground("Screen vision включён")
                startProjection(resultCode, data)
            }

            else -> {
                stopSelf()
            }
        }

        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        runCatching {
            displayManager.unregisterDisplayListener(
                displayListener
            )
        }
        releaseProjection(stopMediaProjection = true)
        super.onDestroy()
    }

    /** Same Lab sensitivity policy as node actions, enforced at the raw API too. */
    private fun isCaptureBlocked(): Boolean =
        io.jarvis.mobile.BuildConfig.APPLICATION_ID.endsWith(".lab") &&
            runCatching {
                io.jarvis.mobile.agent.AndroidOperationAuthority.requireOwner(this)
                io.jarvis.mobile.accessibility.JarvisAccessibilityService.instance
                    ?.isSensitiveWindowActive() != false
            }.getOrDefault(true)

    @Synchronized
    fun captureJpegBase64(timeoutMs: Long = 1_200L): String? {
        if (isCaptureBlocked()) return null
        val reader = imageReader ?: return null
        val deadline = System.currentTimeMillis() + timeoutMs

        while (System.currentTimeMillis() < deadline) {
            if (isCaptureBlocked()) return null
            val image = runCatching {
                reader.acquireLatestImage()
            }.getOrNull()

            if (image != null) {
                return image.use {
                    if (isCaptureBlocked()) null else {
                        encodeImageToJpegBase64(it).takeUnless { isCaptureBlocked() }
                    }
                }
            }

            try {
                Thread.sleep(60L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return null
            }
        }

        return null
    }

    private fun startProjection(
        resultCode: Int,
        data: Intent
    ) {
        releaseProjection(
            stopMediaProjection = true
        )

        val manager = getSystemService(
            MediaProjectionManager::class.java
        )
        val mediaProjection =
            manager.getMediaProjection(
                resultCode,
                data
            ) ?: run {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return
            }

        val callback =
            object : MediaProjection.Callback() {
                override fun onStop() {
                    releaseProjection(
                        stopMediaProjection = false
                    )
                    stopForeground(
                        STOP_FOREGROUND_REMOVE
                    )
                    stopSelf()
                }
            }

        mediaProjection.registerCallback(
            callback,
            mainHandler
        )

        projection = mediaProjection
        projectionCallback = callback

        val metrics = resources.displayMetrics
        width = metrics.widthPixels.coerceAtLeast(1)
        height = metrics.heightPixels.coerceAtLeast(1)
        densityDpi =
            metrics.densityDpi.coerceAtLeast(1)

        val reader = ImageReader.newInstance(
            width,
            height,
            PixelFormat.RGBA_8888,
            3
        )
        imageReader = reader

        virtualDisplay =
            mediaProjection.createVirtualDisplay(
                "JarvisScreenVision",
                width,
                height,
                densityDpi,
                DisplayManager
                    .VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                mainHandler
            )

        instance = this
    }

    @Synchronized
    private fun resizeCaptureSurfaceIfNeeded() {
        val display = virtualDisplay ?: return
        val oldReader = imageReader ?: return

        val metrics = resources.displayMetrics
        val newWidth =
            metrics.widthPixels.coerceAtLeast(1)
        val newHeight =
            metrics.heightPixels.coerceAtLeast(1)
        val newDensity =
            metrics.densityDpi.coerceAtLeast(1)

        if (
            newWidth == width &&
            newHeight == height &&
            newDensity == densityDpi
        ) {
            return
        }

        val newReader = ImageReader.newInstance(
            newWidth,
            newHeight,
            PixelFormat.RGBA_8888,
            3
        )

        try {
            display.resize(
                newWidth,
                newHeight,
                newDensity
            )
            display.setSurface(newReader.surface)

            imageReader = newReader
            width = newWidth
            height = newHeight
            densityDpi = newDensity

            oldReader.close()
        } catch (error: Throwable) {
            newReader.close()
            throw error
        }
    }

    @Synchronized
    private fun releaseProjection(stopMediaProjection: Boolean) {
        if (instance === this) {
            instance = null
        }

        runCatching {
            virtualDisplay?.release()
        }
        virtualDisplay = null

        runCatching {
            imageReader?.close()
        }
        imageReader = null

        val activeProjection = projection
        val activeCallback = projectionCallback
        projection = null
        projectionCallback = null

        if (
            activeProjection != null &&
            activeCallback != null
        ) {
            runCatching {
                activeProjection.unregisterCallback(
                    activeCallback
                )
            }
        }

        if (stopMediaProjection) {
            runCatching {
                activeProjection?.stop()
            }
        }
    }

    private fun encodeImageToJpegBase64(image: Image): String? {
        val plane = image.planes.firstOrNull() ?: return null
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride

        if (pixelStride <= 0 || rowStride <= 0) {
            return null
        }

        val rowPadding = rowStride - pixelStride * width
        val paddedWidth = width + (rowPadding / pixelStride).coerceAtLeast(0)

        val padded = Bitmap.createBitmap(
            paddedWidth,
            height,
            Bitmap.Config.ARGB_8888
        )

        return try {
            buffer.rewind()
            padded.copyPixelsFromBuffer(buffer)

            val cropped = Bitmap.createBitmap(
                padded,
                0,
                0,
                width,
                height
            )

            val scaled = if (cropped.width > MAX_IMAGE_WIDTH) {
                val targetHeight = (
                    cropped.height.toLong() *
                        MAX_IMAGE_WIDTH /
                        cropped.width
                    ).toInt().coerceAtLeast(1)

                Bitmap.createScaledBitmap(
                    cropped,
                    MAX_IMAGE_WIDTH,
                    targetHeight,
                    true
                )
            } else {
                cropped
            }

            try {
                val bytes = ByteArrayOutputStream()
                .use { output ->
                    scaled.compress(
                        Bitmap.CompressFormat.JPEG,
                        JPEG_QUALITY,
                        output
                    )
                    output.toByteArray()
                }

                Base64.encodeToString(
                    bytes,
                    Base64.NO_WRAP
                )
            } finally {
                if (scaled !== cropped) {
                    scaled.recycle()
                }
                cropped.recycle()
            }
        } finally {
            padded.recycle()
        }
    }

    private fun startAsForeground(status: String) {
        val notification = buildNotification(status)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(
                NOTIFICATION_ID,
                notification
            )
        }
    }

    private fun buildNotification(status: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or
                PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(
                this,
                ScreenCaptureService::class.java
            ).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or
                PendingIntent.FLAG_IMMUTABLE
        )

        return Notification.Builder(
            this,
            CHANNEL_ID
        )
            .setSmallIcon(
                android.R.drawable.ic_menu_view
            )
            .setContentTitle(
                "Jarvis Mobile · Screen vision"
            )
            .setContentText(status)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(
                    null,
                    "Остановить",
                    stopIntent
                ).build()
            )
            .build()
    }

    private fun createNotificationChannel() {
        getSystemService(
            NotificationManager::class.java
        ).createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "Jarvis screen vision",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description =
                    "User-authorized screen capture session for Jarvis Mobile"
                setShowBadge(false)
            }
        )
    }

    @Suppress("DEPRECATION")
    private fun projectionData(intent: Intent): Intent? {
        return if (
            Build.VERSION.SDK_INT >=
            Build.VERSION_CODES.TIRAMISU
        ) {
            intent.getParcelableExtra(
                EXTRA_DATA,
                Intent::class.java
            )
        } else {
            intent.getParcelableExtra(EXTRA_DATA)
        }
    }

    companion object {
        const val ACTION_START =
            "io.jarvis.mobile.vision.START"
        const val ACTION_STOP =
            "io.jarvis.mobile.vision.STOP"

        const val EXTRA_RESULT_CODE =
            "projection_result_code"
        const val EXTRA_DATA =
            "projection_data"

        private const val CHANNEL_ID =
            "jarvis_screen_vision"
        private const val NOTIFICATION_ID = 1002
        private const val MAX_IMAGE_WIDTH = 1080
        private const val JPEG_QUALITY = 82

        @Volatile
        var instance: ScreenCaptureService? = null
            private set
    }
}

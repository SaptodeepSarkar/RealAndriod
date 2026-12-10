package com.realandriod.app.capture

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
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.IntentCompat
import com.realandriod.app.MainActivity
import com.realandriod.app.R
import kotlin.math.roundToInt

/**
 * Phase 0 spike S0.2 / S0.3.
 *
 * Starts a MediaProjection capture and keeps a foreground service alive with the
 * mediaProjection type, then mirrors frames into a small preview bitmap. The preview is
 * deliberately low-resolution; the real product will bind the capture to a GL texture.
 */
class CaptureService : Service() {

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null

    private val fpsCounter = FpsCounter()
    private val blackTracker = BlackFrameTracker()
    private var lastPreviewMs = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        val data: Intent? = intent?.let {
            IntentCompat.getParcelableExtra(it, EXTRA_DATA, Intent::class.java)
        }

        if (resultCode != Activity.RESULT_OK || data == null) {
            CaptureState.setError("Capture permission was not granted.")
            stopSelf()
            return START_NOT_STICKY
        }

        startForegroundNotification()
        startProjection(resultCode, data)
        return START_NOT_STICKY
    }

    private fun startForegroundNotification() {
        createNotificationChannel()
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_capture)
            .setContentTitle(getString(R.string.capture_notification_title))
            .setContentText(getString(R.string.capture_notification_body))
            .setContentIntent(openApp)
            .setOngoing(true)
            .setSilent(true)
            .build()

        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
        )
    }

    private fun startProjection(resultCode: Int, data: Intent) {
        CaptureState.reset()
        CaptureState.setRunning(true)

        val manager = getSystemService(MediaProjectionManager::class.java)
        val mediaProjection = runCatching { manager.getMediaProjection(resultCode, data) }
            .getOrElse { error ->
                CaptureState.setError("getMediaProjection failed: ${error.message}")
                stopSelf()
                return
            }

        if (mediaProjection == null) {
            CaptureState.setError("The system returned no MediaProjection.")
            stopSelf()
            return
        }

        workerThread = HandlerThread("RealAndriodCapture").also { it.start() }
        val handler = Handler(workerThread!!.looper)
        workerHandler = handler

        mediaProjection.registerCallback(
            object : MediaProjection.Callback() {
                override fun onStop() {
                    Log.i(TAG, "MediaProjection stopped by the system")
                    stopSelf()
                }
            },
            handler,
        )

        val reader = ImageReader.newInstance(
            CAPTURE_WIDTH,
            CAPTURE_HEIGHT,
            PixelFormat.RGBA_8888,
            3,
        )
        reader.setOnImageAvailableListener({ availableReader ->
            handleImage(availableReader)
        }, handler)

        val display = mediaProjection.createVirtualDisplay(
            "RealAndriodCapture",
            CAPTURE_WIDTH,
            CAPTURE_HEIGHT,
            resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            handler,
        )

        projection = mediaProjection
        imageReader = reader
        virtualDisplay = display
    }

    private fun handleImage(reader: ImageReader) {
        val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return
        val now = SystemClock.elapsedRealtime()
        fpsCounter.onFrame(now)?.let(CaptureState::setFps)

        var fullBitmap: Bitmap? = null
        try {
            if (now - lastPreviewMs < PREVIEW_INTERVAL_MS) return
            lastPreviewMs = now

            fullBitmap = image.toBitmap()
            val previewHeight = (PREVIEW_WIDTH * fullBitmap.height / fullBitmap.width.toFloat())
                .roundToInt()
            val preview = Bitmap.createScaledBitmap(
                fullBitmap,
                PREVIEW_WIDTH,
                previewHeight,
                true,
            )
            val luma = averageLuma(preview)
            val isBlack = blackTracker.onSample(luma)
            CaptureState.setBlackStats(blackTracker.ratio, blackTracker.samples)
            CaptureState.setFrame(
                CaptureFrame(
                    bitmap = preview,
                    timestampMs = now,
                    averageLuma = luma,
                    isBlack = isBlack,
                )
            )
        } catch (error: Throwable) {
            Log.w(TAG, "Frame conversion failed", error)
            CaptureState.setError("Frame conversion failed: ${error.message}")
        } finally {
            fullBitmap?.recycle()
            image.close()
        }
    }

    private fun averageLuma(bitmap: Bitmap): Float {
        val size = 32
        val sample = Bitmap.createScaledBitmap(bitmap, size, size, false)
        val pixels = IntArray(size * size)
        sample.getPixels(pixels, 0, size, 0, 0, size, size)
        sample.recycle()

        var total = 0.0
        for (pixel in pixels) {
            val red = (pixel shr 16) and 0xFF
            val green = (pixel shr 8) and 0xFF
            val blue = pixel and 0xFF
            total += 0.2126 * red + 0.7152 * green + 0.0722 * blue
        }
        return (total / pixels.size).toFloat()
    }

    override fun onDestroy() {
        releaseCapture()
        super.onDestroy()
    }

    private fun releaseCapture() {
        CaptureState.setRunning(false)
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching { projection?.stop() }
        projection = null
        workerThread?.quitSafely()
        workerThread = null
        workerHandler = null
        fpsCounter.reset()
        blackTracker.reset()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.capture_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.capture_channel_description)
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun Image.toBitmap(): Bitmap {
        val plane = planes.first()
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * width

        val padded = Bitmap.createBitmap(
            width + rowPadding / pixelStride,
            height,
            Bitmap.Config.ARGB_8888,
        )
        padded.copyPixelsFromBuffer(buffer)

        return if (rowPadding == 0) {
            padded
        } else {
            Bitmap.createBitmap(padded, 0, 0, width, height).also { padded.recycle() }
        }
    }

    companion object {
        private const val TAG = "RealAndriodCapture"
        const val ACTION_STOP = "com.realandriod.app.capture.STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "result_data"
        private const val CHANNEL_ID = "realandriod_capture"
        private const val NOTIFICATION_ID = 41
        private const val CAPTURE_WIDTH = 720
        private const val CAPTURE_HEIGHT = 1280
        private const val PREVIEW_WIDTH = 360
        private const val PREVIEW_INTERVAL_MS = 200L
    }
}

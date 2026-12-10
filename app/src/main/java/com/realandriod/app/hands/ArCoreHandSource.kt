package com.realandriod.app.hands

import android.content.Context
import android.media.Image
import android.os.SystemClock
import android.util.Log
import com.realandriod.app.capture.FpsCounter
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "RealAndriod/Hands"

/**
 * Runs MediaPipe hand detection on ARCore camera images.
 *
 * When ARCore owns the camera, CameraX cannot bind it as well, so hand tracking is fed from
 * `Frame.acquireCameraImage()` instead. Detection runs at most one frame at a time on a single
 * background thread; dropped frames are closed immediately so ARCore's image queue never backs up.
 */
class ArCoreHandSource(private val context: Context) {

    /** Created lazily on the worker thread: loading the MediaPipe model must not block the UI. */
    private var tracker: HandTracker? = null
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "arcore-hands").apply { isDaemon = true }
    }
    private val busy = AtomicBoolean(false)
    private val fps = FpsCounter()

    /** Submits the image for detection. Ownership of [image] transfers to this method. */
    fun submit(image: Image, rotationDegrees: Int) {
        if (!busy.compareAndSet(false, true)) {
            image.close()
            return
        }
        val timestamp = SystemClock.elapsedRealtime()
        executor.execute {
            try {
                val activeTracker = tracker ?: HandTracker(context).also {
                    tracker = it
                    HandState.setRunning(true)
                }
                val bitmap = CameraImageConverter.toBitmap(image)
                try {
                    val frame = activeTracker.detect(bitmap, rotationDegrees, timestamp)
                    HandState.publishFrame(frame)
                    fps.onFrame(timestamp)?.let(HandState::setFps)
                    HandState.setError(null)
                } finally {
                    bitmap.recycle()
                }
            } catch (error: Throwable) {
                Log.w(TAG, "ARCore hand detection failed", error)
                HandState.setError("Hand detection failed: ${error.message}")
            } finally {
                image.close()
                busy.set(false)
            }
        }
    }

    fun close() {
        executor.shutdownNow()
        runCatching { tracker?.close() }
        tracker = null
        HandState.setRunning(false)
    }
}

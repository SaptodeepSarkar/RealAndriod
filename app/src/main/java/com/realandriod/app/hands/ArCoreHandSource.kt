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
 *
 * [close] queues the landmarker shutdown on the worker thread (after any in-flight inference) so
 * the native object is never freed underneath `detect`, which used to crash the process.
 */
class ArCoreHandSource(private val context: Context) {

    /** Created lazily on the worker thread: loading the MediaPipe model must not block the UI. */
    @Volatile
    private var tracker: HandTracker? = null

    @Volatile
    private var closed = false

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "arcore-hands").apply { isDaemon = true }
    }
    private val busy = AtomicBoolean(false)
    private val fps = FpsCounter()

    /** Submits the image for detection. Ownership of [image] transfers to this method. */
    fun submit(image: Image, rotationDegrees: Int) {
        if (closed || !busy.compareAndSet(false, true)) {
            image.close()
            return
        }
        val timestamp = SystemClock.elapsedRealtime()
        try {
            executor.execute {
                try {
                    if (closed) return@execute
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
                } catch (error: IllegalStateException) {
                    // Tracker closed mid-shutdown; not worth surfacing.
                } catch (error: Throwable) {
                    Log.w(TAG, "ARCore hand detection failed", error)
                    HandState.setError("Hand detection failed: ${error.message}")
                } finally {
                    image.close()
                    busy.set(false)
                }
            }
        } catch (error: Throwable) {
            // Executor already shut down: drop the frame.
            image.close()
            busy.set(false)
        }
    }

    fun close() {
        closed = true
        val activeTracker = tracker
        tracker = null
        if (activeTracker != null) {
            runCatching { executor.execute { runCatching { activeTracker.close() } } }
                .onFailure { runCatching { activeTracker.close() } }
        }
        executor.shutdown()
        HandState.setRunning(false)
    }
}

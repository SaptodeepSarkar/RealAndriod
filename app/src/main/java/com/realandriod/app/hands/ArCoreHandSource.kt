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
 * ARCore's `Image` is only valid until the next `Session.update()`, so [submit] copies its plane
 * bytes on the calling (render) thread and closes the image before returning. Conversion and
 * inference then run on the worker with owned data. Holding the image across threads used to
 * crash with SIGSEGV inside `DirectByteBuffer.get` and stalled the camera pipeline.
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

    /** Called on the render thread only. */
    private var lastAcceptedMs = 0L
    private var dropped = 0
    private var lastLogMs = 0L

    /**
     * True when [submit] would actually keep a frame. Callers on the render thread use this to
     * avoid acquiring an ARCore CPU image (and its buffer lock) on frames that would be dropped.
     */
    fun wantsFrame(nowMs: Long = SystemClock.elapsedRealtime()): Boolean =
        !closed && !busy.get() && nowMs - lastAcceptedMs >= MIN_FRAME_INTERVAL_MS

    /** Submits the image for detection. Ownership of [image] transfers to this method. */
    fun submit(image: Image, rotationDegrees: Int) {
        if (closed) {
            image.close()
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (now - lastAcceptedMs < MIN_FRAME_INTERVAL_MS) {
            dropped++
            image.close()
            return
        }
        if (!busy.compareAndSet(false, true)) {
            dropped++
            image.close()
            return
        }
        lastAcceptedMs = now
        val sourceWidth = image.width
        val sourceHeight = image.height

        // Copy while the image is still valid, then release it before doing any slow work.
        val copyStart = SystemClock.elapsedRealtimeNanos()
        val copied: CameraImageConverter.CopiedYuv
        try {
            copied = CameraImageConverter.copyForHands(image)
        } catch (error: Throwable) {
            Log.w(TAG, "ARCore image copy failed", error)
            HandState.setError("Hand image copy failed: ${error.message}")
            image.close()
            busy.set(false)
            return
        }
        image.close()
        val copyMs = (SystemClock.elapsedRealtimeNanos() - copyStart) / 1_000_000.0

        try {
            executor.execute {
                try {
                    if (closed) return@execute
                    val activeTracker = tracker ?: HandTracker(context).also {
                        tracker = it
                        HandState.setRunning(true)
                    }
                    val convertStart = SystemClock.elapsedRealtimeNanos()
                    val bitmap = CameraImageConverter.toBitmap(copied)
                    val convertMs = (SystemClock.elapsedRealtimeNanos() - convertStart) / 1_000_000.0
                    try {
                        val frame = activeTracker.detect(bitmap, rotationDegrees, now)
                        HandState.publishFrame(frame)
                        fps.onFrame(now)?.let(HandState::setFps)
                        HandState.setError(null)
                        logTimings(
                            sourceWidth, sourceHeight,
                            bitmap.width, bitmap.height,
                            copyMs, convertMs, frame.inferenceMs,
                        )
                    } finally {
                        bitmap.recycle()
                    }
                } catch (error: IllegalStateException) {
                    // Tracker closed mid-shutdown; not worth surfacing.
                } catch (error: Throwable) {
                    Log.w(TAG, "ARCore hand detection failed", error)
                    HandState.setError("Hand detection failed: ${error.message}")
                } finally {
                    busy.set(false)
                }
            }
        } catch (error: Throwable) {
            // Executor already shut down: drop the frame.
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

    /** Logs one line a second so a slow frame can be attributed to copy, convert or inference. */
    private fun logTimings(
        sourceWidth: Int,
        sourceHeight: Int,
        bitmapWidth: Int,
        bitmapHeight: Int,
        copyMs: Double,
        convertMs: Double,
        inferenceMs: Double,
    ) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastLogMs < 1_000L) return
        lastLogMs = now
        Log.d(
            TAG,
            "hands ${sourceWidth}x$sourceHeight -> ${bitmapWidth}x$bitmapHeight " +
                "copy=${"%.1f".format(copyMs)}ms convert=${"%.1f".format(convertMs)}ms " +
                "infer=${"%.1f".format(inferenceMs)}ms dropped=$dropped",
        )
    }

    private companion object {
        /** Target 12 hand updates per second; more just burns battery and heat. */
        const val MIN_FRAME_INTERVAL_MS = 83L
    }
}

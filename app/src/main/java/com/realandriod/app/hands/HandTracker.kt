package com.realandriod.app.hands

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import android.util.Log
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.realandriod.app.capture.FpsCounter

/**
 * Wraps the MediaPipe Hand Landmarker in IMAGE mode and runs it on real camera frames.
 * The detector is intentionally synchronous so the CameraX analyzer executor provides the
 * backpressure; CameraX is configured to keep only the latest frame.
 *
 * [detect] and [close] are serialized on one lock. MediaPipe's native landmarker is not safe to
 * close while a detect call is in flight: doing so caused a native SIGSEGV on the CameraX analyzer
 * thread when the host activity paused. [close] now waits for the running frame to finish.
 */
class HandTracker(context: Context) {

    private val lock = Any()
    private var closed = false

    /** Reused across frames; allocating a Matrix per frame was needless churn. */
    private val rotationMatrix = Matrix()

    private val landmarker: HandLandmarker = HandLandmarker.createFromOptions(
        context,
        HandLandmarker.HandLandmarkerOptions.builder()
            .setBaseOptions(
                BaseOptions.builder()
                    .setModelAssetPath(MODEL_ASSET)
                    .build()
            )
            // VIDEO mode reuses temporal tracking between frames, so the expensive palm detector
            // runs once and later frames only run landmarks. IMAGE mode (the previous setting)
            // re-detected every frame, which was the main CPU cost behind the low hand rate.
            .setRunningMode(RunningMode.VIDEO)
            .setNumHands(2)
            .setMinHandDetectionConfidence(0.5f)
            .setMinHandPresenceConfidence(0.5f)
            .setMinTrackingConfidence(0.5f)
            .build(),
    )

    /** True once [close] has run; callers must stop submitting frames. */
    val isClosed: Boolean get() = synchronized(lock) { closed }

    /**
     * Detect hands in [bitmap] and return the normalized landmarks. [rotationDegrees] rotates
     * the frame into display orientation first, so overlay coordinates line up with the preview.
     *
     * Throws [IllegalStateException] if the tracker has been closed; the analyzer treats that as a
     * normal shutdown rather than an inference failure.
     */
    fun detect(bitmap: Bitmap, rotationDegrees: Int, timestampMs: Long): HandDetectionFrame =
        synchronized(lock) {
            check(!closed) { "HandTracker is closed" }
            val oriented = if (rotationDegrees != 0) {
                rotationMatrix.reset()
                rotationMatrix.postRotate(rotationDegrees.toFloat())
                Bitmap.createBitmap(
                    bitmap, 0, 0, bitmap.width, bitmap.height, rotationMatrix, true,
                )
            } else {
                bitmap
            }

            try {
                val image = BitmapImageBuilder(oriented).build()
                val start = SystemClock.elapsedRealtimeNanos()
                val result = try {
                    // VIDEO mode: monotonic timestamps let MediaPipe keep tracking the hand
                    // between frames instead of running palm detection each time.
                    landmarker.detectForVideo(image, timestampMs)
                } finally {
                    // The task borrows the image; it does not own it. Closing it here prevents a
                    // native MPImage container leaking on every camera frame.
                    image.close()
                }
                val inferenceMs = (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000.0

                val hands = result.landmarks().map { hand ->
                    hand.map { landmark -> HandPoint(landmark.x(), landmark.y()) }
                }
                // Use MediaPipe's own handedness. It is the anatomical hand, which is what the
                // launcher/pointer split needs; guessing from the wrist's screen side was wrong
                // whenever the hand was held off-centre.
                val handedness = result.handedness().map { categories ->
                    categories.firstOrNull()?.categoryName().orEmpty()
                }

                HandDetectionFrame(
                    hands = hands,
                    handedness = handedness,
                    timestampMs = timestampMs,
                    inferenceMs = inferenceMs,
                    imageWidth = oriented.width,
                    imageHeight = oriented.height,
                    rotationDegrees = rotationDegrees,
                )
            } finally {
                if (oriented !== bitmap) oriented.recycle()
            }
        }

    /**
     * Releases the native landmarker. Blocks until any in-flight [detect] returns, so the native
     * object is never freed underneath a running inference.
     */
    fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            landmarker.close()
        }
    }

    private companion object {
        const val MODEL_ASSET = "hand_landmarker.task"
    }
}

/**
 * CameraX analyzer that feeds RGBA frames into [HandTracker] and publishes results to
 * [HandState]. Runs on a single background executor supplied by the caller.
 */
class HandAnalyzer(
    private val tracker: HandTracker,
) : ImageAnalysis.Analyzer {

    private val fpsCounter = FpsCounter()
    private var lastProcessedMs = 0L
    private var lastLogMs = 0L

    override fun analyze(image: ImageProxy) {
        // A frame already queued when the pipeline is torn down must not reach a closed tracker.
        if (tracker.isClosed) {
            image.close()
            return
        }
        val now = SystemClock.elapsedRealtime()
        // Cap inference at the hand target rate even when the camera delivers faster. The
        // landmarker is the expensive part; skipping frames it would only throw away saves
        // battery and heat.
        if (now - lastProcessedMs < MIN_FRAME_INTERVAL_MS) {
            image.close()
            return
        }
        lastProcessedMs = now
        try {
            val bitmap = image.toBitmap()
            val rotation = image.imageInfo.rotationDegrees
            try {
                val frame = tracker.detect(bitmap, rotation, now)
                HandState.publishFrame(frame)
                logTimings(bitmap.width, bitmap.height, frame.inferenceMs)
            } finally {
                bitmap.recycle()
            }
            fpsCounter.onFrame(now)?.let(HandState::setFps)
            HandState.setError(null)
        } catch (error: IllegalStateException) {
            // Tracker closed mid-shutdown; not an error worth surfacing.
        } catch (error: Throwable) {
            HandState.setError("Hand detection failed: ${error.message}")
        } finally {
            image.close()
        }
    }

    /** Logs one line a second so inference cost is visible in logcat. */
    private fun logTimings(width: Int, height: Int, inferenceMs: Double) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastLogMs < 1_000L) return
        lastLogMs = now
        Log.d(
            "RealAndriod/Hands",
            "camera hands ${width}x$height infer=${"%.1f".format(inferenceMs)}ms",
        )
    }

    private companion object {
        /** Target 12 hand updates per second. */
        const val MIN_FRAME_INTERVAL_MS = 83L
    }
}

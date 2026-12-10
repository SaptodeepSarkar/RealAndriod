package com.realandriod.app.hands

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.realandriod.app.capture.FpsCounter
import android.graphics.Matrix

/**
 * Wraps the MediaPipe Hand Landmarker in IMAGE mode and runs it on real camera frames.
 * The detector is intentionally synchronous so the CameraX analyzer executor provides the
 * backpressure; CameraX is configured to keep only the latest frame.
 */
class HandTracker(context: Context) {

    private val landmarker: HandLandmarker = HandLandmarker.createFromOptions(
        context,
        HandLandmarker.HandLandmarkerOptions.builder()
            .setBaseOptions(
                BaseOptions.builder()
                    .setModelAssetPath(MODEL_ASSET)
                    .build()
            )
            .setRunningMode(RunningMode.IMAGE)
            .setNumHands(2)
            .setMinHandDetectionConfidence(0.5f)
            .setMinHandPresenceConfidence(0.5f)
            .setMinTrackingConfidence(0.5f)
            .build(),
    )

    /**
     * Detect hands in [bitmap] and return the normalized landmarks. [rotationDegrees] rotates
     * the frame into display orientation first, so overlay coordinates line up with the preview.
     */
    fun detect(bitmap: Bitmap, rotationDegrees: Int, timestampMs: Long): HandDetectionFrame {
        val oriented = if (rotationDegrees != 0) {
            val matrix = Matrix().apply { postRotate(rotationDegrees.toFloat()) }
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        } else {
            bitmap
        }

        return try {
            val image = BitmapImageBuilder(oriented).build()
            val start = SystemClock.elapsedRealtimeNanos()
            val result = landmarker.detect(image)
            val inferenceMs = (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000.0

            val hands = result.landmarks().map { hand ->
                hand.map { landmark -> HandPoint(landmark.x(), landmark.y()) }
            }
            // Determine handedness from wrist position: back camera is not mirrored,
            // so a wrist on the left side of the frame (x < 0.5) is the user's left hand.
            val handedness = result.landmarks().map { hand ->
                val wristX = hand.get(0).x()
                if (wristX < 0.5f) "Left" else "Right"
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

    fun close() {
        landmarker.close()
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

    override fun analyze(image: ImageProxy) {
        val now = SystemClock.elapsedRealtime()
        try {
            val bitmap = image.toBitmap()
            val rotation = image.imageInfo.rotationDegrees
            try {
                val frame = tracker.detect(bitmap, rotation, now)
                HandState.publishFrame(frame)
            } finally {
                bitmap.recycle()
            }
            fpsCounter.onFrame(now)?.let(HandState::setFps)
            HandState.setError(null)
        } catch (error: Throwable) {
            HandState.setError("Hand detection failed: ${error.message}")
        } finally {
            image.close()
        }
    }
}

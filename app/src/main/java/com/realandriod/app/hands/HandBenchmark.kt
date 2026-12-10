package com.realandriod.app.hands

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

data class HandBenchmarkResult(
    val frames: Int,
    val totalMs: Double,
    val averageMs: Double,
    val fps: Double,
    val handsDetected: Int,
)

/**
 * Phase 0 spike S0.6.
 *
 * Measures MediaPipe Hand Landmarker throughput on 480x480 frames. This is a synthetic
 * image benchmark: it answers "can the model run at the required rate?" before the camera
 * pipeline exists. The camera-fed benchmark lands with Phase 3.
 */
object HandBenchmark {
    suspend fun run(context: Context, frames: Int = 30): HandBenchmarkResult =
        withContext(Dispatchers.Default) {
            val baseOptions = BaseOptions.builder()
                .setModelAssetPath(MODEL_ASSET)
                .build()

            val options = HandLandmarker.HandLandmarkerOptions.builder()
                .setBaseOptions(baseOptions)
                .setRunningMode(RunningMode.IMAGE)
                .setNumHands(2)
                .setMinHandDetectionConfidence(0.5f)
                .setMinHandPresenceConfidence(0.5f)
                .setMinTrackingConfidence(0.5f)
                .build()

            val landmarker = HandLandmarker.createFromOptions(context, options)
            val bitmap = Bitmap.createBitmap(480, 480, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.rgb(118, 126, 136))
            }
            val image = BitmapImageBuilder(bitmap).build()

            try {
                repeat(WARMUP_FRAMES) { landmarker.detect(image) }

                var hands = 0
                val start = SystemClock.elapsedRealtimeNanos()
                repeat(frames) {
                    hands += landmarker.detect(image).landmarks().size
                }
                val totalMs = (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000.0
                val averageMs = totalMs / frames

                HandBenchmarkResult(
                    frames = frames,
                    totalMs = totalMs,
                    averageMs = averageMs,
                    fps = if (averageMs > 0.0) 1_000.0 / averageMs else 0.0,
                    handsDetected = hands,
                )
            } finally {
                landmarker.close()
                bitmap.recycle()
            }
        }

    private const val MODEL_ASSET = "hand_landmarker.task"
    private const val WARMUP_FRAMES = 5
}

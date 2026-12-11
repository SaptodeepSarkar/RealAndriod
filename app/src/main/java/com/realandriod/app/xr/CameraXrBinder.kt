package com.realandriod.app.xr

import android.content.Context
import android.graphics.SurfaceTexture
import android.util.Log
import android.util.Size
import android.view.Surface
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.lifecycle.LifecycleOwner
import com.realandriod.app.hands.HandAnalyzer
import com.realandriod.app.hands.HandState
import com.realandriod.app.hands.HandTracker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

private const val TAG = "RealAndriodXr"

/**
 * Binds CameraX to the XR renderer: the preview renders straight into the GL external texture
 * (no PreviewView), and an ImageAnalysis stream feeds MediaPipe hand tracking.
 *
 * The binder is deliberately restartable. [stop] unbinds the camera, closes the MediaPipe
 * landmarker, releases the preview surface and shuts its executors down, so losing focus really
 * does turn the camera off instead of leaving it running in the background.
 *
 * Rotation comes from the Preview's [SurfaceRequest.TransformationInfo], never from
 * ImageAnalysis. Those are independent streams with independent target rotations; feeding the
 * analysis rotation into the preview quad was what left the passthrough 90° sideways.
 */
class CameraXrBinder(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val onPreviewGeometry: (PreviewGeometry) -> Unit = {},
) {
    /** This binder always selects the back camera. */
    private val frontFacing = false

    private var previewExecutor: ExecutorService? = null
    private var analysisExecutor: ExecutorService? = null
    private var provider: ProcessCameraProvider? = null
    private var tracker: HandTracker? = null
    private var previewSurface: Surface? = null

    /** True while CameraX is bound to a SurfaceTexture and the passthrough pipeline is live. */
    private var isRunning: Boolean = false
    /** The SurfaceTexture CameraX is currently bound to, used to make re-starts idempotent. */
    private var boundSurfaceTexture: SurfaceTexture? = null

    /**
     * Monotonic token for start/stop generations.
     *
     * Compose restarts the camera effect whenever its keys change and runs the old effect's
     * cleanup around the same time as the new effect's body. Without a generation guard a stale
     * `stop()` or a failed `start()` could unbind the camera *after* the new binding succeeded,
     * leaving a black, frozen passthrough. Every start claims a token; a start that finds the
     * token has moved on discards its work instead of touching the live pipeline.
     */
    private val generation = AtomicInteger(0)

    /** Camera resolution last negotiated with CameraX (width, height). */
    @Volatile
    var cameraSize: Pair<Int, Int> = Pair(0, 0)
        private set

    /** Starts the camera and analysis pipeline. Returns true when binding succeeded. */
    suspend fun start(cameraSurfaceTexture: SurfaceTexture, onError: (String) -> Unit): Boolean {
        val token = generation.incrementAndGet()
        return try {
            // Idempotent: if CameraX is already bound to this SurfaceTexture, don't tear the
            // pipeline down just to bring it back up. Releasing and re-binding the SurfaceTexture
            // under an active CameraX binding leaves CameraX in an unrecoverable state (the
            // passthrough freeze this fix addresses).
            if (isRunning && boundSurfaceTexture === cameraSurfaceTexture) {
                return true
            }
            releaseInternal()
            ensureExecutors()

            // Pre-set a default buffer size so CameraX has something valid before the first
            // surface request arrives.
            cameraSurfaceTexture.setDefaultBufferSize(1280, 720)

            val cameraProvider = withContext(Dispatchers.IO) {
                ProcessCameraProvider.getInstance(context).get()
            }
            // A newer start()/stop() may have run while we were waiting for the provider.
            if (generation.get() != token) return false
            provider = cameraProvider

            val handTracker = withContext(Dispatchers.IO) { HandTracker(context) }

            val previewExec = requireNotNull(previewExecutor)
            val rotation = displayRotation()
            val preview = Preview.Builder()
                .setTargetRotation(rotation)
                .build()
                .apply {
                    setSurfaceProvider(previewExec) { request ->
                        val res = request.resolution
                        cameraSize = Pair(res.width, res.height)

                        // Apply only the display correction on top of the SurfaceTexture's
                        // camera transform. This is the authoritative Preview geometry.
                        request.setTransformationInfoListener(previewExec) { info ->
                            val geometry = buildPreviewGeometry(request, info)
                            Log.d(
                                TAG,
                                "preview ${res.width}x${res.height} -> " +
                                    "${geometry.orientedWidth}x${geometry.orientedHeight}, " +
                                    "rotation=${geometry.appliedRotationDegrees}, " +
                                    "transformation=${info.rotationDegrees}, " +
                                    "hasCameraTransform=${info.hasCameraTransform()}",
                            )
                            onPreviewGeometry(geometry)
                        }

                        val surface = Surface(cameraSurfaceTexture)
                        previewSurface?.release()
                        previewSurface = surface

                        // Resize the texture to match the actual camera output.
                        cameraSurfaceTexture.setDefaultBufferSize(res.width, res.height)

                        request.provideSurface(surface, previewExec) { }
                    }
                }

            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .setTargetRotation(rotation)
                // Hand landmarks are low resolution. A smaller analysis frame makes the per-frame
                // YUV->RGBA->Bitmap conversions 4x cheaper without affecting the passthrough,
                // which stays on the independent Preview stream.
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setResolutionStrategy(
                            ResolutionStrategy(
                                Size(640, 480),
                                ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                            ),
                        )
                        .build(),
                )
                .build()
                .apply { setAnalyzer(analysisExecutor!!, HandAnalyzer(handTracker)) }

            // Final commit point: after this check there is no suspension, so no other start or
            // stop can interleave before the binding is live.
            if (generation.get() != token) {
                runCatching { handTracker.close() }
                return false
            }
            tracker = handTracker

            val selector = CameraSelector.DEFAULT_BACK_CAMERA
            cameraProvider.unbindAll()
            cameraProvider.bindToLifecycle(
                lifecycleOwner,
                selector,
                preview,
                analysis,
            )
            boundSurfaceTexture = cameraSurfaceTexture
            isRunning = true
            HandState.setRunning(true)
            true
        } catch (error: Throwable) {
            // If another generation owns the pipeline now, leave its state alone.
            if (generation.get() != token) {
                Log.w(TAG, "CameraXrBinder.start() superseded", error)
                return false
            }
            Log.e(TAG, "CameraXrBinder.start() failed", error)
            releaseInternal()
            isRunning = false
            boundSurfaceTexture = null
            HandState.setRunning(false)
            HandState.setError(error.message ?: error.javaClass.simpleName)
            onError(error.message ?: error.javaClass.simpleName)
            false
        }
    }

    private fun buildPreviewGeometry(
        request: SurfaceRequest,
        info: SurfaceRequest.TransformationInfo,
    ): PreviewGeometry {
        val displayDegrees = CameraProjection.displayRotationDegrees(displayRotation())
        val total = CameraProjection.within360(info.rotationDegrees)
        // Recover the sensor orientation from the total rotation. The listener can fire before
        // bindToLifecycle returns, so reading CameraInfo here would be racy.
        val sensor = CameraProjection.within360(
            if (frontFacing) total - displayDegrees else total + displayDegrees,
        )

        return if (info.hasCameraTransform()) {
            val (width, height) = CameraProjection.orientedSize(
                request.resolution.width,
                request.resolution.height,
                sensor,
            )
            PreviewGeometry(
                orientedWidth = width,
                orientedHeight = height,
                appliedRotationDegrees = CameraProjection.remainingRotationDegrees(
                    displayRotationDegrees = displayDegrees,
                    hasCameraTransform = true,
                    totalRotationDegrees = total,
                ),
            )
        } else {
            // CameraX copied the buffer, so the SurfaceTexture does not carry the sensor
            // rotation. Apply the full rotation and keep the buffer's own dimensions.
            PreviewGeometry(
                orientedWidth = request.resolution.width,
                orientedHeight = request.resolution.height,
                appliedRotationDegrees = total,
            )
        }
    }

    private fun displayRotation(): Int = context.display?.rotation ?: Surface.ROTATION_0

    private fun ensureExecutors() {
        if (previewExecutor == null || previewExecutor?.isShutdown == true) {
            previewExecutor = Executors.newSingleThreadExecutor()
        }
        if (analysisExecutor == null || analysisExecutor?.isShutdown == true) {
            analysisExecutor = Executors.newSingleThreadExecutor()
        }
    }

    private fun releaseInternal() {
        runCatching { provider?.unbindAll() }
        isRunning = false
        boundSurfaceTexture = null
        // Close the MediaPipe landmarker on the analysis executor, after any in-flight frame. The
        // tracker itself is also internally locked, but queuing the close means normal shutdown
        // never even blocks the main thread on an inference. Keep the ProcessCameraProvider
        // singleton alive; only unbind its use cases.
        val executor = analysisExecutor
        val handTracker = tracker
        tracker = null
        if (handTracker != null) {
            val queued = executor != null && !executor.isShutdown && runCatching {
                executor.execute { runCatching { handTracker.close() } }
            }.isSuccess
            if (!queued) runCatching { handTracker.close() }
        }
        runCatching { previewSurface?.release() }
        previewSurface = null
        HandState.setRunning(false)
    }

    /** Idempotent. Safe to call from lifecycle callbacks and from onDispose. */
    fun stop() {
        // Invalidate any start that is still in flight before tearing anything down.
        generation.incrementAndGet()
        releaseInternal()
        isRunning = false
        boundSurfaceTexture = null
        previewExecutor?.shutdown()
        analysisExecutor?.shutdown()
        previewExecutor = null
        analysisExecutor = null
        HandState.setFps(0f)
    }
}

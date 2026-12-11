package com.realandriod.app.xr

import android.content.Context
import android.media.Image
import android.util.Log
import android.view.Surface
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.Session
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.CameraNotAvailableException
import com.google.ar.core.exceptions.SessionPausedException
import com.google.ar.core.exceptions.UnavailableApkTooOldException
import com.google.ar.core.exceptions.UnavailableArcoreNotInstalledException
import com.google.ar.core.exceptions.UnavailableDeviceNotCompatibleException
import com.google.ar.core.exceptions.UnavailableSdkTooOldException
import com.google.ar.core.exceptions.UnavailableUserDeclinedInstallationException

private const val TAG = "RealAndriod/ArCore"

/**
 * Owns the ARCore [Session] and runs it on the GL render thread.
 *
 * Why the GL thread: ARCore writes the camera image into an OpenGL external texture, so
 * [Session.update] must run with the renderer's EGL context current. The renderer calls
 * [update] from `onDrawFrame`, which is exactly that thread.
 *
 * This class uses a plain (non-shared) ARCore session: ARCore owns the camera and provides both
 * the camera texture and CPU images ([TrackingFrame.cameraImage]). CameraX is therefore only used
 * on the IMU fallback path, which removes the double-camera-ownership defect of the old code.
 *
 * All public methods must be called on the GL thread except [requestPause] / [requestResume].
 */
class ArCoreTracking(private val context: Context) {

    /** One ARCore frame, reduced to what the renderer and the world need. */
    class TrackingFrame(
        /** Camera pose in ARCore session space (right-handed, +Y up, -Z forward). */
        val pose: XrPose,
        val timestampNs: Long,
        val isTracking: Boolean,
        /** The camera image for this frame, or null when unavailable. Caller must close it. */
        val cameraImage: Image?,
        val displayRotation: Int,
    )

    private var session: Session? = null
    private var textureId: Int = 0
    private var displayRotation: Int = Surface.ROTATION_0
    private var viewWidth: Int = 1
    private var viewHeight: Int = 1
    private var paused: Boolean = false

    @Volatile
    private var pauseRequested: Boolean = false

    @Volatile
    private var resumeRequested: Boolean = false

    /** Human-readable failure, or null when the session is healthy. */
    var lastError: String? = null
        private set

    val isRunning: Boolean get() = session != null

    /**
     * Creates the ARCore session if it does not exist yet. [textureId] must be an external OES
     * texture created on the current GL context. Returns true when ARCore is usable.
     */
    fun ensureStarted(textureId: Int, displayRotation: Int, width: Int, height: Int): Boolean {
        this.textureId = textureId
        this.displayRotation = displayRotation
        viewWidth = width.coerceAtLeast(1)
        viewHeight = height.coerceAtLeast(1)

        session?.let {
            setDisplayGeometry(displayRotation, width, height)
            return true
        }

        return try {
            val created = Session(context)
            val config = Config(created).apply {
                // None of these are needed for head tracking, and each costs CPU/GPU/thermal.
                planeFindingMode = Config.PlaneFindingMode.DISABLED
                depthMode = Config.DepthMode.DISABLED
                instantPlacementMode = Config.InstantPlacementMode.DISABLED
                augmentedFaceMode = Config.AugmentedFaceMode.DISABLED
                lightEstimationMode = Config.LightEstimationMode.DISABLED
                focusMode = Config.FocusMode.AUTO
                updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
            }
            created.configure(config)
            created.setCameraTextureName(textureId)
            created.setDisplayGeometry(displayRotation, width, height)
            created.resume()
            session = created
            paused = false
            lastError = null
            Log.i(TAG, "ARCore session started (6DoF)")
            true
        } catch (error: UnavailableArcoreNotInstalledException) {
            fail("ARCore is not installed", error)
            false
        } catch (error: UnavailableUserDeclinedInstallationException) {
            fail("ARCore installation was declined", error)
            false
        } catch (error: UnavailableApkTooOldException) {
            fail("The installed ARCore APK is too old", error)
            false
        } catch (error: UnavailableSdkTooOldException) {
            fail("This Android version is too old for ARCore", error)
            false
        } catch (error: UnavailableDeviceNotCompatibleException) {
            fail("This device is not ARCore compatible", error)
            false
        } catch (error: Throwable) {
            fail("ARCore session could not start", error)
            false
        }
    }

    /** True when ARCore is likely available on this device. Cheap enough to call at startup. */
    fun isSupported(): Boolean = runCatching {
        ArCoreApk.getInstance().checkAvailability(context) ==
            ArCoreApk.Availability.SUPPORTED_INSTALLED ||
            ArCoreApk.getInstance().checkAvailability(context) ==
            ArCoreApk.Availability.SUPPORTED_NOT_INSTALLED ||
            ArCoreApk.getInstance().checkAvailability(context) ==
            ArCoreApk.Availability.SUPPORTED_APK_TOO_OLD
    }.getOrDefault(false)

    fun setDisplayGeometry(rotation: Int, width: Int, height: Int) {
        val safeWidth = width.coerceAtLeast(1)
        val safeHeight = height.coerceAtLeast(1)
        if (rotation == displayRotation && safeWidth == viewWidth && safeHeight == viewHeight) return
        displayRotation = rotation
        viewWidth = safeWidth
        viewHeight = safeHeight
        runCatching { session?.setDisplayGeometry(rotation, safeWidth, safeHeight) }
            .onFailure { Log.w(TAG, "setDisplayGeometry failed", it) }
    }

    /**
     * Advances ARCore by one frame. Must be called on the GL thread with the EGL context current.
     * Returns null when no frame is available (paused, not started, or a transient error).
     *
     * [wantCameraImage] lets the caller skip the CPU-image acquisition on frames whose hand
     * inference would be dropped anyway, so ARCore's image queue is not touched needlessly.
     */
    fun update(wantCameraImage: Boolean = true): TrackingFrame? {
        if (pauseRequested) {
            pauseRequested = false
            resumeRequested = false
            runCatching { session?.pause() }.onFailure { Log.w(TAG, "pause failed", it) }
            paused = true
            return null
        }
        if (resumeRequested) {
            resumeRequested = false
            paused = false
            runCatching { session?.resume() }.onFailure { Log.w(TAG, "resume failed", it) }
        }
        if (paused) return null

        val active = session ?: return null
        val frame = try {
            active.update()
        } catch (error: CameraNotAvailableException) {
            fail("Camera became unavailable", error)
            return null
        } catch (error: SessionPausedException) {
            Log.w(TAG, "ARCore session was paused externally; resuming", error)
            runCatching { active.resume() }.onFailure { fail("Could not resume ARCore", it) }
            return null
        } catch (error: Throwable) {
            fail("ARCore update failed", error)
            return null
        }

        val camera = frame.camera
        val tracking = camera.trackingState == TrackingState.TRACKING
        val pose = camera.displayOrientedPose
        val timestampNs = frame.timestamp.takeIf { it > 0L } ?: System.nanoTime()

        // Only depth/semantic images require TRACKING. Per the ARCore Frame reference,
        // acquireCameraImage() explicitly does *not* require a tracked session: it throws
        // NotYetAvailableException for a few frames after start and occasionally while running.
        // Gating it on TRACKING (as this used to) meant that on a device whose VIO is slow or
        // unavailable, MediaPipe received no frames at all, so hands appeared frozen.
        val cameraImage = if (wantCameraImage) {
            runCatching { frame.acquireCameraImage() }
                .onFailure { error ->
                    if (error !is com.google.ar.core.exceptions.NotYetAvailableException) {
                        Log.w(TAG, "acquireCameraImage failed: ${error.javaClass.simpleName}", error)
                    }
                }
                .getOrNull()
        } else {
            null
        }

        return TrackingFrame(
            pose = XrPose(
                position = Vector3(pose.tx(), pose.ty(), pose.tz()),
                rotation = XrTransforms.normalize(Quaternion(pose.qx(), pose.qy(), pose.qz(), pose.qw())),
                timestampNs = timestampNs,
                isTracking = tracking,
            ),
            timestampNs = timestampNs,
            isTracking = tracking,
            cameraImage = cameraImage,
            displayRotation = displayRotation,
        )
    }

    /** Asks the GL thread to pause the session on the next [update]. */
    fun requestPause() {
        pauseRequested = true
    }

    /** Asks the GL thread to resume the session on the next [update]. */
    fun requestResume() {
        resumeRequested = true
        if (session == null) return
    }

    /** Stops and releases the session. Call on the GL thread. */
    fun stop() {
        val active = session
        session = null
        if (active != null) {
            runCatching { active.pause() }.onFailure { Log.w(TAG, "pause failed", it) }
            runCatching { active.close() }.onFailure { Log.w(TAG, "close failed", it) }
        }
        paused = false
    }

    private fun fail(message: String, error: Throwable) {
        lastError = message
        Log.w(TAG, message, error)
        stop()
    }
}

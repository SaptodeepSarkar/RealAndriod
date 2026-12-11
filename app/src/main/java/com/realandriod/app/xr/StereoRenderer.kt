package com.realandriod.app.xr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.opengl.Matrix
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import com.realandriod.app.hands.ArCoreHandSource
import com.realandriod.app.hosting.DisplayFrame
import com.realandriod.app.hosting.HostedDisplayController
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * OpenGL renderer for the XR shell.
 *
 * Scene model (everything is in world space):
 * ```
 * V       = inverse(headPose)                    // world -> head
 * V_eye   = T(±ipd/2, 0, 0) * V                  // stereo only
 * M_window= T(position) * R(rotation) * S(w/2, h/2, 1)
 * MVP     = P_eye * V_eye * M_window
 * ```
 * The old renderer converted a window to head space and then multiplied by the view matrix,
 * which transformed every panel twice and left panels unrotated (billboards). That is gone: a
 * window's stored quaternion is applied directly, so it stays fixed in the room as the head moves.
 *
 * Presentation:
 *  - [EyeLayout.MONO] (default, and the right choice for a lens-less headset): one pass.
 *  - [EyeLayout.STEREO_SBS]: two passes with per-eye view matrices and an optional Brown–Conrady
 *    distortion pass. The optics constants follow the Cardboard v1 model used by CardboardXR
 *    (Apache-2.0), reimplemented for OpenGL ES.
 *
 * ARCore owns the camera. Its camera image is drawn as a full-screen passthrough quad through the
 * external OES texture, and its CPU image feeds MediaPipe hand tracking. If ARCore cannot start,
 * the renderer tells the host to bind CameraX instead.
 */
class StereoRenderer(
    private val context: Context,
    /** Called with the camera SurfaceTexture and whether ARCore is the current camera owner. */
    private val onCameraSurfaceReady: (SurfaceTexture?, Boolean) -> Unit,
) : GLSurfaceView.Renderer {

    enum class EyeLayout { MONO, STEREO_SBS }

    companion object {
        private const val TAG = "RealAndriodXr"

        /** Legacy hosted-display size, still used for panels. */
        const val DISPLAY_WIDTH = 1280
        const val DISPLAY_HEIGHT = 720

        /** Cardboard v1 inter-lens distance in metres. */
        const val IPD_METERS = 0.063f

        // Cardboard v1 polynomial coefficients (CardboardXR / Cardboard SDK, Apache-2.0).
        const val DISTORTION_K1 = 0.441f
        const val DISTORTION_K2 = 0.156f

        private const val NEAR = 0.05f
        private const val FAR = 100f

        /**
         * ARCore usually reaches TRACKING within a second or two. If it has not done so by this
         * point, the session is not going to work on this device and keeping it alive blocks the
         * camera from the working fallback.
         */
        private const val AR_TRACKING_TIMEOUT_MS = 8_000L

        private val VERTEX_SHADER = """
            uniform mat4 uMvp;
            uniform mat4 uTexMatrix;
            attribute vec2 aPos;
            attribute vec2 aTex;
            varying vec2 vTex;
            void main() {
                vTex = (uTexMatrix * vec4(aTex, 0.0, 1.0)).xy;
                gl_Position = uMvp * vec4(aPos, 0.0, 1.0);
            }
        """.trimIndent()

        private val FRAGMENT_EXTERNAL = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            uniform samplerExternalOES uTexture;
            uniform vec4 uTint;
            varying vec2 vTex;
            void main() {
                gl_FragColor = vec4(texture2D(uTexture, vTex).rgb, 1.0) * uTint;
            }
        """.trimIndent()

        private val FRAGMENT_2D = """
            precision mediump float;
            uniform sampler2D uTexture;
            uniform vec2 uFlip;
            uniform vec4 uTint;
            varying vec2 vTex;
            void main() {
                vec2 uv = vec2(mix(vTex.x, 1.0 - vTex.x, uFlip.x),
                               mix(vTex.y, 1.0 - vTex.y, uFlip.y));
                vec4 c = texture2D(uTexture, uv);
                gl_FragColor = vec4(c.rgb, 1.0) * uTint;
            }
        """.trimIndent()

        private val FRAGMENT_DISTORT = """
            precision mediump float;
            uniform sampler2D uTexture;
            uniform vec2 uDistortion;
            varying vec2 vTex;
            void main() {
                vec2 p = vTex * 2.0 - 1.0;
                float r2 = dot(p, p);
                float factor = 1.0 + uDistortion.x * r2 + uDistortion.y * r2 * r2;
                vec2 warped = p / factor;
                vec2 uv = warped * 0.5 + 0.5;
                if (uv.x < 0.0 || uv.x > 1.0 || uv.y < 0.0 || uv.y > 1.0) {
                    gl_FragColor = vec4(0.0, 0.0, 0.0, 1.0);
                } else {
                    gl_FragColor = vec4(texture2D(uTexture, uv).rgb, 1.0);
                }
            }
        """.trimIndent()
    }

    private class Program(
        val id: Int,
        val aPos: Int,
        val aTex: Int,
        val uMvp: Int,
        val uTexMatrix: Int,
        val uTexture: Int,
        val uFlip: Int,
        val uTint: Int,
        val uDistortion: Int,
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val arCore = ArCoreTracking(context)
    private val handSource = ArCoreHandSource(context)

    private var externalProgram: Program? = null
    private var quadProgram: Program? = null
    private var distortProgram: Program? = null

    private var externalTextureId = 0
    private var cameraSurfaceTexture: SurfaceTexture? = null

    /** True while ARCore is driving the camera and camera tracking. */
    @Volatile
    private var arCoreActive = false
    @Volatile
    private var arCoreTexturesReady = false

    /** When this surface started trying to track, and whether ARCore ever reached TRACKING. */
    private var arCoreStartMs = 0L
    private var arCoreEverTracked = false

    // Scratch matrices reused by the render loop. These were allocated per window/eye every
    // frame, which is pure GC churn on the GL thread.
    private val windowTranslation = FloatArray(16)
    private val windowRotation = FloatArray(16)
    private val launcherTranslation = FloatArray(16)
    private val launcherRotated = FloatArray(16)
    private val inverseHeadRotation = FloatArray(16)
    private val orthoScratch = FloatArray(16)

    private val panelTextures = mutableMapOf<String, Int>()
    private val panelTextureSize = mutableMapOf<String, Pair<Int, Int>>()
    private var launcherTextureId = 0
    private var launcherBitmapRef: Bitmap? = null
    private var previousWindowIds = emptySet<String>()

    private var viewWidth = 1
    private var viewHeight = 1

    // Stereo / distortion
    private var eyeLayout = EyeLayout.MONO
    private var distortionEnabled = false
    private var fovYDeg = XrMath.FOV_Y_DEG
    private val ipd = IPD_METERS
    private var eyeFbo = 0
    private var eyeColorTexture = 0
    private var eyeDepthBuffer = 0
    private var eyeBufferWidth = 0
    private var eyeBufferHeight = 0

    private val projection = FloatArray(16)
    private val eyeProjection = FloatArray(16)
    private val view = FloatArray(16)
    private val eyeView = FloatArray(16)
    private val model = FloatArray(16)
    private val mvp = FloatArray(16)
    private val temp = FloatArray(16)
    private val cameraTexMatrix = FloatArray(16)
    private val identity = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    private val identityTex = FloatArray(16).also { Matrix.setIdentityM(it, 0) }

    /** Preview geometry reported by CameraX on the fallback path. */
    @Volatile
    private var previewGeometry: PreviewGeometry? = null

    private val quad = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
    private val texCoords = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)
    private val quadBuffer = quad.toFloatBuffer()
    private val texBuffer = texCoords.toFloatBuffer()
    private val defaultTint = floatArrayOf(1f, 1f, 1f, 1f)
    private val focusedTint = floatArrayOf(1.12f, 1.12f, 1.12f, 1f)

    fun setEyeLayout(layout: EyeLayout) {
        eyeLayout = layout
    }

    fun setDistortionEnabled(enabled: Boolean) {
        distortionEnabled = enabled
    }

    /** Called by the CameraX fallback binder when its preview transform is known. */
    fun setPreviewGeometry(geometry: PreviewGeometry) {
        previewGeometry = geometry
    }

    fun requestPause() {
        arCore.requestPause()
    }

    fun requestResume() {
        arCore.requestResume()
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        releaseGl()

        externalProgram = createProgram(VERTEX_SHADER, FRAGMENT_EXTERNAL)
        quadProgram = createProgram(VERTEX_SHADER, FRAGMENT_2D)
        distortProgram = createProgram(VERTEX_SHADER, FRAGMENT_DISTORT)

        externalTextureId = createExternalTexture()
        setupCameraSurfaceTexture()
        GLES20.glClearColor(0f, 0f, 0f, 1f)
    }

    private fun setupCameraSurfaceTexture() {
        // No frame-available listener: the render loop pulls the newest frame once per pass with
        // updateTexImage(), which is the standard GLSurfaceView + camera pattern. Relying on the
        // callback (registered from a thread with no Looper) was a source of frozen previews.
        val texture = SurfaceTexture(externalTextureId)
        cameraSurfaceTexture = texture

        // `android.hardware.camera.ar` is required for an ARCore-certified device. When it is
        // absent ARCore can create a session but its VIO never establishes tracking (this phone
        // logs a permanent camera/IMU desync and stays kNotTracking). Using it anyway steals the
        // camera from CameraX and starves both the preview and hand tracking, so fall back
        // immediately instead of waiting for the watchdog.
        val arCertified = context.packageManager.hasSystemFeature("android.hardware.camera.ar")
        val rotation = displayRotation()
        val started = arCertified &&
            arCore.ensureStarted(externalTextureId, rotation, viewWidth, viewHeight)
        arCoreActive = started
        arCoreTexturesReady = started
        if (started) {
            arCoreStartMs = SystemClock.elapsedRealtime()
            arCoreEverTracked = false
            XrState.setTrackingNote(null)
        } else if (!arCertified) {
            val reason = "3DoF: this phone is not ARCore-certified (no camera.ar)"
            XrState.setTrackingNote(reason)
            Log.i(TAG, "ARCore not attempted: $reason")
        } else {
            val reason = arCore.lastError ?: "ARCore could not start — using 3DoF"
            XrState.setTrackingNote(reason)
            Log.w(TAG, "ARCore failed to start: $reason")
        }
        mainHandler.post {
            onCameraSurfaceReady(texture, started)
            if (!started) {
                TrackingService.onArCoreTracking(false)
            }
        }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewWidth = width.coerceAtLeast(1)
        viewHeight = height.coerceAtLeast(1)
        arCore.setDisplayGeometry(displayRotation(), viewWidth, viewHeight)
        updateProjection()
        if (distortionEnabled && eyeLayout == EyeLayout.STEREO_SBS) {
            ensureEyeBuffer(eyeWidth(), viewHeight)
        }
    }

    private fun updateProjection() {
        Matrix.perspectiveM(
            projection, 0, fovYDeg, viewWidth.toFloat() / viewHeight.toFloat(), NEAR, FAR,
        )
        Matrix.perspectiveM(
            eyeProjection, 0, fovYDeg, eyeWidth().toFloat() / viewHeight.toFloat(), NEAR, FAR,
        )
    }

    override fun onDrawFrame(gl: GL10?) {
        if (arCoreActive) {
            pumpArCore()
        } else {
            pumpCameraXTexture()
        }

        val headPose = SpatialWorld.worldFrame.value.headPose
        buildViewMatrix(headPose, view)
        uploadPanelFrames()
        uploadLauncherTexture()

        if (eyeLayout == EyeLayout.MONO) {
            GLES20.glViewport(0, 0, viewWidth, viewHeight)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
            drawPassthrough()
            drawScene(view, projection, eyeOffsetX = 0f)
        } else {
            renderStereo(headPose)
        }
    }

    // ------------------------------------------------------------------
    // Camera pumping
    // ------------------------------------------------------------------

    private fun pumpArCore() {
        val now = SystemClock.elapsedRealtime()
        val frame = arCore.update(wantCameraImage = handSource.wantsFrame(now))
        if (frame == null) {
            // Paused, or ARCore failed. On failure, hand the camera over to CameraX once.
            if (!arCore.isRunning && arCore.lastError != null) {
                fallBackFromArCore(arCore.lastError ?: "ARCore stopped")
            }
            return
        }

        if (frame.isTracking) {
            arCoreEverTracked = true
        } else if (!arCoreEverTracked && now - arCoreStartMs > AR_TRACKING_TIMEOUT_MS) {
            // ARCore started but never produced a tracked pose. That is the signature of an
            // uncertified / badly calibrated device: keeping the session alive freezes the
            // preview and starves hands. Switch to the honest CameraX + IMU 3DoF path.
            fallBackFromArCore(
                "ARCore could not establish 6DoF on this phone — using IMU 3DoF",
            )
            return
        }

        TrackingService.onArCoreFrame(frame.pose)
        frame.cameraImage?.let { image ->
            handSource.submit(image, rotationDegrees(frame.displayRotation))
        }

        if (arCoreTexturesReady) {
            val texture = cameraSurfaceTexture
            if (texture != null) {
                runCatching { texture.updateTexImage() }
                runCatching { texture.getTransformMatrix(cameraTexMatrix) }
            }
        }
    }

    /**
     * Leaves ARCore for the CameraX + IMU path. Called on the GL thread; closing the session here
     * releases the camera before CameraX binds to the same SurfaceTexture.
     */
    private fun fallBackFromArCore(reason: String) {
        Log.w(TAG, "Falling back from ARCore: $reason")
        arCoreActive = false
        arCoreTexturesReady = false
        runCatching { arCore.stop() }
        XrState.setTrackingNote(reason)
        cameraSurfaceTexture?.let { texture ->
            mainHandler.post { onCameraSurfaceReady(texture, false) }
        }
        TrackingService.onArCoreTracking(false)
    }

    private fun pumpCameraXTexture() {
        val texture = cameraSurfaceTexture ?: return
        // updateTexImage() is a cheap no-op when no new camera frame has arrived, so pulling it
        // every render pass is safe and cannot leave the preview stuck on an old frame.
        runCatching { texture.updateTexImage() }
        runCatching { texture.getTransformMatrix(cameraTexMatrix) }
    }

    // ------------------------------------------------------------------
    // Scene
    // ------------------------------------------------------------------

    private fun drawPassthrough() {
        val program = externalProgram ?: return
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)

        if (arCoreActive) {
            // The SurfaceTexture transform already maps the camera image into display orientation,
            // so drawing a full-screen NDC quad with that tex matrix is enough.
            drawQuad(
                program = program,
                textureId = externalTextureId,
                external = true,
                texMatrix = cameraTexMatrix,
                mvp = identity,
                flipX = 0f,
                flipY = 0f,
                tint = defaultTint,
            )
            return
        }

        val geometry = previewGeometry ?: return
        val fit = CameraProjection.cover(
            camWidth = geometry.orientedWidth,
            camHeight = geometry.orientedHeight,
            viewWidth = viewWidth,
            viewHeight = viewHeight,
            rotationDegrees = geometry.appliedRotationDegrees,
        ) ?: return

        Matrix.setIdentityM(model, 0)
        Matrix.rotateM(model, 0, -fit.rotation.toFloat(), 0f, 0f, 1f)
        Matrix.scaleM(model, 0, fit.width / 2f, fit.height / 2f, 1f)
        Matrix.orthoM(
            orthoScratch, 0,
            -viewWidth / 2f, viewWidth / 2f,
            -viewHeight / 2f, viewHeight / 2f,
            -1f, 1f,
        )
        Matrix.multiplyMM(mvp, 0, orthoScratch, 0, model, 0)
        drawQuad(
            program = program,
            textureId = externalTextureId,
            external = true,
            texMatrix = cameraTexMatrix,
            mvp = mvp,
            flipX = 0f,
            flipY = 0f,
            tint = defaultTint,
        )
    }

    private fun drawScene(viewMatrix: FloatArray, projectionMatrix: FloatArray, eyeOffsetX: Float) {
        val program = quadProgram ?: return
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthFunc(GLES20.GL_LEQUAL)
        GLES20.glDisable(GLES20.GL_BLEND)

        val windows = SpatialWindowManager.windows.value
        val focusedId = SpatialWindowManager.focusedId.value

        // Release textures for removed windows.
        val currentIds = windows.map { it.id }.toSet()
        (previousWindowIds - currentIds).forEach { removePanelTexture(it) }
        previousWindowIds = currentIds

        val ordered = windows.sortedBy { if (it.id == focusedId) 1 else 0 }
        for (window in ordered) {
            val textureId = panelTextures[window.id] ?: continue
            Matrix.setIdentityM(windowTranslation, 0)
            Matrix.translateM(
                windowTranslation, 0,
                window.position.x, window.position.y, window.position.z,
            )
            XrTransforms.rotationMatrix(window.rotation, windowRotation)
            Matrix.multiplyMM(model, 0, windowTranslation, 0, windowRotation, 0)
            Matrix.scaleM(model, 0, window.widthMeters / 2f, window.heightMeters / 2f, 1f)

            Matrix.multiplyMM(mvp, 0, projectionMatrix, 0, viewMatrix, 0)
            Matrix.multiplyMM(mvp, 0, mvp, 0, model, 0)
            drawQuad(
                program = program,
                textureId = textureId,
                external = false,
                texMatrix = identityTex,
                mvp = mvp,
                flipX = 0f,
                flipY = 1f,
                tint = if (window.id == focusedId) focusedTint else defaultTint,
            )
        }

        // Palm launcher, drawn after (on top of) windows it may overlap.
        val launcher = LauncherState.panel.value
        val launcherTexture = launcherTextureId
        if (launcher != null && launcherTexture != 0) {
            Matrix.setIdentityM(launcherTranslation, 0)
            Matrix.translateM(
                launcherTranslation, 0,
                launcher.position.x, launcher.position.y, launcher.position.z,
            )
            XrTransforms.rotationMatrix(launcher.rotation, windowRotation)
            Matrix.multiplyMM(launcherRotated, 0, launcherTranslation, 0, windowRotation, 0)
            launcherRotated.copyInto(model)
            Matrix.scaleM(model, 0, launcher.widthMeters / 2f, launcher.heightMeters / 2f, 1f)
            Matrix.multiplyMM(mvp, 0, projectionMatrix, 0, viewMatrix, 0)
            Matrix.multiplyMM(mvp, 0, mvp, 0, model, 0)
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            drawQuad(
                program = program,
                textureId = launcherTexture,
                external = false,
                texMatrix = identityTex,
                mvp = mvp,
                flipX = 0f,
                flipY = 1f,
                tint = defaultTint,
            )
            GLES20.glDisable(GLES20.GL_BLEND)
        }

        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
    }

    private fun renderStereo(headPose: XrPose) {
        val halfWidth = eyeWidth()
        val useDistortion = distortionEnabled

        if (useDistortion) ensureEyeBuffer(halfWidth, viewHeight)

        // Clear the whole screen once; per-eye clears below are scissored so the first eye is
        // never erased by the second.
        GLES20.glViewport(0, 0, viewWidth, viewHeight)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)

        for (eye in 0..1) {
            val sign = if (eye == 0) -1f else 1f
            // V_eye = T(-eyeOffset) * V.
            System.arraycopy(view, 0, eyeView, 0, 16)
            Matrix.translateM(eyeView, 0, -sign * ipd / 2f, 0f, 0f)

            if (useDistortion) {
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, eyeFbo)
                GLES20.glViewport(0, 0, halfWidth, viewHeight)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
                drawPassthrough()
                drawScene(eyeView, eyeProjection, eyeOffsetX = 0f)
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)

                val program = distortProgram ?: continue
                GLES20.glViewport(eye * halfWidth, 0, halfWidth, viewHeight)
                GLES20.glDisable(GLES20.GL_DEPTH_TEST)
                GLES20.glEnable(GLES20.GL_SCISSOR_TEST)
                GLES20.glScissor(eye * halfWidth, 0, halfWidth, viewHeight)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
                GLES20.glUseProgram(program.id)
                GLES20.glUniformMatrix4fv(program.uMvp, 1, false, identity, 0)
                GLES20.glUniformMatrix4fv(program.uTexMatrix, 1, false, identityTex, 0)
                GLES20.glUniform2f(program.uDistortion, DISTORTION_K1, DISTORTION_K2)
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, eyeColorTexture)
                GLES20.glUniform1i(program.uTexture, 0)
                drawFullscreenQuad(program)
            } else {
                GLES20.glViewport(eye * halfWidth, 0, halfWidth, viewHeight)
                GLES20.glEnable(GLES20.GL_SCISSOR_TEST)
                GLES20.glScissor(eye * halfWidth, 0, halfWidth, viewHeight)
                GLES20.glClear(GLES20.GL_DEPTH_BUFFER_BIT)
                GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
                drawPassthrough()
                drawScene(eyeView, eyeProjection, eyeOffsetX = 0f)
            }
        }
        GLES20.glViewport(0, 0, viewWidth, viewHeight)
    }

    private fun eyeWidth(): Int = if (eyeLayout == EyeLayout.STEREO_SBS) {
        (viewWidth / 2).coerceAtLeast(1)
    } else {
        viewWidth
    }

    // ------------------------------------------------------------------
    // Textures
    // ------------------------------------------------------------------

    private fun uploadPanelFrames() {
        val windows = SpatialWindowManager.windows.value
        if (windows.isEmpty()) return
        for (window in windows) {
            if (!panelTextures.containsKey(window.id)) {
                panelTextures[window.id] = createTexture2D()
                panelTextureSize[window.id] = Pair(0, 0)
            }
        }
        for (window in windows) {
            val textureId = panelTextures[window.id] ?: continue
            val frame = HostedDisplayController.pollDisplayFrame(window.id) ?: continue
            try {
                uploadFrameToTexture(textureId, window.id, frame)
            } finally {
                HostedDisplayController.recycleDisplayFrame(window.id, frame)
            }
        }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
    }

    private fun uploadFrameToTexture(textureId: Int, panelId: String, frame: DisplayFrame) {
        val (prevW, prevH) = panelTextureSize[panelId] ?: Pair(0, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
        if (frame.width != prevW || frame.height != prevH) {
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA,
                frame.width, frame.height, 0,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null,
            )
            panelTextureSize[panelId] = Pair(frame.width, frame.height)
        }
        GLES20.glTexSubImage2D(
            GLES20.GL_TEXTURE_2D, 0, 0, 0,
            frame.width, frame.height,
            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, frame.pixels,
        )
    }

    private fun uploadLauncherTexture() {
        val bitmap = LauncherState.bitmap.value
        if (bitmap == null) return
        if (bitmap === launcherBitmapRef && launcherTextureId != 0) return

        if (launcherTextureId == 0) launcherTextureId = createTexture2D()
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, launcherTextureId)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        launcherBitmapRef = bitmap
    }

    fun removePanelTexture(panelId: String) {
        panelTextures.remove(panelId)?.let { textureId ->
            GLES20.glDeleteTextures(1, intArrayOf(textureId), 0)
            panelTextureSize.remove(panelId)
        }
    }

    // ------------------------------------------------------------------
    // GL helpers
    // ------------------------------------------------------------------

    private fun drawQuad(
        program: Program,
        textureId: Int,
        external: Boolean,
        texMatrix: FloatArray,
        mvp: FloatArray,
        flipX: Float,
        flipY: Float,
        tint: FloatArray,
    ) {
        GLES20.glUseProgram(program.id)
        GLES20.glUniformMatrix4fv(program.uMvp, 1, false, mvp, 0)
        GLES20.glUniformMatrix4fv(program.uTexMatrix, 1, false, texMatrix, 0)
        GLES20.glUniform4fv(program.uTint, 1, tint, 0)
        GLES20.glUniform2f(program.uFlip, flipX, flipY)

        val target = if (external) GLES11Ext.GL_TEXTURE_EXTERNAL_OES else GLES20.GL_TEXTURE_2D
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(target, textureId)
        GLES20.glUniform1i(program.uTexture, 0)

        bindQuadAttributes(program)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(program.aPos)
        GLES20.glDisableVertexAttribArray(program.aTex)
        GLES20.glBindTexture(target, 0)
    }

    private fun drawFullscreenQuad(program: Program) {
        bindQuadAttributes(program)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(program.aPos)
        GLES20.glDisableVertexAttribArray(program.aTex)
    }

    private fun bindQuadAttributes(program: Program) {
        quadBuffer.position(0)
        GLES20.glEnableVertexAttribArray(program.aPos)
        GLES20.glVertexAttribPointer(program.aPos, 2, GLES20.GL_FLOAT, false, 0, quadBuffer)
        texBuffer.position(0)
        GLES20.glEnableVertexAttribArray(program.aTex)
        GLES20.glVertexAttribPointer(program.aTex, 2, GLES20.GL_FLOAT, false, 0, texBuffer)
    }

    private fun ensureEyeBuffer(width: Int, height: Int) {
        if (eyeFbo != 0 && width == eyeBufferWidth && height == eyeBufferHeight) return
        releaseEyeBuffer()
        eyeBufferWidth = width
        eyeBufferHeight = height

        val textures = IntArray(1)
        GLES20.glGenTextures(1, textures, 0)
        eyeColorTexture = textures[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, eyeColorTexture)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, width, height, 0,
            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null,
        )
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)

        val depth = IntArray(1)
        GLES20.glGenRenderbuffers(1, depth, 0)
        eyeDepthBuffer = depth[0]
        GLES20.glBindRenderbuffer(GLES20.GL_RENDERBUFFER, eyeDepthBuffer)
        GLES20.glRenderbufferStorage(GLES20.GL_RENDERBUFFER, GLES20.GL_DEPTH_COMPONENT16, width, height)
        GLES20.glBindRenderbuffer(GLES20.GL_RENDERBUFFER, 0)

        val buffers = IntArray(1)
        GLES20.glGenFramebuffers(1, buffers, 0)
        eyeFbo = buffers[0]
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, eyeFbo)
        GLES20.glFramebufferTexture2D(
            GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, eyeColorTexture, 0,
        )
        GLES20.glFramebufferRenderbuffer(
            GLES20.GL_FRAMEBUFFER, GLES20.GL_DEPTH_ATTACHMENT, GLES20.GL_RENDERBUFFER, eyeDepthBuffer,
        )
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
    }

    private fun releaseEyeBuffer() {
        if (eyeFbo != 0) GLES20.glDeleteFramebuffers(1, intArrayOf(eyeFbo), 0)
        if (eyeColorTexture != 0) GLES20.glDeleteTextures(1, intArrayOf(eyeColorTexture), 0)
        if (eyeDepthBuffer != 0) GLES20.glDeleteRenderbuffers(1, intArrayOf(eyeDepthBuffer), 0)
        eyeFbo = 0
        eyeColorTexture = 0
        eyeDepthBuffer = 0
        eyeBufferWidth = 0
        eyeBufferHeight = 0
    }

    /** Builds V = R(conjugate(head)) * T(-headPosition). */
    private fun buildViewMatrix(headPose: XrPose, out: FloatArray) {
        XrTransforms.rotationMatrix(headPose.rotation.conjugate(), inverseHeadRotation)
        Matrix.setIdentityM(temp, 0)
        Matrix.translateM(temp, 0, -headPose.position.x, -headPose.position.y, -headPose.position.z)
        Matrix.multiplyMM(out, 0, inverseHeadRotation, 0, temp, 0)
    }

    private fun createExternalTexture(): Int {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, ids[0])
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
        return ids[0]
    }

    private fun createTexture2D(): Int {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ids[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        return ids[0]
    }

    private fun createProgram(vertexSource: String, fragmentSource: String): Program {
        val vertex = compileShader(GLES20.GL_VERTEX_SHADER, vertexSource)
        val fragment = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSource)
        val program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vertex)
        GLES20.glAttachShader(program, fragment)
        GLES20.glLinkProgram(program)
        val status = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0)
        if (status[0] != GLES20.GL_TRUE) {
            val log = GLES20.glGetProgramInfoLog(program)
            GLES20.glDeleteProgram(program)
            throw IllegalStateException("Program link failed: $log")
        }
        GLES20.glDeleteShader(vertex)
        GLES20.glDeleteShader(fragment)
        return Program(
            id = program,
            aPos = GLES20.glGetAttribLocation(program, "aPos"),
            aTex = GLES20.glGetAttribLocation(program, "aTex"),
            uMvp = GLES20.glGetUniformLocation(program, "uMvp"),
            uTexMatrix = GLES20.glGetUniformLocation(program, "uTexMatrix"),
            uTexture = GLES20.glGetUniformLocation(program, "uTexture"),
            uFlip = GLES20.glGetUniformLocation(program, "uFlip"),
            uTint = GLES20.glGetUniformLocation(program, "uTint"),
            uDistortion = GLES20.glGetUniformLocation(program, "uDistortion"),
        )
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] != GLES20.GL_TRUE) {
            val log = GLES20.glGetShaderInfoLog(shader)
            GLES20.glDeleteShader(shader)
            throw IllegalStateException("Shader compile failed: $log")
        }
        return shader
    }

    private fun releaseGl() {
        mainHandler.post { onCameraSurfaceReady(null, false) }
        runCatching { arCore.stop() }
        arCoreActive = false
        arCoreTexturesReady = false

        runCatching { cameraSurfaceTexture?.release() }
        cameraSurfaceTexture = null

        val textures = mutableListOf<Int>()
        if (externalTextureId != 0) textures.add(externalTextureId)
        textures.addAll(panelTextures.values)
        if (launcherTextureId != 0) textures.add(launcherTextureId)
        if (textures.isNotEmpty()) {
            GLES20.glDeleteTextures(textures.size, textures.toIntArray(), 0)
        }
        externalTextureId = 0
        panelTextures.clear()
        panelTextureSize.clear()
        launcherTextureId = 0
        launcherBitmapRef = null

        externalProgram?.let { GLES20.glDeleteProgram(it.id) }
        quadProgram?.let { GLES20.glDeleteProgram(it.id) }
        distortProgram?.let { GLES20.glDeleteProgram(it.id) }
        externalProgram = null
        quadProgram = null
        distortProgram = null

        releaseEyeBuffer()
    }

    private fun displayRotation(): Int = context.display?.rotation ?: Surface.ROTATION_0

    private fun rotationDegrees(rotation: Int): Int = when (rotation) {
        Surface.ROTATION_90 -> 90
        Surface.ROTATION_180 -> 180
        Surface.ROTATION_270 -> 270
        else -> 0
    }

    private fun FloatArray.toFloatBuffer(): FloatBuffer =
        ByteBuffer.allocateDirect(size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(this@toFloatBuffer)
                position(0)
            }
}

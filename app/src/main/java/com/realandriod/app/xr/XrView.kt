package com.realandriod.app.xr

import android.content.Context
import android.opengl.GLSurfaceView

/**
 * GLSurfaceView hosting the XR renderer.
 *
 * Pausing forwards to the renderer so ARCore can release the camera on the GL thread; resuming
 * asks it to resume on the same thread. The EGL context is preserved across pause, so the renderer
 * is not recreated on every app switch.
 */
class XrView(
    context: Context,
    renderer: GLSurfaceView.Renderer,
    private val onPauseTracking: () -> Unit = {},
    private val onResumeTracking: () -> Unit = {},
) : GLSurfaceView(context) {

    init {
        setEGLContextClientVersion(2)
        setEGLConfigChooser(8, 8, 8, 8, 16, 0)
        setRenderer(renderer)
        renderMode = RENDERMODE_CONTINUOUSLY
        preserveEGLContextOnPause = true
    }

    override fun onPause() {
        onPauseTracking()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        onResumeTracking()
    }
}

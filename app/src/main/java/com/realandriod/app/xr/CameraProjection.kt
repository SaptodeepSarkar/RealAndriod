package com.realandriod.app.xr

import kotlin.math.max

/**
 * Geometry the GL renderer needs for the Preview stream.
 *
 * All rotations are CLOCKWISE, matching CameraX / Android conventions. OpenGL treats positive
 * angles as counter-clockwise, so [XrRenderer] negates these values.
 */
data class PreviewGeometry(
    /** Preview size after the SurfaceTexture camera transform's sensor -> natural rotation. */
    val orientedWidth: Int,
    val orientedHeight: Int,
    /** Clockwise rotation still required on top of SurfaceTexture.getTransformMatrix(). */
    val appliedRotationDegrees: Int,
)

/**
 * Pure geometry for the passthrough background.
 *
 * Keeping this out of the GL renderer makes the "cover the screen without stretching, and never
 * divide by zero" contract unit-testable. A black passthrough used to be caused by a perspective
 * projection at z=0, and a NaN/black texture by an uninitialised preview size producing 0/0.
 *
 * Camera rotation is subtle: when a Preview is fed to a SurfaceTexture, CameraX's camera transform
 * is already in the buffer, so the quad must only apply the display correction. Using
 * ImageAnalysis.rotationDegrees here double-counted the sensor rotation and left the image 90°
 * sideways. See [remainingRotationDegrees].
 */
object CameraProjection {

    fun within360(degrees: Int): Int = ((degrees % 360) + 360) % 360

    /** Surface.ROTATION_0/90/180/270 -> 0/90/180/270. */
    fun displayRotationDegrees(displayRotation: Int): Int = when (displayRotation) {
        0 -> 0
        1 -> 90
        2 -> 180
        3 -> 270
        else -> 0
    }

    /**
     * Clockwise rotation from the raw sensor buffer to the display. This is CameraX's
     * CameraInfo.getSensorRotationDegrees(displayRotation), and equals
     * SurfaceRequest.TransformationInfo.rotationDegrees when the target is the display.
     */
    fun totalRotationDegrees(
        sensorRotationDegrees: Int,
        displayRotationDegrees: Int,
        frontFacing: Boolean,
    ): Int = within360(
        if (frontFacing) {
            sensorRotationDegrees + displayRotationDegrees
        } else {
            sensorRotationDegrees - displayRotationDegrees
        },
    )

    /**
     * Clockwise rotation still needed after SurfaceTexture.getTransformMatrix() has been applied.
     *
     * With a camera transform the SurfaceTexture already carries the sensor orientation, so only
     * the display correction remains (CameraX PreviewTransformation uses -displayRotation).
     * Without it CameraX copied the buffer itself, so the full rotation must be applied.
     */
    fun remainingRotationDegrees(
        displayRotationDegrees: Int,
        hasCameraTransform: Boolean,
        totalRotationDegrees: Int,
    ): Int = if (hasCameraTransform) {
        within360(-displayRotationDegrees)
    } else {
        within360(totalRotationDegrees)
    }

    /** Natural orientation of a sensor buffer: 90/270-mounted sensors swap the axes. */
    fun orientedSize(
        bufferWidth: Int,
        bufferHeight: Int,
        sensorRotationDegrees: Int,
    ): Pair<Int, Int> = if (within360(sensorRotationDegrees) % 180 == 90) {
        bufferHeight to bufferWidth
    } else {
        bufferWidth to bufferHeight
    }

    data class Cover(
        /** Uniform scale applied to the camera rectangle. */
        val scale: Float,
        /** Unrotated camera rectangle size in pixels after scaling. */
        val width: Float,
        val height: Float,
        /** Clockwise rotation, normalised to 0/90/180/270. */
        val rotation: Int,
    )

    /**
     * Return the cover fit for [camWidth]x[camHeight] on a [viewWidth]x[viewHeight] screen.
     * Null when any dimension is invalid, so callers can fall back instead of propagating NaN.
     */
    fun cover(
        camWidth: Int,
        camHeight: Int,
        viewWidth: Int,
        viewHeight: Int,
        rotationDegrees: Int,
    ): Cover? {
        if (camWidth <= 0 || camHeight <= 0 || viewWidth <= 0 || viewHeight <= 0) return null
        val rotation = within360(rotationDegrees)
        if (rotation != 0 && rotation != 90 && rotation != 180 && rotation != 270) return null

        val sideways = rotation == 90 || rotation == 270
        // Bounding box of the rotated rectangle, in screen pixels.
        val bboxWidth = if (sideways) camHeight else camWidth
        val bboxHeight = if (sideways) camWidth else camHeight
        val scale = max(
            viewWidth.toFloat() / bboxWidth.toFloat(),
            viewHeight.toFloat() / bboxHeight.toFloat(),
        )
        return Cover(
            scale = scale,
            width = camWidth * scale,
            height = camHeight * scale,
            rotation = rotation,
        )
    }
}

package com.realandriod.app.xr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraProjectionTest {

    private val screenW = 2772
    private val screenH = 1272

    @Test
    fun `landscape camera covers the landscape screen`() {
        val fit = CameraProjection.cover(
            camWidth = 1920,
            camHeight = 1080,
            viewWidth = screenW,
            viewHeight = screenH,
            rotationDegrees = 0,
        )!!
        assertTrue(fit.width >= screenW)
        assertTrue(fit.height >= screenH.toFloat() - 0.5f)
    }

    @Test
    fun `rotated camera covers the screen after rotation`() {
        val fit = CameraProjection.cover(
            camWidth = 1920,
            camHeight = 1080,
            viewWidth = screenW,
            viewHeight = screenH,
            rotationDegrees = 90,
        )!!
        assertEquals(90, fit.rotation)
        // After a 90 degree rotation the rectangle's on-screen box is height x width.
        assertTrue(fit.height >= screenW.toFloat() - 0.5f)
        assertTrue(fit.width >= screenH.toFloat() - 0.5f)
    }

    @Test
    fun `invalid dimensions return null instead of NaN`() {
        assertNull(CameraProjection.cover(0, 0, screenW, screenH, 0))
        assertNull(CameraProjection.cover(1920, 1080, 0, 0, 0))
        assertNull(CameraProjection.cover(1920, 1080, screenW, screenH, 45))
    }

    @Test
    fun `negative rotation is normalised`() {
        val fit = CameraProjection.cover(1280, 720, 1920, 1080, -90)!!
        assertEquals(270, fit.rotation)
    }

    @Test
    fun `locked landscape back camera needs only the remaining display rotation`() {
        val displayDegrees = CameraProjection.displayRotationDegrees(1) // Surface.ROTATION_90

        val total = CameraProjection.totalRotationDegrees(
            sensorRotationDegrees = 90,
            displayRotationDegrees = displayDegrees,
            frontFacing = false,
        )
        assertEquals(0, total)

        val remaining = CameraProjection.remainingRotationDegrees(
            displayRotationDegrees = displayDegrees,
            hasCameraTransform = true,
            totalRotationDegrees = total,
        )
        assertEquals(270, remaining)

        // SurfaceTexture already applied +90 (sensor); the quad applies 270 CW => net 0.
        assertEquals(0, (90 + remaining) % 360)
    }

    @Test
    fun `oriented preview size swaps only for 90 and 270 sensors`() {
        assertEquals(1080 to 1920, CameraProjection.orientedSize(1920, 1080, 90))
        assertEquals(1920 to 1080, CameraProjection.orientedSize(1920, 1080, 0))
        assertEquals(1920 to 1080, CameraProjection.orientedSize(1920, 1080, 180))
        assertEquals(1080 to 1920, CameraProjection.orientedSize(1920, 1080, 270))
    }

    @Test
    fun `natural oriented preview covers the locked landscape screen`() {
        val (width, height) = CameraProjection.orientedSize(1920, 1080, 90) // 1080 x 1920
        val fit = CameraProjection.cover(
            camWidth = width,
            camHeight = height,
            viewWidth = screenW,
            viewHeight = screenH,
            rotationDegrees = 270,
        )!!
        // Rotated 270, the on-screen box is height x width.
        assertTrue(fit.height >= screenW.toFloat() - 0.5f)
        assertTrue(fit.width >= screenH.toFloat() - 0.5f)
    }

    @Test
    fun `portrait back camera adds no quad rotation`() {
        val remaining = CameraProjection.remainingRotationDegrees(
            displayRotationDegrees = 0,
            hasCameraTransform = true,
            totalRotationDegrees = CameraProjection.totalRotationDegrees(90, 0, false),
        )
        assertEquals(0, remaining)
    }

    @Test
    fun `pre-rotated buffer applies the full rotation`() {
        assertEquals(
            90,
            CameraProjection.remainingRotationDegrees(
                displayRotationDegrees = 0,
                hasCameraTransform = false,
                totalRotationDegrees = 90,
            ),
        )
    }
}

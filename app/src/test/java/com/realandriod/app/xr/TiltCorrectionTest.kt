package com.realandriod.app.xr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class TiltCorrectionTest {

    /** Rotation about +X by [degrees], the axis a forward head nod uses. */
    private fun pitch(degrees: Float): Quaternion {
        val half = Math.toRadians(degrees.toDouble()).toFloat() / 2f
        return Quaternion(sin(half), 0f, 0f, cos(half))
    }

    @Test
    fun `correction moves the estimated up toward gravity`() {
        val error = 20f
        val rotation = pitch(error)
        val worldUp = Vector3(0f, 1f, 0f)
        val before = rotation * worldUp

        // Accelerometer reports the reaction to gravity, so its magnitude is ~9.81 m/s².
        val corrected = TiltCorrection.apply(rotation, Vector3(0f, 9.81f, 0f), alpha = 1f)
        assertTrue("correction returned null", corrected != null)
        val after = corrected!! * worldUp

        // The wrong sign used to push the estimate twice as far from gravity, so the y component
        // is the failure mode that matters: it must rise toward 1, not fall.
        assertTrue("up.y went down: ${before.y} -> ${after.y}", after.y > before.y)
        assertEquals("up.y", 1f, after.y, 1e-3f)
        assertEquals("up.z", 0f, after.z, 1e-3f)
    }

    @Test
    fun `correction ignores an accelerometer sample that includes real motion`() {
        val rotation = pitch(10f)
        // A 2g sample: the user is walking or moving the hand, not just feeling gravity.
        assertNull(TiltCorrection.apply(rotation, Vector3(0f, 19.62f, 0f), alpha = 1f))
    }

    @Test
    fun `correction ignores non-finite samples`() {
        val rotation = pitch(10f)
        assertNull(TiltCorrection.apply(rotation, Vector3(Float.NaN, 9.81f, 0f), alpha = 1f))
    }

    @Test
    fun `zero alpha leaves the rotation unchanged`() {
        val rotation = pitch(15f)
        val result = TiltCorrection.apply(rotation, Vector3(0f, 9.81f, 0f), alpha = 0f)
        assertTrue("correction returned null", result != null)
        val angle = XrTransforms.angleDegrees(rotation, result!!)
        assertEquals(0f, angle, 1e-3f)
    }
}

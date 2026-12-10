package com.realandriod.app.xr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.cos

class XrTransformsTest {

    private fun yaw(degrees: Float): Quaternion {
        val half = Math.toRadians(degrees.toDouble()).toFloat() / 2f
        return Quaternion(0f, sin(half), 0f, cos(half))
    }

    private fun assertVector(expected: Vector3, actual: Vector3, tolerance: Float = 1e-4f) {
        assertEquals("x", expected.x, actual.x, tolerance)
        assertEquals("y", expected.y, actual.y, tolerance)
        assertEquals("z", expected.z, actual.z, tolerance)
    }

    @Test
    fun `compose then inverse returns the original point`() {
        val a = XrPose(Vector3(1f, 2f, -3f), yaw(35f), isTracking = true)
        val b = XrPose(Vector3(-0.5f, 0.25f, 1.5f), yaw(-80f), isTracking = true)
        val composed = XrTransforms.compose(a, b)
        val roundTrip = XrTransforms.compose(XrTransforms.inverse(composed), composed)
        assertVector(Vector3(0f, 0f, 0f), roundTrip.position)
        assertEquals(0f, XrTransforms.angleDegrees(roundTrip.rotation, Quaternion.identity()), 0.01f)
    }

    @Test
    fun `transform point matches quaternion rotation`() {
        val pose = XrPose(Vector3(2f, -1f, 4f), yaw(90f), isTracking = true)
        val point = Vector3(1f, 0f, 0f)
        val result = XrTransforms.transformPoint(pose, point)
        // 90 degree yaw sends +X to -Z.
        assertVector(Vector3(2f, -1f, 3f), result)
    }

    @Test
    fun `rotation matrix agrees with quaternion vector rotation`() {
        val q = XrTransforms.normalize(
            Quaternion(0.2f, -0.4f, 0.1f, 0.85f),
        )
        val matrix = XrTransforms.rotationMatrix(q)
        val v = Vector3(0.3f, -0.7f, 1.1f)
        val byQuaternion = q * v
        val byMatrix = Vector3(
            matrix[0] * v.x + matrix[4] * v.y + matrix[8] * v.z,
            matrix[1] * v.x + matrix[5] * v.y + matrix[9] * v.z,
            matrix[2] * v.x + matrix[6] * v.y + matrix[10] * v.z,
        )
        assertVector(byQuaternion, byMatrix)
    }

    @Test
    fun `matrix to quaternion round trips`() {
        val q = XrTransforms.normalize(Quaternion(0.1f, 0.5f, -0.2f, 0.83f))
        val restored = XrTransforms.fromRotationMatrix(XrTransforms.rotationMatrix(q))
        assertTrue(XrTransforms.angleDegrees(q, restored) < 0.1f)
    }

    @Test
    fun `slerp endpoints and midpoint`() {
        val a = Quaternion.identity()
        val b = yaw(90f)
        assertEquals(0f, XrTransforms.angleDegrees(a, XrTransforms.slerp(a, b, 0f)), 0.01f)
        assertEquals(90f, XrTransforms.angleDegrees(a, XrTransforms.slerp(a, b, 1f)), 0.05f)
        assertEquals(45f, XrTransforms.angleDegrees(a, XrTransforms.slerp(a, b, 0.5f)), 0.05f)
    }

    @Test
    fun `lookAt points local minus z at the target`() {
        val from = Vector3(0f, 0f, 0f)
        val at = Vector3(0f, 0f, -5f)
        val rotation = XrTransforms.lookAt(from, at)
        val forward = rotation * Vector3(0f, 0f, -1f)
        assertVector(Vector3(0f, 0f, -1f), forward)
    }

    @Test
    fun `yawOnly strips pitch`() {
        val tilted = XrTransforms.normalize(
            yaw(30f) * Quaternion(sin(0.2f), 0f, 0f, cos(0.2f)),
        )
        val flat = XrTransforms.yawOnly(tilted)
        val up = flat * Vector3(0f, 1f, 0f)
        assertEquals(1f, up.y, 1e-3f)
    }

    @Test
    fun `distance is euclidean`() {
        assertEquals(5f, XrTransforms.distance(Vector3(0f, 0f, 0f), Vector3(3f, 4f, 0f)), 1e-5f)
    }

    @Test
    fun `non finite pose is rejected`() {
        val bad = XrPose(Vector3(Float.NaN, 0f, 0f), Quaternion.identity(), isTracking = true)
        assertTrue(!XrTransforms.isFinite(bad))
        assertNotNull(XrTransforms.normalize(Quaternion(0f, 0f, 0f, 0f)))
    }
}

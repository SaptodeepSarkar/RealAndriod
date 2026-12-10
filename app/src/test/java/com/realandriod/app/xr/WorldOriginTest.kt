package com.realandriod.app.xr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class WorldOriginTest {

    private fun yaw(degrees: Float): Quaternion {
        val half = Math.toRadians(degrees.toDouble()).toFloat() / 2f
        return Quaternion(0f, sin(half), 0f, cos(half))
    }

    @Test
    fun `first pose becomes the world origin`() {
        val origin = WorldOrigin()
        val frame = origin.ingest(
            XrPose(Vector3(1f, 2f, 3f), yaw(45f), isTracking = true),
            TrackingSource.ARCORE,
            100L,
        )
        assertEquals(0f, frame.headPose.position.x, 1e-5f)
        assertEquals(0f, frame.headPose.position.y, 1e-5f)
        assertEquals(0f, frame.headPose.position.z, 1e-5f)
        assertEquals(0f, XrTransforms.angleDegrees(frame.headPose.rotation, Quaternion.identity()), 0.01f)
        assertTrue(origin.hasWorldOrigin)
    }

    @Test
    fun `head pose is measured relative to the origin`() {
        val origin = WorldOrigin()
        origin.ingest(XrPose(Vector3(1f, 0f, 0f), yaw(0f), isTracking = true), TrackingSource.ARCORE, 1L)
        val frame = origin.ingest(
            XrPose(Vector3(1f, 0f, -2f), yaw(90f), isTracking = true),
            TrackingSource.ARCORE,
            2L,
        )
        assertEquals(0f, frame.headPose.position.x, 1e-5f)
        assertEquals(-2f, frame.headPose.position.z, 1e-5f)
        assertEquals(90f, XrTransforms.angleDegrees(frame.headPose.rotation, Quaternion.identity()), 0.05f)
    }

    @Test
    fun `recenter resets the head to identity`() {
        val origin = WorldOrigin()
        origin.ingest(XrPose(Vector3(0f, 0f, 0f), yaw(0f), isTracking = true), TrackingSource.ARCORE, 1L)
        origin.ingest(XrPose(Vector3(2f, 1f, -1f), yaw(30f), isTracking = true), TrackingSource.ARCORE, 2L)
        val frame = origin.recenter()
        assertEquals(0f, frame.headPose.position.x, 1e-5f)
        assertEquals(0f, frame.headPose.position.y, 1e-5f)
        assertEquals(0f, frame.headPose.position.z, 1e-5f)
        assertEquals(0f, XrTransforms.angleDegrees(frame.headPose.rotation, Quaternion.identity()), 0.01f)
    }

    @Test
    fun `tracking loss freezes the last pose and keeps the origin`() {
        val origin = WorldOrigin()
        origin.ingest(XrPose(Vector3(0f, 0f, 0f), yaw(0f), isTracking = true), TrackingSource.ARCORE, 1L)
        val moving = origin.ingest(
            XrPose(Vector3(0f, 0f, -1f), yaw(20f), isTracking = true),
            TrackingSource.ARCORE,
            2L,
        )
        val lost = origin.ingest(
            XrPose(Vector3(9f, 9f, 9f), yaw(80f), isTracking = false),
            TrackingSource.ARCORE,
            3L,
        )
        assertFalse(lost.isTracking)
        assertEquals(moving.headPose.position.z, lost.headPose.position.z, 1e-5f)
        assertEquals(
            0f,
            XrTransforms.angleDegrees(moving.headPose.rotation, lost.headPose.rotation),
            1e-5f,
        )
        assertEquals(moving.originPose.position.z, lost.originPose.position.z, 1e-5f)
    }

    @Test
    fun `imu tracks rotation delta but never fakes translation`() {
        val origin = WorldOrigin()
        origin.ingest(
            XrPose(Vector3(0f, 0f, 0f), Quaternion.identity(), isTracking = false),
            TrackingSource.IMU,
            1L,
        )
        val frame = origin.ingest(
            XrPose(Vector3(5f, 5f, 5f), yaw(60f), isTracking = false),
            TrackingSource.IMU,
            2L,
        )
        // Translation is not trusted in IMU mode.
        assertEquals(0f, frame.headPose.position.x, 1e-5f)
        assertEquals(0f, frame.headPose.position.z, 1e-5f)
        assertEquals(60f, XrTransforms.angleDegrees(frame.headPose.rotation, Quaternion.identity()), 0.1f)
        assertFalse(frame.isTracking)
    }

    @Test
    fun `reset forgets the world`() {
        val origin = WorldOrigin()
        origin.ingest(XrPose(Vector3(1f, 1f, 1f), yaw(10f), isTracking = true), TrackingSource.ARCORE, 1L)
        origin.reset()
        assertFalse(origin.hasWorldOrigin)
        assertEquals(TrackingSource.NONE, origin.current.source)
    }
}

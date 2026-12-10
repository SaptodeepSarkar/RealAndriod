package com.realandriod.app.xr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SpatialWindowTest {

    @Before
    fun reset() {
        SpatialWindowManager.reset()
    }

    private fun frontWindow(): SpatialWindow {
        val rotation = SpatialWindowManager.facingOrientation(
            Vector3(0f, 0f, -2f),
            Vector3(0f, 0f, 0f),
        )
        return SpatialWindow(
            id = "w1",
            position = Vector3(0f, 0f, -2f),
            rotation = rotation,
            widthMeters = 1f,
            heightMeters = 1f,
        )
    }

    @Test
    fun `panel faces the viewer`() {
        val window = frontWindow()
        val normal = window.normal()
        // Viewer is at the origin, so the front normal must point toward +Z.
        assertEquals(0f, normal.x, 1e-4f)
        assertEquals(0f, normal.y, 1e-4f)
        assertEquals(1f, normal.z, 1e-4f)
    }

    @Test
    fun `ray hits the centre of a front-facing window`() {
        val window = frontWindow()
        val hit = window.intersect(Vector3(0f, 0f, 0f), Vector3(0f, 0f, -1f))
        assertNotNull(hit)
        assertEquals(0.5f, hit!!.u, 1e-4f)
        assertEquals(0.5f, hit.v, 1e-4f)
        assertEquals(2f, hit.distance, 1e-4f)
    }

    @Test
    fun `ray outside the bounds misses`() {
        val window = frontWindow()
        // Window is 1 m wide at z = -2; x = 2 is more than half a metre off centre.
        assertNull(window.intersect(Vector3(2f, 0f, 0f), Vector3(0f, 0f, -1f)))
    }

    @Test
    fun `back face is not hittable`() {
        val window = frontWindow()
        // From behind the window (z = -4) pointing toward +Z: this is the back face.
        assertNull(window.intersect(Vector3(0f, 0f, -4f), Vector3(0f, 0f, 1f)))
    }

    @Test
    fun `spawnInFront places a world-locked panel facing the user`() {
        val head = XrPose(Vector3(0f, 1.6f, 0f), Quaternion.identity(), isTracking = true)
        val window = SpatialWindowManager.spawnInFront("com.example", "Example", head, distance = 2f)
        assertEquals(1, SpatialWindowManager.size)
        assertEquals("com.example", window.packageName)
        assertEquals(-2f, window.position.z, 1e-4f)
        assertEquals(1.6f, window.position.y, 1e-4f)

        val hit = SpatialWindowManager.hitTest(Vector3(0f, 1.6f, 0f), Vector3(0f, 0f, -1f))
        assertNotNull(hit)
        assertEquals(window.id, hit!!.window.id)
    }

    @Test
    fun `moveBy translates in world space and keeps rotation`() {
        val window = SpatialWindowManager.spawnInFront("pkg", "App", XrPose())
        SpatialWindowManager.moveBy(window.id, Vector3(0.5f, -0.25f, 0.5f))
        val moved = SpatialWindowManager.get(window.id)!!
        assertEquals(window.position.x + 0.5f, moved.position.x, 1e-4f)
        assertEquals(window.position.y - 0.25f, moved.position.y, 1e-4f)
        assertEquals(window.position.z + 0.5f, moved.position.z, 1e-4f)
        assertEquals(
            window.rotation.z,
            moved.rotation.z,
            1e-5f,
        )
    }

    @Test
    fun `resize clamps to physical limits`() {
        val window = SpatialWindowManager.spawnInFront("pkg", "App", XrPose())
        SpatialWindowManager.resize(window.id, 99f, -4f)
        val resized = SpatialWindowManager.get(window.id)!!
        assertEquals(4f, resized.widthMeters, 1e-4f)
        assertEquals(0.25f, resized.heightMeters, 1e-4f)
    }

    @Test
    fun `remove clears focus and the window`() {
        val window = SpatialWindowManager.spawnInFront("pkg", "App", XrPose())
        assertEquals(window.id, SpatialWindowManager.focusedId.value)
        SpatialWindowManager.remove(window.id)
        assertEquals(0, SpatialWindowManager.size)
        assertNull(SpatialWindowManager.focusedId.value)
    }

    @Test
    fun `nearest window wins when rays overlap`() {
        val near = SpatialWindow(
            id = "near",
            position = Vector3(0f, 0f, -1f),
            rotation = SpatialWindowManager.facingOrientation(Vector3(0f, 0f, -1f), Vector3()),
            widthMeters = 1f,
            heightMeters = 1f,
        )
        val far = SpatialWindow(
            id = "far",
            position = Vector3(0f, 0f, -3f),
            rotation = SpatialWindowManager.facingOrientation(Vector3(0f, 0f, -3f), Vector3()),
            widthMeters = 1f,
            heightMeters = 1f,
        )
        SpatialWindowManager.upsert(far)
        SpatialWindowManager.upsert(near)
        val hit = SpatialWindowManager.hitTest(Vector3(), Vector3(0f, 0f, -1f))
        assertEquals("near", hit?.window?.id)
        assertTrue(hit!!.distance < far.position.z.let { -it })
    }
}

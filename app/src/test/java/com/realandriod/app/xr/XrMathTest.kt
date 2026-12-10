package com.realandriod.app.xr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class XrMathTest {

    private val width = 2400
    private val height = 1080

    @Test
    fun `panel rectangle is inside the view and centred on its pose`() {
        val rect = XrMath.panelScreenRect(width, height, 0f, 0f, 1f)
        assertTrue(rect.width > 0f)
        assertTrue(rect.height > 0f)
        assertEquals(width / 2f, (rect.left + rect.right) / 2f, 1f)
        assertEquals(height / 2f, (rect.top + rect.bottom) / 2f, 1f)
    }

    @Test
    fun `screen to uv round trips`() {
        val rect = XrMath.Rect(100f, 50f, 500f, 350f)
        val uv = XrMath.screenToUv(rect, 300f, 200f)
        assertNotNull(uv)
        assertEquals(0.5f, uv!!.first, 0.001f)
        assertEquals(0.5f, uv.second, 0.001f)
    }

    @Test
    fun `screen to uv rejects points outside the panel`() {
        val rect = XrMath.Rect(100f, 50f, 500f, 350f)
        assertNull(XrMath.screenToUv(rect, 10f, 10f))
        assertFalse(rect.contains(500.1f, 200f))
    }

    @Test
    fun `screen delta to world is finite`() {
        val (dx, dy) = XrMath.screenDeltaToWorld(30f, -20f, width, height)
        assertTrue(dx.isFinite())
        assertTrue(dy.isFinite())
        assertTrue(dy > 0f) // Screen-down is world-up.
    }
}

package com.realandriod.app.capture

import com.realandriod.app.diagnostics.DeviceDiagnostics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameStatsTest {
    @Test
    fun `fps counter reports after a full window`() {
        val counter = FpsCounter(windowMs = 1_000L)

        assertNull(counter.onFrame(0L))
        assertNull(counter.onFrame(500L))
        assertEquals(3f, counter.onFrame(1_000L)!!, 0.01f)
        assertNull(counter.onFrame(1_100L))
    }

    @Test
    fun `fps counter resets cleanly`() {
        val counter = FpsCounter(windowMs = 1_000L)
        counter.onFrame(0L)
        counter.onFrame(1_000L)
        counter.reset()

        assertNull(counter.onFrame(2_000L))
        assertEquals(2f, counter.onFrame(3_000L)!!, 0.01f)
    }

    @Test
    fun `black frame tracker counts only samples below threshold`() {
        val tracker = BlackFrameTracker(threshold = 12f)

        assertTrue(tracker.onSample(4f))
        assertFalse(tracker.onSample(40f))
        assertTrue(tracker.onSample(11.9f))
        assertFalse(tracker.onSample(12f))

        assertEquals(4, tracker.samples)
        assertEquals(0.5f, tracker.ratio, 0.001f)
    }

    @Test
    fun `black frame tracker returns zero before any sample`() {
        val tracker = BlackFrameTracker()
        assertEquals(0f, tracker.ratio, 0.0f)
    }

    @Test
    fun `gles version is rendered as major dot minor`() {
        assertEquals("3.2", DeviceDiagnostics.glesVersion(0x00030002))
        assertEquals("2.0", DeviceDiagnostics.glesVersion(0x00020000))
        assertEquals("unknown", DeviceDiagnostics.glesVersion(0))
    }
}

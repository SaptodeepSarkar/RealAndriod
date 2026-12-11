package com.realandriod.app.xr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HandSelectionTest {

    @Test
    fun `left label is the left hand and right label is not`() {
        assertTrue(HandSelection.isLeft(listOf("Left"), 0))
        assertFalse(HandSelection.isLeft(listOf("Right"), 0))
    }

    @Test
    fun `right hand is chosen by label regardless of array order`() {
        assertEquals(1, HandSelection.rightHandIndex(listOf("Left", "Right")))
        assertEquals(0, HandSelection.rightHandIndex(listOf("Right", "Left")))
    }

    @Test
    fun `only a left hand means no pointer`() {
        assertNull(HandSelection.rightHandIndex(listOf("Left")))
    }

    @Test
    fun `missing labels fall back to the first hand`() {
        assertEquals(0, HandSelection.rightHandIndex(listOf("", "")))
        assertEquals(0, HandSelection.rightHandIndex(emptyList()))
    }

    @Test
    fun `a blank label next to a left hand does not become a pointer`() {
        assertNull(HandSelection.rightHandIndex(listOf("Left", "")))
    }
}

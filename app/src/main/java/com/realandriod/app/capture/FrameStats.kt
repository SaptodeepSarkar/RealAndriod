package com.realandriod.app.capture

/**
 * Pure frame counters so they can be unit-tested without Android graphics.
 */
class FpsCounter(private val windowMs: Long = 1_000L) {
    private var windowStartMs: Long = -1L
    private var framesInWindow: Int = 0

    fun onFrame(nowMs: Long): Float? {
        if (windowStartMs < 0L) {
            windowStartMs = nowMs
            framesInWindow = 1
            return null
        }

        framesInWindow++
        val elapsed = nowMs - windowStartMs
        if (elapsed < windowMs) return null

        val fps = framesInWindow * 1_000f / elapsed
        windowStartMs = nowMs
        framesInWindow = 0
        return fps
    }

    fun reset() {
        windowStartMs = -1L
        framesInWindow = 0
    }
}

class BlackFrameTracker(private val threshold: Float = 12f) {
    var samples: Int = 0
        private set
    private var blackSamples: Int = 0

    val ratio: Float
        get() = if (samples == 0) 0f else blackSamples.toFloat() / samples

    fun onSample(luma: Float): Boolean {
        samples++
        val isBlack = luma < threshold
        if (isBlack) blackSamples++
        return isBlack
    }

    fun reset() {
        samples = 0
        blackSamples = 0
    }
}

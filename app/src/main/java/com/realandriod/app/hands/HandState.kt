package com.realandriod.app.hands

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A single normalized landmark from MediaPipe (x/y in the 0..1 image space). */
data class HandPoint(val x: Float, val y: Float)

/**
 * One detection result. [hands] holds up to two hands, each with the 21 MediaPipe landmarks.
 * [handedness] is "Left" or "Right" per hand (same order as [hands]). [imageWidth]/[imageHeight]
 * describe the frame the landmarks are normalized against. [rotationDegrees] is the CameraX sensor
 * rotation.
 */
data class HandDetectionFrame(
    val hands: List<List<HandPoint>>,
    val handedness: List<String>,
    val timestampMs: Long,
    val inferenceMs: Double,
    val imageWidth: Int,
    val imageHeight: Int,
    val rotationDegrees: Int = 0,
)

object HandState {
    private val _frame = MutableStateFlow<HandDetectionFrame?>(null)
    val frame: StateFlow<HandDetectionFrame?> = _frame.asStateFlow()

    private val _fps = MutableStateFlow(0f)
    val fps: StateFlow<Float> = _fps.asStateFlow()

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    fun publishFrame(value: HandDetectionFrame) {
        _frame.value = value
    }

    fun setFps(value: Float) {
        _fps.value = value
    }

    fun setRunning(value: Boolean) {
        _running.value = value
    }

    fun setError(value: String?) {
        _error.value = value
    }

    /** Drop every frame/statistic so a new XR session starts from a clean slate. */
    fun reset() {
        _frame.value = null
        _fps.value = 0f
        _running.value = false
        _error.value = null
    }
}

package com.realandriod.app.capture

import android.graphics.Bitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class CaptureFrame(
    val bitmap: Bitmap,
    val timestampMs: Long,
    val averageLuma: Float,
    val isBlack: Boolean,
)

object CaptureState {
    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running

    private val _frame = MutableStateFlow<CaptureFrame?>(null)
    val frame: StateFlow<CaptureFrame?> = _frame

    private val _fps = MutableStateFlow(0f)
    val fps: StateFlow<Float> = _fps

    private val _blackRatio = MutableStateFlow(0f)
    val blackRatio: StateFlow<Float> = _blackRatio

    private val _blackSamples = MutableStateFlow(0)
    val blackSamples: StateFlow<Int> = _blackSamples

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    internal fun setRunning(value: Boolean) {
        _running.value = value
    }

    internal fun setFrame(value: CaptureFrame) {
        _frame.value = value
    }

    internal fun setFps(value: Float) {
        _fps.value = value
    }

    internal fun setBlackStats(ratio: Float, samples: Int) {
        _blackRatio.value = ratio
        _blackSamples.value = samples
    }

    internal fun setError(value: String?) {
        _error.value = value
    }

    internal fun reset() {
        _running.value = false
        _fps.value = 0f
        _blackRatio.value = 0f
        _blackSamples.value = 0
        _error.value = null
        _frame.value = null
    }
}

package com.realandriod.app.xr

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Live hand-pointer state published by the interaction loop for the HUD. */
data class PointerState(
    val visible: Boolean = false,
    val pinching: Boolean = false,
    val dragging: Boolean = false,
    val handCount: Int = 0,
    /** True while the palm launcher is visible. */
    val leftPalmVisible: Boolean = false,
)

/**
 * Small pieces of UI-facing state that are not part of the spatial scene. Windows live in
 * [SpatialWindowManager], the launcher in [LauncherState], tracking in [SpatialWorld].
 */
object XrState {
    private val _pointer = MutableStateFlow(PointerState())
    val pointer: StateFlow<PointerState> = _pointer.asStateFlow()

    private val _status = MutableStateFlow("Starting…")
    val status: StateFlow<String> = _status.asStateFlow()

    /**
     * Stable explanation of why tracking is not 6DoF, or null while ARCore is healthy. Set once
     * when the renderer falls back; never toggled per frame, so the HUD cannot oscillate.
     */
    private val _trackingNote = MutableStateFlow<String?>(null)
    val trackingNote: StateFlow<String?> = _trackingNote.asStateFlow()

    fun setPointer(value: PointerState) {
        _pointer.value = value
    }

    fun setStatus(value: String) {
        _status.value = value
    }

    fun setTrackingNote(value: String?) {
        _trackingNote.value = value
    }

    fun reset() {
        _pointer.value = PointerState()
        _status.value = "Starting…"
        _trackingNote.value = null
    }
}

package com.realandriod.app.xr

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.max

/**
 * Owns every floating window and its world-space pose.
 *
 * The manager is deliberately free of Android rendering concerns: it stores transforms, answers
 * ray hit tests, and exposes a [StateFlow] the GL thread reads each frame. It is thread-safe
 * because Compose (main thread) mutates it while the renderer (GL thread) reads it.
 *
 * This is the RealAndriod counterpart of Pocket XR's spatial window list. Pocket XR stores windows
 * in spherical coordinates because its layout is user-relative; RealAndriod stores Cartesian
 * SE(3) poses because windows must stay fixed in the room while the user walks around.
 */
object SpatialWindowManager {

    /** Default window size in metres (16:9). */
    const val DEFAULT_WIDTH_METERS = 1.6f
    const val DEFAULT_HEIGHT_METERS = 0.9f

    /** Default spawn distance in metres. */
    const val DEFAULT_DISTANCE_METERS = 2.0f

    private val lock = Any()

    private val _windows = MutableStateFlow<List<SpatialWindow>>(emptyList())
    /** All live windows, ordered back-to-front by their owning code. */
    val windows: StateFlow<List<SpatialWindow>> = _windows.asStateFlow()

    private val _focusedId = MutableStateFlow<String?>(null)
    val focusedId: StateFlow<String?> = _focusedId.asStateFlow()

    private var idSeed = 0

    /** Adds a new window, or replaces the window with the same id. */
    fun upsert(window: SpatialWindow) {
        synchronized(lock) {
            val current = _windows.value
            val index = current.indexOfFirst { it.id == window.id }
            _windows.value = if (index >= 0) {
                current.toMutableList().also { it[index] = window }
            } else {
                current + window
            }
        }
    }

    /** Removes the window with [id], clearing focus if it was focused. */
    fun remove(id: String) {
        synchronized(lock) {
            _windows.value = _windows.value.filterNot { it.id == id }
            if (_focusedId.value == id) _focusedId.value = _windows.value.lastOrNull()?.id
        }
    }

    fun get(id: String): SpatialWindow? = _windows.value.firstOrNull { it.id == id }

    /** Moves a window by a world-space delta. */
    fun moveBy(id: String, delta: Vector3) {
        synchronized(lock) {
            _windows.value = _windows.value.map { window ->
                if (window.id == id) window.copy(position = window.position + delta) else window
            }
        }
    }

    /** Replaces a window's full pose. */
    fun setPose(id: String, position: Vector3, rotation: Quaternion) {
        synchronized(lock) {
            _windows.value = _windows.value.map { window ->
                if (window.id == id) {
                    window.copy(position = position, rotation = XrTransforms.normalize(rotation))
                } else {
                    window
                }
            }
        }
    }

    /** Resizes a window, clamped to a sane physical range. */
    fun resize(id: String, widthMeters: Float, heightMeters: Float) {
        val safeWidth = widthMeters.coerceIn(0.4f, 4.0f)
        val safeHeight = heightMeters.coerceIn(0.25f, 2.5f)
        synchronized(lock) {
            _windows.value = _windows.value.map { window ->
                if (window.id == id) {
                    window.copy(widthMeters = safeWidth, heightMeters = safeHeight)
                } else {
                    window
                }
            }
        }
    }

    fun focus(id: String?) {
        _focusedId.value = id
    }

    fun reset() {
        synchronized(lock) {
            _windows.value = emptyList()
            _focusedId.value = null
        }
    }

    /** Restores a persisted set of windows without creating duplicate ids. */
    fun restore(windows: List<SpatialWindow>) {
        synchronized(lock) {
            val seen = mutableSetOf<String>()
            _windows.value = windows.filter { seen.add(it.id) }
            _focusedId.value = _windows.value.lastOrNull()?.id
        }
    }

    /**
     * Spawns a window in front of the user, facing them.
     *
     * The forward direction is taken from the head rotation's -Z axis, so the window appears where
     * the user is looking and keeps that fixed world pose thereafter.
     */
    fun spawnInFront(
        packageName: String?,
        label: String,
        headPose: XrPose,
        distance: Float = DEFAULT_DISTANCE_METERS,
        lateralOffset: Float = 0f,
        verticalOffset: Float = 0f,
    ): SpatialWindow {
        val forward = headPose.rotation * Vector3(0f, 0f, -1f)
        val right = headPose.rotation * Vector3(1f, 0f, 0f)
        val up = headPose.rotation * Vector3(0f, 1f, 0f)
        val position = headPose.position +
            forward * distance +
            right * lateralOffset +
            up * verticalOffset
        val rotation = facingOrientation(position, headPose.position)
        val id = nextId(packageName)
        val window = SpatialWindow(
            id = id,
            packageName = packageName,
            label = label,
            position = position,
            rotation = rotation,
            widthMeters = DEFAULT_WIDTH_METERS,
            heightMeters = DEFAULT_HEIGHT_METERS,
        )
        synchronized(lock) {
            _windows.value = _windows.value + window
            _focusedId.value = id
        }
        return window
    }

    /** The orientation that makes a panel at [panel] face the viewer at [viewer]. */
    fun facingOrientation(panel: Vector3, viewer: Vector3): Quaternion {
        // A panel's visible face is local +Z. lookAt points local -Z at its target, so target the
        // point opposite the viewer: then local +Z points at the viewer.
        return XrTransforms.normalize(XrTransforms.lookAt(panel, panel + (panel - viewer)))
    }

    /**
     * Returns the nearest window hit by a world-space ray, or null. Only front faces count, so a
     * window behind the user is never picked.
     */
    fun hitTest(rayOrigin: Vector3, rayDirection: Vector3): SurfaceHit? {
        val direction = rayDirection
        val lengthSq = direction.x * direction.x + direction.y * direction.y + direction.z * direction.z
        if (!lengthSq.isFinite() || lengthSq < 1e-8f) return null
        val length = kotlin.math.sqrt(lengthSq)
        val unit = Vector3(direction.x / length, direction.y / length, direction.z / length)
        return _windows.value
            .mapNotNull { it.intersect(rayOrigin, unit) }
            .minByOrNull { it.distance }
    }

    /** Number of windows currently in the world. */
    val size: Int get() = _windows.value.size

    private fun nextId(packageName: String?): String {
        val stamp = System.nanoTime().toString(36).takeLast(5)
        idSeed = (idSeed + 1) and 0xFFFF
        val base = packageName?.substringAfterLast('.')?.take(12)?.ifBlank { "window" } ?: "window"
        return "$base-$stamp-$idSeed"
    }

    /** Clamps a window's physical size to a sensible minimum for the given distance. */
    fun clampForDistance(distance: Float): Float = max(distance, 0.4f)
}

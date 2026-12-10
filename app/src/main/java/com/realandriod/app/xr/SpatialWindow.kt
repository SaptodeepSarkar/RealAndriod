package com.realandriod.app.xr

/**
 * A single independently positioned window in world space.
 *
 * The pose is a real SE(3) transform: [position] is the window's centre in world space and
 * [rotation] is its orientation. The renderer builds the model matrix as
 * `T(position) * R(rotation) * S(width, height, 1)`. Nothing here is expressed in screen pixels,
 * so a window stays put while the head (and the user) moves.
 */
data class SpatialWindow(
    val id: String,
    val packageName: String? = null,
    val label: String = "",
    val position: Vector3 = Vector3(0f, 0f, -2f),
    val rotation: Quaternion = Quaternion.identity(),
    /** Physical width and height of the quad in metres. */
    val widthMeters: Float = 1.6f,
    val heightMeters: Float = 0.9f,
    /** World-space pose of the headless app surface is not stored; only the quad is. */
    val pinned: Boolean = true,
) {
    /** Unit normal (local +Z) in world space. */
    fun normal(): Vector3 = rotation * Vector3(0f, 0f, 1f)

    /** Unit right (local +X) in world space. */
    fun right(): Vector3 = rotation * Vector3(1f, 0f, 0f)

    /** Unit up (local +Y) in world space. */
    fun up(): Vector3 = rotation * Vector3(0f, 1f, 0f)

    /** The window's pose as an [XrPose] so shared transform helpers can be reused. */
    fun pose(): XrPose = XrPose(position = position, rotation = rotation, isTracking = true)

    /**
     * Intersects a world-space ray with this window's plane and returns local surface coordinates
     * in the range 0..1 (origin top-left), or null when the ray misses the window.
     */
    fun intersect(rayOrigin: Vector3, rayDirection: Vector3): SurfaceHit? {
        val normal = normal()
        val denominator = dot(rayDirection, normal)
        if (denominator > -1e-5f) return null // only hit the front face
        val offset = position - rayOrigin
        val distance = dot(offset, normal) / denominator
        if (distance <= 0f) return null
        val world = rayOrigin + rayDirection * distance
        val local = XrTransforms.inverse(pose()).let { XrTransforms.transformPoint(it, world) }
        if (kotlin.math.abs(local.x) > widthMeters / 2f) return null
        if (kotlin.math.abs(local.y) > heightMeters / 2f) return null
        val u = (local.x / widthMeters) + 0.5f
        val v = 0.5f - (local.y / heightMeters)
        return SurfaceHit(this, u.coerceIn(0f, 1f), v.coerceIn(0f, 1f), distance, world)
    }
}

/** The result of a ray hitting a window's surface. */
data class SurfaceHit(
    val window: SpatialWindow,
    val u: Float,
    val v: Float,
    val distance: Float,
    val worldPoint: Vector3,
)

private fun dot(a: Vector3, b: Vector3): Float = a.x * b.x + a.y * b.y + a.z * b.z

package com.realandriod.app.xr

import kotlin.math.abs

/**
 * Pure handedness selection, kept out of the Android-bound interaction code so it can be tested.
 *
 * MediaPipe's labels are the subject's own hands (a horizontally mirrored image would invert them,
 * but the back camera is not mirrored), so they are used as-is.
 */
object HandSelection {

    /** True when the hand at [index] is the user's left hand. */
    fun isLeft(handedness: List<String>, index: Int): Boolean =
        handedness.getOrNull(index) == "Left"

    /**
     * Index of the right (pointer) hand, or null when only the left hand is visible.
     *
     * The right hand is picked by label, not by array order. When the model returns no labels at
     * all, fall back to index 0 so pointing still works on older/empty classifications.
     */
    fun rightHandIndex(handedness: List<String>): Int? {
        val labelled = handedness.indexOfFirst { it == "Right" }
        if (labelled >= 0) return labelled
        val hasAnyLabel = handedness.any { it.isNotBlank() }
        return if (hasAnyLabel) null else 0
    }
}

/**
 * The gravity-based tilt correction for the IMU fallback, isolated so the quaternion order can be
 * unit tested.
 */
object TiltCorrection {

    /** Accelerometer samples this far from 1g are treated as motion and ignored for tilt. */
    const val ACCEL_GRAVITY_TOLERANCE = 1.5f

    private const val GRAVITY = 9.81f

    /**
     * Returns [rotation] nudged toward the orientation implied by [accel], or null when the sample
     * is unusable. [accel] is the raw accelerometer vector (the reaction to gravity, so "up" in
     * the body frame). [alpha] is the blend weight.
     *
     * The correction maps estimated-up to measured-up in the body frame, so it must be applied as
     * the inverse on the right: `q * R^-1`. Applying `q * R` rotates away from gravity by twice the
     * error and makes the world sway.
     */
    fun apply(rotation: Quaternion, accel: Vector3, alpha: Float): Quaternion? {
        val length = accel.length()
        if (!length.isFinite() || abs(length - GRAVITY) > ACCEL_GRAVITY_TOLERANCE) return null
        val measuredUpBody = Vector3(accel.x / length, accel.y / length, accel.z / length)
        val estimatedUpBody = rotation.conjugate() * Vector3(0f, 1f, 0f)
        val correction = rotationFromTo(estimatedUpBody, measuredUpBody) ?: return null
        val corrected = XrTransforms.normalize(rotation * correction.conjugate())
        return XrTransforms.slerp(rotation, corrected, alpha)
    }

    /** Shortest-arc quaternion rotating [from] to [to]; null when either vector is degenerate. */
    internal fun rotationFromTo(from: Vector3, to: Vector3): Quaternion? {
        val a = normalizeOrNull(from) ?: return null
        val b = normalizeOrNull(to) ?: return null
        val dot = (a.x * b.x + a.y * b.y + a.z * b.z).coerceIn(-1f, 1f)
        if (dot > 0.999999f) return Quaternion.identity()
        if (dot < -0.999999f) {
            // Antiparallel: any perpendicular axis gives a 180 degree rotation.
            val axis = if (abs(a.x) < 0.9f) Vector3(1f, 0f, 0f) else Vector3(0f, 1f, 0f)
            val perp = normalizeOrNull(
                Vector3(
                    a.y * axis.z - a.z * axis.y,
                    a.z * axis.x - a.x * axis.z,
                    a.x * axis.y - a.y * axis.x,
                ),
            ) ?: return null
            return Quaternion(perp.x, perp.y, perp.z, 0f)
        }
        val cross = Vector3(
            a.y * b.z - a.z * b.y,
            a.z * b.x - a.x * b.z,
            a.x * b.y - a.y * b.x,
        )
        val s = kotlin.math.sqrt((1f + dot) * 2f)
        return XrTransforms.normalize(
            Quaternion(cross.x / s, cross.y / s, cross.z / s, s * 0.5f),
        )
    }

    private fun normalizeOrNull(v: Vector3): Vector3? {
        val length = v.length()
        if (!length.isFinite() || length < 1e-6f) return null
        return Vector3(v.x / length, v.y / length, v.z / length)
    }
}

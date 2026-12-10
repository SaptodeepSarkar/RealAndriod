package com.realandriod.app.xr

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure Kotlin rigid-body math for the XR scene.
 *
 * Conventions, fixed for the whole app:
 * - Right-handed, +X right, +Y up, -Z forward (OpenGL camera convention).
 * - Quaternions are Hamilton, stored (x, y, z, w), rotating a vector as `q * v * q^-1`.
 * - A pose is a translation followed by a rotation: `p = T(position) * R(rotation)`.
 * - `compose(a, b)` is matrix multiplication `A * B`, so `b` is applied first.
 * - Matrices are column-major 4x4, matching [android.opengl.Matrix] and GLSL uniforms.
 *
 * This object has no Android dependencies and is fully unit tested.
 */
object XrTransforms {

    /** The identity pose: zero translation, zero rotation. */
    val IDENTITY: XrPose = XrPose(Vector3(0f, 0f, 0f), Quaternion(0f, 0f, 0f, 1f))

    /** Composes two poses: `compose(a, b) == a.matrix * b.matrix` (b applied first). */
    fun compose(a: XrPose, b: XrPose): XrPose = XrPose(
        position = a.position + (a.rotation * b.position),
        rotation = normalize(a.rotation * b.rotation),
        timestampNs = maxOf(a.timestampNs, b.timestampNs),
        isTracking = a.isTracking && b.isTracking,
    )

    /** Returns the inverse of [p], such that `compose(p, inverse(p)) == IDENTITY`. */
    fun inverse(p: XrPose): XrPose {
        val conjugate = p.rotation.conjugate()
        val rotated = conjugate * p.position
        return XrPose(
            position = Vector3(-rotated.x, -rotated.y, -rotated.z),
            rotation = conjugate,
            timestampNs = p.timestampNs,
            isTracking = p.isTracking,
        )
    }

    /** Applies [p] to a point: `p.position + p.rotation * v`. */
    fun transformPoint(p: XrPose, v: Vector3): Vector3 = p.position + (p.rotation * v)

    /** Normalizes [q], falling back to identity for a degenerate quaternion. */
    fun normalize(q: Quaternion): Quaternion {
        val magnitude = sqrt(q.x * q.x + q.y * q.y + q.z * q.z + q.w * q.w)
        if (!magnitude.isFinite() || magnitude < 1e-6f) return Quaternion(0f, 0f, 0f, 1f)
        return Quaternion(q.x / magnitude, q.y / magnitude, q.z / magnitude, q.w / magnitude)
    }

    /** Shortest-path spherical interpolation between two rotations. */
    fun slerp(a: Quaternion, b: Quaternion, t: Float): Quaternion {
        val clamped = t.coerceIn(0f, 1f)
        var target = b
        var cosine = a.x * b.x + a.y * b.y + a.z * b.z + a.w * b.w
        if (cosine < 0f) {
            cosine = -cosine
            target = Quaternion(-b.x, -b.y, -b.z, -b.w)
        }
        if (cosine > 0.9995f) {
            return normalize(
                Quaternion(
                    a.x + clamped * (target.x - a.x),
                    a.y + clamped * (target.y - a.y),
                    a.z + clamped * (target.z - a.z),
                    a.w + clamped * (target.w - a.w),
                ),
            )
        }
        val angle = acos(cosine.coerceIn(-1f, 1f))
        val sinAngle = sin(angle)
        if (abs(sinAngle) < 1e-6f) return normalize(a)
        val scaleA = sin((1f - clamped) * angle) / sinAngle
        val scaleB = sin(clamped * angle) / sinAngle
        return normalize(
            Quaternion(
                scaleA * a.x + scaleB * target.x,
                scaleA * a.y + scaleB * target.y,
                scaleA * a.z + scaleB * target.z,
                scaleA * a.w + scaleB * target.w,
            ),
        )
    }

    /**
     * Builds a rotation whose -Z axis points from [from] toward [at], with +Y kept as close to
     * [up] as possible. Used to place a freshly spawned window facing the user.
     */
    fun lookAt(
        from: Vector3,
        at: Vector3,
        up: Vector3 = Vector3(0f, 1f, 0f),
    ): Quaternion {
        val forward = unitOrNull(at - from) ?: return Quaternion(0f, 0f, 0f, 1f)
        var right = cross(forward, up)
        if (right.length() < 1e-5f) {
            // Looking straight up or down: pick any stable perpendicular axis.
            right = cross(forward, Vector3(1f, 0f, 0f))
            if (right.length() < 1e-5f) right = cross(forward, Vector3(0f, 0f, 1f))
        }
        right = unitOrNull(right) ?: return Quaternion(0f, 0f, 0f, 1f)
        val trueUp = cross(right, forward)
        // Basis columns: X = right, Y = trueUp, Z = -forward (camera looks down -Z).
        val m = floatArrayOf(
            right.x, right.y, right.z, 0f,
            trueUp.x, trueUp.y, trueUp.z, 0f,
            -forward.x, -forward.y, -forward.z, 0f,
            0f, 0f, 0f, 1f,
        )
        return fromRotationMatrix(m)
    }

    /** Drops pitch and roll, keeping only the heading around +Y. */
    fun yawOnly(q: Quaternion): Quaternion {
        val forward = normalize(q) * Vector3(0f, 0f, -1f)
        val yaw = atan2(-forward.x, -forward.z)
        return Quaternion(0f, sin(yaw / 2f), 0f, cos(yaw / 2f))
    }

    /** Writes the 4x4 column-major matrix for [p] into [out] and returns it. */
    fun toMatrix(p: XrPose, out: FloatArray = FloatArray(16)): FloatArray {
        rotationMatrix(p.rotation, out)
        out[12] = p.position.x
        out[13] = p.position.y
        out[14] = p.position.z
        out[15] = 1f
        return out
    }

    /** Writes the 4x4 column-major rotation matrix for [q] into [out] and returns it. */
    fun rotationMatrix(q: Quaternion, out: FloatArray = FloatArray(16)): FloatArray {
        val n = normalize(q)
        val x = n.x
        val y = n.y
        val z = n.z
        val w = n.w
        val xx = x * x
        val yy = y * y
        val zz = z * z
        val xy = x * y
        val xz = x * z
        val xw = x * w
        val yz = y * z
        val yw = y * w
        val zw = z * w

        out[0] = 1f - 2f * (yy + zz)
        out[1] = 2f * (xy + zw)
        out[2] = 2f * (xz - yw)
        out[3] = 0f
        out[4] = 2f * (xy - zw)
        out[5] = 1f - 2f * (xx + zz)
        out[6] = 2f * (yz + xw)
        out[7] = 0f
        out[8] = 2f * (xz + yw)
        out[9] = 2f * (yz - xw)
        out[10] = 1f - 2f * (xx + yy)
        out[11] = 0f
        out[12] = 0f
        out[13] = 0f
        out[14] = 0f
        out[15] = 1f
        return out
    }

    /** Converts a column-major rotation matrix into a normalized quaternion. */
    fun fromRotationMatrix(m: FloatArray): Quaternion {
        val m00 = m[0]
        val m10 = m[1]
        val m20 = m[2]
        val m01 = m[4]
        val m11 = m[5]
        val m21 = m[6]
        val m02 = m[8]
        val m12 = m[9]
        val m22 = m[10]
        val trace = m00 + m11 + m22
        val q = when {
            trace > 0f -> {
                val s = sqrt(trace + 1f) * 2f
                Quaternion((m21 - m12) / s, (m02 - m20) / s, (m10 - m01) / s, 0.25f * s)
            }
            m00 > m11 && m00 > m22 -> {
                val s = sqrt(1f + m00 - m11 - m22) * 2f
                Quaternion(0.25f * s, (m01 + m10) / s, (m02 + m20) / s, (m21 - m12) / s)
            }
            m11 > m22 -> {
                val s = sqrt(1f + m11 - m00 - m22) * 2f
                Quaternion((m01 + m10) / s, 0.25f * s, (m12 + m21) / s, (m02 - m20) / s)
            }
            else -> {
                val s = sqrt(1f + m22 - m00 - m11) * 2f
                Quaternion((m02 + m20) / s, (m12 + m21) / s, 0.25f * s, (m10 - m01) / s)
            }
        }
        return normalize(q)
    }

    /** Angle in degrees between two rotations, in the range 0..180. */
    fun angleDegrees(a: Quaternion, b: Quaternion): Float {
        val dot = abs(a.x * b.x + a.y * b.y + a.z * b.z + a.w * b.w).coerceIn(-1f, 1f)
        return Math.toDegrees(2.0 * acos(dot)).toFloat()
    }

    /** True when every component of [p] is finite. */
    fun isFinite(p: XrPose): Boolean =
        p.position.x.isFinite() && p.position.y.isFinite() && p.position.z.isFinite() &&
            p.rotation.x.isFinite() && p.rotation.y.isFinite() && p.rotation.z.isFinite() &&
            p.rotation.w.isFinite()

    /** Euclidean distance between two points. */
    fun distance(a: Vector3, b: Vector3): Float = (a - b).length()

    private fun cross(a: Vector3, b: Vector3): Vector3 = Vector3(
        a.y * b.z - a.z * b.y,
        a.z * b.x - a.x * b.z,
        a.x * b.y - a.y * b.x,
    )

    private fun unitOrNull(v: Vector3): Vector3? {
        val length = v.length()
        if (!length.isFinite() || length < 1e-6f) return null
        return Vector3(v.x / length, v.y / length, v.z / length)
    }
}

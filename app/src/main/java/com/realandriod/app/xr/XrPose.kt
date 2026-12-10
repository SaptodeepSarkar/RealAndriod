package com.realandriod.app.xr

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/** A 3D vector used for positions in XR space. */
@Parcelize
data class Vector3(
    val x: Float = 0f,
    val y: Float = 0f,
    val z: Float = 0f,
) : Parcelable {

    /** Component-wise addition. */
    operator fun plus(other: Vector3): Vector3 = Vector3(x + other.x, y + other.y, z + other.z)

    /** Component-wise subtraction. */
    operator fun minus(other: Vector3): Vector3 = Vector3(x - other.x, y - other.y, z - other.z)

    /** Negates all components. */
    operator fun unaryMinus(): Vector3 = Vector3(-x, -y, -z)

    /** Scales all components by [scalar]. */
    operator fun times(scalar: Float): Vector3 = Vector3(x * scalar, y * scalar, z * scalar)

    /** Divides all components by [scalar]. */
    operator fun div(scalar: Float): Vector3 = Vector3(x / scalar, y / scalar, z / scalar)

    companion object {
        /** The zero vector (0, 0, 0). */
        fun origin(): Vector3 = Vector3(0f, 0f, 0f)
    }
}

/** A rotation represented as a quaternion (x, y, z, w). */
@Parcelize
data class Quaternion(
    val x: Float = 0f,
    val y: Float = 0f,
    val z: Float = 0f,
    val w: Float = 1f,
) : Parcelable {

    /** The conjugate quaternion (-x, -y, -z, w). */
    fun conjugate(): Quaternion = Quaternion(-x, -y, -z, w)

    /** Hamilton product of this quaternion with another. */
    operator fun times(other: Quaternion): Quaternion =
        Quaternion(
            w * other.x + x * other.w + y * other.z - z * other.y,
            w * other.y - x * other.z + y * other.w + z * other.x,
            w * other.z + x * other.y - y * other.x + z * other.w,
            w * other.w - x * other.x - y * other.y - z * other.z,
        )

    /** Rotates a vector by this quaternion: q * v * q^(-1). */
    operator fun times(v: Vector3): Vector3 {
        val pure = Quaternion(v.x, v.y, v.z, 0f)
        val rotated = this * pure * this.conjugate()
        return Vector3(rotated.x, rotated.y, rotated.z)
    }

    companion object {
        /** The identity quaternion (0, 0, 0, 1). */
        fun identity(): Quaternion = Quaternion(0f, 0f, 0f, 1f)

        /** Builds a quaternion from roll (X), pitch (Y), yaw (Yaw) Euler angles in radians. */
        fun quaternionFromEuler(roll: Float, pitch: Float, yaw: Float): Quaternion {
            val cr = kotlin.math.cos(roll / 2f)
            val sr = kotlin.math.sin(roll / 2f)
            val cp = kotlin.math.cos(pitch / 2f)
            val sp = kotlin.math.sin(pitch / 2f)
            val cy = kotlin.math.cos(yaw / 2f)
            val sy = kotlin.math.sin(yaw / 2f)
            return Quaternion(
                sr * cp * cy - cr * sp * sy,
                cr * sp * cy + sr * cp * sy,
                cr * cp * sy - sr * sp * cy,
                cr * cp * cy + sr * sp * sy,
            )
        }
    }
}

/** Returns the Euclidean length (magnitude) of this vector. */
fun Vector3.length(): Float = kotlin.math.sqrt(x * x + y * y + z * z)

/** A 6DOF pose: position, rotation, and tracking state at a point in time. */
@Parcelize
data class XrPose(
    val position: Vector3 = Vector3(),
    val rotation: Quaternion = Quaternion(),
    val timestampNs: Long = 0L,
    val isTracking: Boolean = false,
) : Parcelable

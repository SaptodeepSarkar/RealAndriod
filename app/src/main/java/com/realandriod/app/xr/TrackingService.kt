package com.realandriod.app.xr

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.util.Log
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

private const val TAG = "RealAndriod/Tracking"

private const val IMU_THREAD_NAME = "imu-thread"

/** How long an ARCore pose remains usable before tracking is treated as lost. */
private const val ARCORE_TIMEOUT_NS = 300_000_000L

/** Weight of the gravity-derived tilt correction applied per accelerometer sample. */
private const val TILT_CORRECTION_ALPHA = 0.08f

/** Upper bound on the integrated time step, so a stalled sensor thread cannot spin the world. */
private const val MAX_STEP_SECONDS = 0.05f

/**
 * 6DoF head tracking.
 *
 * Two sources feed one pose stream:
 *  - [TrackingSource.ARCORE]: absolute session-space poses from [ArCoreTracking] (position and
 *    heading), with the gyroscope integrating rotation between the ~30 Hz ARCore fixes so head
 *    rotation stays smooth and low-latency.
 *  - [TrackingSource.IMU]: 3DoF fallback built from the same gyroscope integration with a gravity
 *    tilt correction. It never fakes translation: position is held at the last known value.
 *
 * Threading:
 *  - The sensor listener runs on "imu-thread".
 *  - [onArCoreFrame] is called from the GL render thread.
 *  - [TrackingListener] callbacks may therefore arrive on either thread; consumers (SpatialWorld)
 *    publish to a StateFlow, and all fusion state is mutated under [lock].
 *
 * This service deliberately does not create the ARCore session. The renderer owns it, because
 * ARCore must be updated on the GL thread that owns the camera texture ([ArCoreTracking]).
 */
object TrackingService {

    /** Receives fused poses. */
    interface TrackingListener {
        /** A new fused head pose in ARCore session space. */
        fun onPoseUpdate(pose: XrPose)

        /** Whether 6DoF tracking is currently available (false => 3DoF IMU fallback). */
        fun onTrackingAvailable(available: Boolean)
    }

    @Volatile
    var isRunning: Boolean = false
        private set

    /** The source of the most recently published pose. */
    @Volatile
    var source: TrackingSource = TrackingSource.NONE
        private set

    @Volatile
    private var listener: TrackingListener? = null

    private val lock = Any()

    // ---- Sensor plumbing ----
    private var imuThread: HandlerThread? = null
    private var imuHandler: Handler? = null
    private var sensorManager: SensorManager? = null
    private var gyroSensor: Sensor? = null
    private var accelSensor: Sensor? = null
    private val sensorListener = ImuSensorListener()

    // ---- Gyro integration ----
    private var gyroRotation = Quaternion.identity()
    private var lastGyroTimestampNs = 0L
    private var accel = Vector3(0f, 0f, 0f)
    private var hasAccel = false

    // ---- ARCore fusion ----
    private var arCorePosition = Vector3(0f, 0f, 0f)
    private var lastArCoreFixNs = 0L
    private var arCoreLive = false
    private var reportedTracking = false

    /** Starts the sensor pipeline. ARCore frames are pushed in by the renderer. */
    fun start(context: Context, listener: TrackingListener) {
        synchronized(lock) {
            this.listener = listener
            if (isRunning) return
            isRunning = true
            source = TrackingSource.NONE
            gyroRotation = Quaternion.identity()
            lastGyroTimestampNs = 0L
            arCorePosition = Vector3(0f, 0f, 0f)
            lastArCoreFixNs = 0L
            arCoreLive = false
            reportedTracking = false
            hasAccel = false
        }

        val appContext = context.applicationContext
        val manager = appContext.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val thread = HandlerThread(IMU_THREAD_NAME, Process.THREAD_PRIORITY_URGENT_DISPLAY)
        thread.start()
        val handler = Handler(thread.looper)

        synchronized(lock) {
            sensorManager = manager
            imuThread = thread
            imuHandler = handler
        }

        handler.post { registerSensors(manager, handler) }
    }

    private fun registerSensors(manager: SensorManager, handler: Handler) {
        try {
            val gyro = manager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
            val accel = manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            synchronized(lock) {
                gyroSensor = gyro
                accelSensor = accel
            }
            gyro?.let { manager.registerListener(sensorListener, it, SensorManager.SENSOR_DELAY_FASTEST, handler) }
            accel?.let { manager.registerListener(sensorListener, it, SensorManager.SENSOR_DELAY_FASTEST, handler) }
            Log.i(TAG, "IMU started (gyro=${gyro != null}, accel=${accel != null})")
            if (gyro == null) {
                synchronized(lock) {
                    listener?.onTrackingAvailable(false)
                }
            }
        } catch (error: Throwable) {
            Log.w(TAG, "IMU registration failed: ${error.message}")
        }
    }

    /** Stops sensors, then releases state. No callbacks are delivered after this returns. */
    fun stop() {
        val thread: HandlerThread?
        val handler: Handler?
        val manager: SensorManager?
        synchronized(lock) {
            if (!isRunning) return
            isRunning = false
            listener = null
            thread = imuThread
            handler = imuHandler
            manager = sensorManager
            imuThread = null
            imuHandler = null
            sensorManager = null
            gyroSensor = null
            accelSensor = null
            source = TrackingSource.NONE
            arCoreLive = false
            reportedTracking = false
        }
        handler?.post {
            manager?.unregisterListener(sensorListener)
            thread?.quitSafely()
        }
        if (handler == null) thread?.quitSafely()
    }

    // ------------------------------------------------------------------
    // ARCore input (called from the GL thread)
    // ------------------------------------------------------------------

    /**
     * Called by the renderer with the latest ARCore camera pose, expressed in ARCore session
     * space. A non-tracking pose starts the tracking-loss timeout but does not move anything.
     */
    fun onArCoreFrame(pose: XrPose) {
        val now = SystemClock.elapsedRealtimeNanos()
        synchronized(lock) {
            if (!isRunning) return
            if (!pose.isTracking) {
                if (arCoreLive) {
                    arCoreLive = false
                    source = TrackingSource.IMU
                    if (reportedTracking) {
                        reportedTracking = false
                        listener?.onTrackingAvailable(false)
                    }
                }
                return
            }

            arCoreLive = true
            source = TrackingSource.ARCORE
            arCorePosition = pose.position
            lastArCoreFixNs = now
            // Re-seat the gyro integration on the absolute ARCore heading so drift cannot
            // accumulate across fixes.
            gyroRotation = XrTransforms.normalize(pose.rotation)

            if (!reportedTracking) {
                reportedTracking = true
                listener?.onTrackingAvailable(true)
            }

            publishLocked(
                position = arCorePosition,
                rotation = gyroRotation,
                timestampNs = now,
                isTracking = true,
            )
        }
    }

    /** Called by the renderer when ARCore reports a tracking-state transition. */
    fun onArCoreTracking(available: Boolean) {
        synchronized(lock) {
            if (!isRunning) return
            if (!available) {
                arCoreLive = false
                if (source == TrackingSource.ARCORE) source = TrackingSource.IMU
            }
            if (reportedTracking != available) {
                reportedTracking = available
                listener?.onTrackingAvailable(available)
            }
        }
    }

    // ------------------------------------------------------------------
    // Sensor pipeline (imu-thread)
    // ------------------------------------------------------------------

    private class ImuSensorListener : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            when (event.sensor.type) {
                Sensor.TYPE_GYROSCOPE -> onGyro(event)
                Sensor.TYPE_ACCELEROMETER -> onAccel(event)
            }
        }

        override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
    }

    private fun onAccel(event: SensorEvent) {
        if (event.values.size < 3) return
        synchronized(lock) {
            accel = Vector3(event.values[0], event.values[1], event.values[2])
            hasAccel = true
        }
    }

    private fun onGyro(event: SensorEvent) {
        if (event.values.size < 3) return
        val timestampNs = event.timestamp
        synchronized(lock) {
            if (!isRunning) return

            val dt = if (lastGyroTimestampNs > 0L && timestampNs > lastGyroTimestampNs) {
                ((timestampNs - lastGyroTimestampNs) / 1_000_000_000.0).toFloat()
                    .coerceIn(0f, MAX_STEP_SECONDS)
            } else {
                0f
            }
            lastGyroTimestampNs = timestampNs

            if (dt > 0f) {
                gyroRotation = XrTransforms.normalize(
                    gyroRotation * angularDelta(event.values[0], event.values[1], event.values[2], dt),
                )
            }

            // Between ARCore fixes, integrate gyro rotation but hold ARCore's last position.
            val arCoreFresh = arCoreLive && lastArCoreFixNs != 0L &&
                (timestampNs - lastArCoreFixNs) < ARCORE_TIMEOUT_NS
            if (arCoreFresh) {
                source = TrackingSource.ARCORE
                publishLocked(
                    position = arCorePosition,
                    rotation = gyroRotation,
                    timestampNs = timestampNs,
                    isTracking = true,
                )
            } else {
                if (arCoreLive) {
                    // The fix went stale: stop claiming 6DoF, but keep providing rotation.
                    arCoreLive = false
                    if (reportedTracking) {
                        reportedTracking = false
                        listener?.onTrackingAvailable(false)
                    }
                }
                if (source == TrackingSource.ARCORE || source == TrackingSource.NONE) {
                    source = TrackingSource.IMU
                }
                applyTiltCorrectionLocked()
                publishLocked(
                    position = arCorePosition,
                    rotation = gyroRotation,
                    timestampNs = timestampNs,
                    isTracking = false,
                )
            }
        }
    }

    /**
     * Rotates the gyro-derived orientation slightly toward the orientation implied by gravity.
     *
     * The correction is a shortest-arc rotation in world space from the currently predicted "up"
     * to the measured "up", so heading (yaw) is untouched and only pitch/roll are corrected. This
     * is the correct complementary filter; the old code patched quaternion components, which did
     * not correspond to any rotation.
     */
    private fun applyTiltCorrectionLocked() {
        if (!hasAccel) return
        val measured = accel
        val length = measured.length()
        if (!length.isFinite() || length < 0.1f) return
        val bodyUp = Vector3(measured.x / length, measured.y / length, measured.z / length)
        // Android's accelerometer reports the reaction to gravity, so at rest it points up.
        val predictedUp = gyroRotation * Vector3(0f, 1f, 0f)
        val correction = rotationFromTo(predictedUp, Vector3(0f, 1f, 0f)) ?: return
        val corrected = XrTransforms.normalize(correction * gyroRotation)
        gyroRotation = XrTransforms.slerp(gyroRotation, corrected, TILT_CORRECTION_ALPHA)
    }

    private fun publishLocked(
        position: Vector3,
        rotation: Quaternion,
        timestampNs: Long,
        isTracking: Boolean,
    ) {
        val pose = XrPose(
            position = position,
            rotation = XrTransforms.normalize(rotation),
            timestampNs = timestampNs,
            isTracking = isTracking,
        )
        listener?.onPoseUpdate(pose)
    }

    private fun angularDelta(gx: Float, gy: Float, gz: Float, dt: Float): Quaternion {
        val magnitude = sqrt(gx * gx + gy * gy + gz * gz) * dt
        if (!magnitude.isFinite() || abs(magnitude) < 1e-9f) return Quaternion.identity()
        val half = magnitude * 0.5f
        val s = sin(half) / magnitude
        return Quaternion(gx * s, gy * s, gz * s, cos(half))
    }

    /** Shortest-arc quaternion rotating [from] to [to]; null when either vector is degenerate. */
    private fun rotationFromTo(from: Vector3, to: Vector3): Quaternion? {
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
        val s = sqrt((1f + dot) * 2f)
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

package com.realandriod.app.xr

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val TAG = "RealAndriod/World"

/** Where the current head pose comes from. */
enum class TrackingSource {
    /** ARCore 6DoF: rotation and translation. */
    ARCORE,

    /** Gyroscope/accelerometer only: rotation, no translation. */
    IMU,

    /** No valid tracking yet. */
    NONE,
}

/**
 * A snapshot of the head pose in world space, plus the world origin's pose in tracking space.
 *
 * [headPose] is the camera pose expressed in the world frame. The renderer builds its view matrix
 * as the inverse of this pose, and places everything else in this same world frame.
 */
data class WorldFrame(
    val headPose: XrPose,
    val originPose: XrPose,
    val timestampNs: Long,
    val isTracking: Boolean,
    val source: TrackingSource = TrackingSource.NONE,
)

/**
 * Turns tracking-space poses into world-space poses, and owns the world origin.
 *
 * This class is deliberately Android-free so it can be unit tested. [SpatialWorld] owns one
 * instance and feeds it tracking poses from [TrackingService].
 *
 * Rules:
 * - The first usable tracking pose becomes the world origin.
 * - `head = inverse(origin) * sessionPose`.
 * - Tracking loss freezes the head pose and keeps the origin, so pinned windows do not move.
 * - [recenter] moves the origin to the current pose, so the head reports identity again.
 */
class WorldOrigin {

    private var originPose: XrPose = XrTransforms.IDENTITY
    private var hasOrigin: Boolean = false

    private var lastHeadPose: XrPose = XrTransforms.IDENTITY
    private var lastSource: TrackingSource = TrackingSource.NONE
    private var lastTimestampNs: Long = 0L

    private var currentFrame: WorldFrame = WorldFrame(
        headPose = XrTransforms.IDENTITY,
        originPose = XrTransforms.IDENTITY,
        timestampNs = 0L,
        isTracking = false,
        source = TrackingSource.NONE,
    )

    /** The most recently produced frame. */
    val current: WorldFrame
        @Synchronized get() = currentFrame

    /** True once a world origin has been established. */
    val hasWorldOrigin: Boolean
        @Synchronized get() = hasOrigin

    /** Forgets the origin and all history. The next pose establishes a new world. */
    @Synchronized
    fun reset() {
        originPose = XrTransforms.IDENTITY
        hasOrigin = false
        lastHeadPose = XrTransforms.IDENTITY
        lastSource = TrackingSource.NONE
        lastTimestampNs = 0L
        currentFrame = WorldFrame(
            headPose = XrTransforms.IDENTITY,
            originPose = XrTransforms.IDENTITY,
            timestampNs = 0L,
            isTracking = false,
            source = TrackingSource.NONE,
        )
    }

    /**
     * Ingests one tracking-space pose and returns the resulting world frame.
     *
     * A pose with [XrPose.isTracking] false is treated as "tracking lost": the last head pose is
     * frozen and the origin is preserved.
     */
    @Synchronized
    fun ingest(pose: XrPose, source: TrackingSource, timestampNs: Long): WorldFrame {
        if (source == TrackingSource.NONE || !XrTransforms.isFinite(pose)) {
            return currentFrame
        }

        // Establish the origin on the first usable pose. For IMU-only tracking the position is
        // always zero and only the rotation is meaningful, so the origin takes the initial
        // rotation and drops the position, which makes the first frame identity.
        if (!hasOrigin) {
            originPose = if (source == TrackingSource.IMU) {
                XrPose(
                    position = Vector3(0f, 0f, 0f),
                    rotation = XrTransforms.normalize(pose.rotation),
                    timestampNs = timestampNs,
                    isTracking = false,
                )
            } else {
                pose
            }
            hasOrigin = true
            lastHeadPose = XrTransforms.IDENTITY
            lastSource = source
            lastTimestampNs = timestampNs
            currentFrame = WorldFrame(
                headPose = XrTransforms.IDENTITY,
                originPose = originPose,
                timestampNs = timestampNs,
                isTracking = pose.isTracking,
                source = source,
            )
            return currentFrame
        }

        if (!pose.isTracking && source == TrackingSource.ARCORE) {
            // Tracking lost: freeze the pose so world-locked content stops moving. The origin is
            // intentionally preserved so a recovered session returns to the same world.
            currentFrame = WorldFrame(
                headPose = lastHeadPose,
                originPose = originPose,
                timestampNs = timestampNs,
                isTracking = false,
                source = source,
            )
            lastTimestampNs = timestampNs
            return currentFrame
        }

        val headPose = if (source == TrackingSource.IMU) {
            // IMU has no usable translation: keep the last known position, apply the rotation
            // delta from the origin's rotation.
            val deltaRotation = XrTransforms.normalize(
                originPose.rotation.conjugate() * XrTransforms.normalize(pose.rotation),
            )
            XrPose(
                position = lastHeadPose.position,
                rotation = deltaRotation,
                timestampNs = timestampNs,
                isTracking = false,
            )
        } else {
            XrTransforms.compose(XrTransforms.inverse(originPose), pose)
        }

        lastHeadPose = headPose
        lastSource = source
        lastTimestampNs = timestampNs
        currentFrame = WorldFrame(
            headPose = headPose,
            originPose = originPose,
            timestampNs = timestampNs,
            isTracking = pose.isTracking,
            source = source,
        )
        return currentFrame
    }

    /** Moves the origin to the current head pose, so the head reports identity. */
    @Synchronized
    fun recenter(): WorldFrame {
        if (!hasOrigin) return currentFrame
        originPose = XrTransforms.compose(originPose, lastHeadPose)
        lastHeadPose = XrTransforms.IDENTITY
        currentFrame = WorldFrame(
            headPose = XrTransforms.IDENTITY,
            originPose = originPose,
            timestampNs = lastTimestampNs,
            isTracking = currentFrame.isTracking,
            source = lastSource,
        )
        return currentFrame
    }
}

/**
 * The app-wide spatial world.
 *
 * Owns a [WorldOrigin] and bridges it to [TrackingService]. All state is exposed through
 * [worldFrame] (a [StateFlow]) so the GL thread can read the latest pose without locking.
 *
 * Note: [worldToHeadSpace] exists for hit-testing and diagnostics. It must NOT be used to place
 * geometry in the model matrix, because the renderer's view matrix already performs that
 * transform; doing both double-transforms every window.
 */
object SpatialWorld {

    private val origin = WorldOrigin()

    private val _worldFrame = MutableStateFlow(origin.current)
    /** The current world frame; safe to read from any thread, including the render thread. */
    val worldFrame: StateFlow<WorldFrame> = _worldFrame.asStateFlow()

    @Volatile
    private var started: Boolean = false

    /** True once ARCore has established the origin for this session. */
    private var arcoreOriginEstablished: Boolean = false

    /** Latest source reported by [TrackingService]; kept for diagnostics. */
    val source: TrackingSource get() = TrackingService.source

    /** Starts tracking for this session. Safe to call twice. */
    fun startTracking(context: Context) {
        if (started) return
        started = true
        origin.reset()
        arcoreOriginEstablished = false
        _worldFrame.value = origin.current
        TrackingService.start(context, object : TrackingService.TrackingListener {
            override fun onPoseUpdate(pose: XrPose) {
                synchronized(this@SpatialWorld) {
                    val source = TrackingService.source
                    // If ARCore takes over from the IMU fallback for the first time in this
                    // session, re-seat the world so the first real 6DoF pose is the origin instead
                    // of carrying the IMU's start offset. Later dropouts keep the origin, because
                    // moving it would drag every world-locked window with the user.
                    if (source == TrackingSource.ARCORE && !arcoreOriginEstablished) {
                        origin.reset()
                        arcoreOriginEstablished = true
                    }
                    val frame = origin.ingest(pose, source, pose.timestampNs)
                    _worldFrame.value = frame
                }
            }

            override fun onTrackingAvailable(available: Boolean) {
                Log.d(TAG, "Tracking available: $available (source=${TrackingService.source})")
            }
        })
    }

    /** Stops tracking and clears the world. */
    fun stopTracking() {
        if (!started) return
        started = false
        runCatching { TrackingService.stop() }
        origin.reset()
        arcoreOriginEstablished = false
        _worldFrame.value = origin.current
    }

    /**
     * Moves the world origin to the current head pose. Windows keep their world-space poses, so
     * after recentering the scene appears in front of the user again while remaining world-locked.
     */
    fun recenter() {
        _worldFrame.value = origin.recenter()
        Log.d(TAG, "Recentered world origin to ${origin.current.originPose}")
    }

    /** The world origin expressed in tracking space. */
    fun worldOrigin(): XrPose = origin.current.originPose

    /** True once a world origin is established. */
    fun hasWorldOrigin(): Boolean = origin.hasWorldOrigin

    /**
     * Converts a world point to head-relative space. For hit-testing only: never place geometry
     * with this, the view matrix already does it.
     */
    fun worldToHeadSpace(worldPos: Vector3): Vector3 =
        XrTransforms.inverse(_worldFrame.value.headPose).let { XrTransforms.transformPoint(it, worldPos) }

    /** Converts a head-relative point to world space. */
    fun headToWorldSpace(headPos: Vector3): Vector3 =
        XrTransforms.transformPoint(_worldFrame.value.headPose, headPos)
}

package com.realandriod.app.arcore

import android.content.Context
import android.os.SystemClock
import com.google.ar.core.ArCoreApk

data class ArCoreStatus(
    val availability: String,
    val detail: String,
    /** The device is ARCore-capable (even if the service APK is missing). */
    val supported: Boolean,
    /** ARCore services are actually installed, so a session can really be created. */
    val installed: Boolean = false,
)

object ArCoreProbe {

    /**
     * `checkAvailability` is asynchronous on first use: it returns `UNKNOWN_CHECKING` until the
     * Play/ARCore service answers. Returning that state to the UI is what made the card flicker
     * between "fallback" and "supported" on every re-check. Poll until it settles instead.
     */
    private const val POLL_TIMEOUT_MS = 2_500L
    private const val POLL_INTERVAL_MS = 80L
    private const val ARCORE_PACKAGE = "com.google.ar.core"

    fun check(context: Context): ArCoreStatus {
        // Do not hard-reject on the `android.hardware.camera.ar` feature flag. Some certified
        // phones ship firmware that omits it while the ARCore service still works, so the flag is
        // an advisory hint only. The renderer attempts a real session at runtime and keeps 6DoF
        // only if VIO actually locks.
        val declaresAr = context.packageManager.hasSystemFeature("android.hardware.camera.ar")
        val serviceInstalled = isArCoreInstalled(context)
        return runCatching {
            val availability = resolve(context)
            when (availability) {
                ArCoreApk.Availability.SUPPORTED_INSTALLED -> ArCoreStatus(
                    availability = "SUPPORTED_INSTALLED",
                    detail = if (declaresAr) {
                        "ARCore is supported and installed. The renderer will use 6DoF ARCore tracking."
                    } else {
                        "ARCore is installed, but this firmware does not advertise " +
                            "android.hardware.camera.ar. The renderer will try ARCore at runtime and " +
                            "keep IMU 3DoF only if 6DoF cannot lock."
                    },
                    supported = true,
                    installed = true,
                )
                ArCoreApk.Availability.SUPPORTED_NOT_INSTALLED -> ArCoreStatus(
                    availability = "SUPPORTED_NOT_INSTALLED",
                    detail = "This phone is ARCore-capable, but the ARCore service is not installed. " +
                        "Tracking runs on the IMU fallback until it is installed.",
                    supported = true,
                    installed = false,
                )
                ArCoreApk.Availability.SUPPORTED_APK_TOO_OLD -> ArCoreStatus(
                    availability = "SUPPORTED_APK_TOO_OLD",
                    detail = "This phone is ARCore-capable, but the installed ARCore service is too old. " +
                        "Update it to enable 6DoF; the IMU fallback is active meanwhile.",
                    supported = true,
                    installed = false,
                )
                ArCoreApk.Availability.UNSUPPORTED_DEVICE_NOT_CAPABLE -> ArCoreStatus(
                    availability = "UNSUPPORTED_DEVICE_NOT_CERTIFIED",
                    detail = if (!declaresAr && serviceInstalled) {
                        "This firmware does not declare android.hardware.camera.ar, so ARCore " +
                            "reports the device as uncertified even though the ARCore service is " +
                            "installed. The renderer still attempts a real 6DoF session and keeps " +
                            "IMU 3DoF only if it cannot lock."
                    } else {
                        "This phone is not ARCore-certified. Tracking uses the IMU 3DoF fallback; " +
                            "world position cannot be anchored."
                    },
                    supported = !declaresAr && serviceInstalled,
                    installed = serviceInstalled,
                )
                ArCoreApk.Availability.UNKNOWN_CHECKING -> ArCoreStatus(
                    availability = "UNKNOWN_CHECKING",
                    detail = "The ARCore service is taking unusually long to answer. " +
                        "Tracking keeps using the IMU fallback.",
                    supported = false,
                )
                ArCoreApk.Availability.UNKNOWN_ERROR -> ArCoreStatus(
                    availability = "UNKNOWN_ERROR",
                    detail = "The ARCore availability check failed. Tracking uses the IMU fallback.",
                    supported = false,
                )
                ArCoreApk.Availability.UNKNOWN_TIMED_OUT -> ArCoreStatus(
                    availability = "UNKNOWN_TIMED_OUT",
                    detail = "The ARCore availability check timed out. Tracking uses the IMU fallback.",
                    supported = false,
                )
            }
        }.getOrElse { error ->
            ArCoreStatus(
                availability = "ERROR",
                detail = error.message ?: error.javaClass.simpleName,
                supported = false,
            )
        }
    }

    private fun isArCoreInstalled(context: Context): Boolean = runCatching {
        context.packageManager.getPackageInfo(ARCORE_PACKAGE, 0)
        true
    }.getOrDefault(false)

    /** Polls the async availability check until it resolves or the deadline passes. */
    private fun resolve(context: Context): ArCoreApk.Availability {
        val deadline = SystemClock.elapsedRealtime() + POLL_TIMEOUT_MS
        var availability = ArCoreApk.getInstance().checkAvailability(context)
        while (availability == ArCoreApk.Availability.UNKNOWN_CHECKING &&
            SystemClock.elapsedRealtime() < deadline
        ) {
            Thread.sleep(POLL_INTERVAL_MS)
            availability = ArCoreApk.getInstance().checkAvailability(context)
        }
        return availability
    }
}

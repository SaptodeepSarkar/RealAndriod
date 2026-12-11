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

    fun check(context: Context): ArCoreStatus {
        // ARCore certification is declared by the device, not by the ARCore APK. Without this
        // feature the service can still be installed and can even create a session, but its VIO
        // never locks (we measured a permanent -22 ms camera/IMU desync on such a device). Report
        // it honestly so the dashboard cannot promise 6DoF that the phone cannot deliver.
        if (!context.packageManager.hasSystemFeature("android.hardware.camera.ar")) {
            return ArCoreStatus(
                availability = "UNSUPPORTED_DEVICE_NOT_CAPABLE",
                detail = "This phone does not declare ARCore support " +
                    "(android.hardware.camera.ar). Tracking uses the honest IMU 3DoF fallback; " +
                    "world position cannot be anchored.",
                supported = false,
                installed = false,
            )
        }
        return runCatching {
            val availability = resolve(context)
            when (availability) {
                ArCoreApk.Availability.SUPPORTED_INSTALLED -> ArCoreStatus(
                    availability = "SUPPORTED_INSTALLED",
                    detail = "ARCore is supported and installed. The renderer will use 6DoF ARCore tracking.",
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
                    availability = "UNSUPPORTED_DEVICE_NOT_CAPABLE",
                    detail = "This phone is not ARCore-certified. Tracking uses the IMU 3DoF fallback; " +
                        "world position cannot be anchored.",
                    supported = false,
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

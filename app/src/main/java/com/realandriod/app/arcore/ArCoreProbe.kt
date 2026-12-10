package com.realandriod.app.arcore

import android.content.Context
import com.google.ar.core.ArCoreApk

data class ArCoreStatus(
    val availability: String,
    val detail: String,
    val supported: Boolean,
)

object ArCoreProbe {
    fun check(context: Context): ArCoreStatus {
        return runCatching {
            val availability = ArCoreApk.getInstance().checkAvailability(context)
            when (availability) {
                ArCoreApk.Availability.SUPPORTED_INSTALLED -> ArCoreStatus(
                    availability = "SUPPORTED_INSTALLED",
                    detail = "ARCore is supported and installed. Use the ARCore tracking provider.",
                    supported = true,
                )
                ArCoreApk.Availability.SUPPORTED_NOT_INSTALLED -> ArCoreStatus(
                    availability = "SUPPORTED_NOT_INSTALLED",
                    detail = "Device is ARCore-capable; ARCore services are not installed.",
                    supported = true,
                )
                ArCoreApk.Availability.SUPPORTED_APK_TOO_OLD -> ArCoreStatus(
                    availability = "SUPPORTED_APK_TOO_OLD",
                    detail = "Device is capable but the installed ARCore APK is too old.",
                    supported = true,
                )
                ArCoreApk.Availability.UNSUPPORTED_DEVICE_NOT_CAPABLE -> ArCoreStatus(
                    availability = "UNSUPPORTED_DEVICE_NOT_CAPABLE",
                    detail = "Not ARCore-certified. Use the smoothed IMU translation fallback.",
                    supported = false,
                )
                ArCoreApk.Availability.UNKNOWN_CHECKING -> ArCoreStatus(
                    availability = "UNKNOWN_CHECKING",
                    detail = "Availability is still being checked. Re-run in a moment.",
                    supported = false,
                )
                ArCoreApk.Availability.UNKNOWN_ERROR -> ArCoreStatus(
                    availability = "UNKNOWN_ERROR",
                    detail = "ARCore availability check failed.",
                    supported = false,
                )
                ArCoreApk.Availability.UNKNOWN_TIMED_OUT -> ArCoreStatus(
                    availability = "UNKNOWN_TIMED_OUT",
                    detail = "ARCore availability check timed out.",
                    supported = false,
                )
                else -> ArCoreStatus(
                    availability = availability.name,
                    detail = "Unrecognised ARCore availability value.",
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
}

package com.realandriod.app.diagnostics

import android.app.ActivityManager
import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import com.realandriod.app.input.RealAndriodAccessibilityService

data class DeviceSnapshot(
    val model: String,
    val androidRelease: String,
    val sdk: Int,
    val gles: String,
    val backCameras: Int,
    val accessibilityEnabled: Boolean,
    val overlayGranted: Boolean,
    val ignoringBatteryOptimizations: Boolean,
    val notificationAccess: Boolean,
)

object DeviceDiagnostics {
    fun collect(context: Context): DeviceSnapshot {
        val activityManager = context.getSystemService(ActivityManager::class.java)
        val rawGles = activityManager.deviceConfigurationInfo.reqGlEsVersion

        return DeviceSnapshot(
            model = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            androidRelease = Build.VERSION.RELEASE,
            sdk = Build.VERSION.SDK_INT,
            gles = glesVersion(rawGles),
            backCameras = countBackCameras(context),
            accessibilityEnabled = RealAndriodAccessibilityService.isConnected(),
            overlayGranted = Settings.canDrawOverlays(context),
            ignoringBatteryOptimizations = context
                .getSystemService(PowerManager::class.java)
                .isIgnoringBatteryOptimizations(context.packageName),
            notificationAccess = NotificationManagerCompat
                .getEnabledListenerPackages(context)
                .contains(context.packageName),
        )
    }

    fun glesVersion(raw: Int): String {
        if (raw <= 0) return "unknown"
        return "${raw shr 16}.${raw and 0xffff}"
    }

    private fun countBackCameras(context: Context): Int {
        val manager = context.getSystemService(CameraManager::class.java)
        return runCatching {
            manager.cameraIdList.count { id ->
                manager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            }
        }.getOrDefault(0)
    }
}

package com.realandriod.app.bridge

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One launchable application discovered from the package manager. */
data class AppEntry(
    val packageName: String,
    val label: String,
    val icon: Bitmap? = null,
)

/**
 * Application discovery for the spatial launcher.
 *
 * Discovers every app with a MAIN/LAUNCHER activity instead of a hardcoded list. The manifest
 * declares a `<queries>` intent for launcher activities, so no `QUERY_ALL_PACKAGES` permission is
 * required to see them.
 */
class AndroidAppBridge(private val context: Context) {

    private val packageManager: PackageManager = context.packageManager

    /** All launchable apps, sorted by label. Runs on a background dispatcher. */
    suspend fun discover(): List<AppEntry> = withContext(Dispatchers.IO) {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.queryIntentActivities(
                intent,
                PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong()),
            )
        } else {
            @Suppress("DEPRECATION")
            packageManager.queryIntentActivities(intent, PackageManager.MATCH_ALL)
        }

        resolved.asSequence()
            .mapNotNull { info ->
                val activity = info.activityInfo ?: return@mapNotNull null
                val packageName = activity.packageName ?: return@mapNotNull null
                if (packageName == context.packageName) return@mapNotNull null
                val label = info.loadLabel(packageManager).toString().ifBlank { packageName }
                AppEntry(packageName = packageName, label = label)
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
            .toList()
    }

    /** Loads an app icon as a bitmap, scaled to [size] pixels square. */
    fun icon(packageName: String, size: Int = 128): Bitmap? {
        return runCatching {
            val drawable: Drawable = packageManager.getApplicationIcon(packageName)
            drawable.toBitmap(size)
        }.getOrNull()
    }

    /** True when the app has a launcher activity. */
    fun isLaunchable(packageName: String): Boolean =
        packageManager.getLaunchIntentForPackage(packageName) != null

    private fun Drawable.toBitmap(size: Int): Bitmap {
        if (this is BitmapDrawable && bitmap != null) {
            return Bitmap.createScaledBitmap(bitmap, size, size, true)
        }
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        setBounds(0, 0, size, size)
        draw(canvas)
        return bitmap
    }
}

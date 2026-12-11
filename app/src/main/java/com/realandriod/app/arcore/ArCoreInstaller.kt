package com.realandriod.app.arcore

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.google.ar.core.ArCoreApk
import com.google.ar.core.exceptions.UnavailableException

/**
 * Installs ARCore through the official channel.
 *
 * The ARCore service (`com.google.ar.core`) is distributed by Google Play, not as a standalone
 * APK, so the app must not bundle or sideload it. [request] asks ARCore to open the Play Store
 * install flow for this device; [openPlayStore] is the manual fallback.
 */
object ArCoreInstaller {

    /** Returns true when the install flow was shown (or ARCore is already installed). */
    fun request(activity: Activity): Boolean {
        return try {
            val status = ArCoreApk.getInstance().requestInstall(activity, true)
            status == ArCoreApk.InstallStatus.INSTALLED ||
                status == ArCoreApk.InstallStatus.INSTALL_REQUESTED
        } catch (error: UnavailableException) {
            openPlayStore(activity)
            false
        } catch (error: Throwable) {
            openPlayStore(activity)
            false
        }
    }

    /** Opens the official Play Store listing, falling back to the web listing. */
    fun openPlayStore(context: Context) {
        val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$PACKAGE"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(market)
        } catch (error: ActivityNotFoundException) {
            val web = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://play.google.com/store/apps/details?id=$PACKAGE"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(web) }
        }
    }

    private const val PACKAGE = "com.google.ar.core"
}

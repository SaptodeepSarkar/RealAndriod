package com.realandriod.app.xr

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

private const val TAG = "RealAndriod/Layout"
private const val FORMAT = "realandriod-layout"
private const val VERSION = 1
private const val FILE_NAME = "xr_layout.json"

/**
 * Persists the spatial layout as a small, versioned JSON document in the app's private storage.
 *
 * The format is intentionally readable and forward-compatible (unknown keys are ignored), in the
 * same spirit as Pocket XR's `LayoutsFile` v1, but with Cartesian world poses instead of spherical
 * angles and no shared file dependency. Jetpack DataStore is not used because the project builds
 * offline and this file is tiny.
 */
object LayoutStore {

    fun save(context: Context, windows: List<SpatialWindow>) {
        try {
            val root = JSONObject().apply {
                put("format", FORMAT)
                put("version", VERSION)
                put("windows", JSONArray().apply {
                    windows.forEach { window -> put(window.toJson()) }
                })
            }
            val file = File(context.filesDir, FILE_NAME)
            val temp = File(context.filesDir, "$FILE_NAME.tmp")
            temp.writeText(root.toString())
            if (!temp.renameTo(file)) {
                file.writeText(root.toString())
                temp.delete()
            }
        } catch (error: Throwable) {
            Log.w(TAG, "Could not save layout", error)
        }
    }

    fun load(context: Context): List<SpatialWindow> {
        val file = File(context.filesDir, FILE_NAME)
        if (!file.exists()) return emptyList()
        return try {
            val root = JSONObject(file.readText())
            if (root.optString("format") != FORMAT) return emptyList()
            val array = root.optJSONArray("windows") ?: return emptyList()
            buildList {
                for (index in 0 until array.length()) {
                    array.optJSONObject(index)?.toWindow()?.let(::add)
                }
            }
        } catch (error: Throwable) {
            Log.w(TAG, "Could not load layout", error)
            emptyList()
        }
    }

    private fun SpatialWindow.toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("package", packageName ?: JSONObject.NULL)
        put("label", label)
        put("px", position.x.toDouble())
        put("py", position.y.toDouble())
        put("pz", position.z.toDouble())
        put("qx", rotation.x.toDouble())
        put("qy", rotation.y.toDouble())
        put("qz", rotation.z.toDouble())
        put("qw", rotation.w.toDouble())
        put("w", widthMeters.toDouble())
        put("h", heightMeters.toDouble())
        put("pinned", pinned)
    }

    private fun JSONObject.toWindow(): SpatialWindow? {
        val id = optString("id").takeIf { it.isNotBlank() } ?: return null
        return SpatialWindow(
            id = id,
            packageName = if (isNull("package")) null else optString("package").ifBlank { null },
            label = optString("label"),
            position = Vector3(
                optDouble("px", 0.0).toFloat(),
                optDouble("py", 0.0).toFloat(),
                optDouble("pz", -2.0).toFloat(),
            ),
            rotation = XrTransforms.normalize(
                Quaternion(
                    optDouble("qx", 0.0).toFloat(),
                    optDouble("qy", 0.0).toFloat(),
                    optDouble("qz", 0.0).toFloat(),
                    optDouble("qw", 1.0).toFloat(),
                ),
            ),
            widthMeters = optDouble("w", SpatialWindowManager.DEFAULT_WIDTH_METERS.toDouble())
                .toFloat(),
            heightMeters = optDouble("h", SpatialWindowManager.DEFAULT_HEIGHT_METERS.toDouble())
                .toFloat(),
            pinned = optBoolean("pinned", true),
        )
    }
}

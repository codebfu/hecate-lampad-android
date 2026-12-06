// Copyright (C) 2026 Gaultier HUBERT
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.codebfu.hecate.lampad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.display.DisplayManager
import android.util.DisplayMetrics
import android.view.Display
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/** Display geometry and screen capture (accessibility first, `screencap` fallback). */
class Screen(private val context: Context) {
    data class DisplayInfo(val id: Int, val width: Int, val height: Int, val density: Float, val name: String)

    fun displays(): List<DisplayInfo> {
        val manager = context.getSystemService(DisplayManager::class.java)
        return manager.displays.map { display ->
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            display.getRealMetrics(metrics)
            DisplayInfo(display.displayId, metrics.widthPixels, metrics.heightPixels, metrics.density, display.name)
        }
    }

    fun primary(): DisplayInfo = displays().firstOrNull { it.id == Display.DEFAULT_DISPLAY }
        ?: throw BridgeException("no_active_gui_session", "no default display")

    fun monitorsJson(): JSONArray = JSONArray().apply {
        for (display in displays()) {
            put(
                JSONObject()
                    .put("id", display.id)
                    .put("x", 0)
                    .put("y", 0)
                    .put("width", display.width)
                    .put("height", display.height)
                    .put("scale", display.density.toDouble())
                    .put("primary", display.id == Display.DEFAULT_DISPLAY)
                    .put("name", display.name),
            )
        }
    }

    /** `desktop.screenshot` params: `display`, `format` (png|jpeg), `region`, `quality`. */
    fun capture(params: JSONObject): BridgeResult {
        val displayId = params.optInt("display", Display.DEFAULT_DISPLAY)
        val jpeg = params.optString("format", "png").lowercase() in setOf("jpeg", "jpg")
        var bitmap = captureBitmap(displayId)
        params.optJSONObject("region")?.let { region ->
            bitmap = crop(
                bitmap,
                region.optDouble("x", 0.0).toInt(),
                region.optDouble("y", 0.0).toInt(),
                region.optDouble("width", 0.0).toInt(),
                region.optDouble("height", 0.0).toInt(),
            )
        }
        val output = ByteArrayOutputStream()
        val quality = params.optInt("quality", 85).coerceIn(10, 100)
        bitmap.compress(if (jpeg) Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG, quality, output)
        val meta = JSONObject()
            .put("width", bitmap.width)
            .put("height", bitmap.height)
            .put("format", if (jpeg) "jpeg" else "png")
            .put("display_id", displayId)
            .put("scale", 1.0)
            .put("filename", if (jpeg) "screenshot.jpg" else "screenshot.png")
        bitmap.recycle()
        return BridgeResult(meta, output.toByteArray())
    }

    private fun captureBitmap(displayId: Int): Bitmap {
        LampadAccessibilityService.instance?.let { return it.screenshot(displayId) }
        if (PrivilegedShell.available()) {
            val result = PrivilegedShell.exec(listOf("screencap", "-d", displayId.toString(), "-p"), 20)
                .requireSuccess("screencap")
            return BitmapFactory.decodeByteArray(result.stdout, 0, result.stdout.size)
                ?: throw BridgeException("remote", "screencap returned an invalid image")
        }
        LampadAccessibilityService.require()
        throw IllegalStateException("unreachable")
    }

    private fun crop(bitmap: Bitmap, x: Int, y: Int, width: Int, height: Int): Bitmap {
        if (width <= 0 || height <= 0) throw BridgeException("remote", "region size must be positive")
        val x0 = x.coerceAtLeast(0)
        val y0 = y.coerceAtLeast(0)
        if (x0 >= bitmap.width || y0 >= bitmap.height) throw BridgeException("remote", "region outside capture")
        val w = minOf(width, bitmap.width - x0)
        val h = minOf(height, bitmap.height - y0)
        val cropped = Bitmap.createBitmap(bitmap, x0, y0, w, h)
        if (cropped !== bitmap) bitmap.recycle()
        return cropped
    }
}

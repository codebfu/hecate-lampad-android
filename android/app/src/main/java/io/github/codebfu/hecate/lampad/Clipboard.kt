// Copyright (C) 2026 Gaultier HUBERT
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.codebfu.hecate.lampad

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Text clipboard. Android ≥ 10 hides the clipboard from background apps, so
 * reads only succeed while the app (or its accessibility overlay) has focus.
 */
class Clipboard(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())

    private fun <T> onMain(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val result = AtomicReference<Result<T>>()
        val latch = CountDownLatch(1)
        main.post {
            result.set(runCatching(block))
            latch.countDown()
        }
        if (!latch.await(5, TimeUnit.SECONDS)) throw BridgeException("timeout", "clipboard access timed out")
        return result.get().getOrThrow()
    }

    fun get(params: JSONObject): BridgeResult {
        if (params.optString("format", "text") == "image") {
            throw UnsupportedOperation("image clipboard is not supported on Android")
        }
        val text = onMain {
            val manager = context.getSystemService(ClipboardManager::class.java)
            val clip = manager.primaryClip
                ?: throw BridgeException(
                    "permission_denied",
                    "clipboard is not readable from the background on Android 10+",
                )
            if (clip.itemCount == 0) "" else clip.getItemAt(0).coerceToText(context).toString()
        }
        return jsonResult("format" to "text", "text" to text)
    }

    fun set(params: JSONObject): BridgeResult {
        if (!params.has("text")) {
            throw UnsupportedOperation("image clipboard is not supported on Android")
        }
        val text = params.getString("text")
        onMain {
            context.getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText("hecate", text))
        }
        return jsonResult("ok" to true, "chars" to text.length)
    }
}

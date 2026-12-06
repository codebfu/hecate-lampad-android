// Copyright (C) 2026 Gaultier HUBERT
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.codebfu.hecate.lampad

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import java.io.File

/**
 * Debug-only hook to exercise the native host bridge from adb (the sender
 * must hold DUMP, i.e. the adb shell):
 *
 *   adb shell am broadcast -a io.github.codebfu.hecate.lampad.DEBUG_CALL \
 *     -n io.github.codebfu.hecate.lampad/.DebugBridgeReceiver \
 *     --es method desktop.screenshot --es params '{"format":"png"}'
 *
 * The JSON report is logged under the HecateLampadDebug tag and any payload
 * is written to <cache>/debug-payload.bin.
 */
class DebugBridgeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val method = intent.getStringExtra("method") ?: return
        val params = intent.getStringExtra("params") ?: "{}"
        val out = File(context.cacheDir, "debug-payload.bin").apply { delete() }
        val pending = goAsync()
        Thread {
            try {
                NativeAgent.init(context)
                val report = NativeAgent.debugCall(method, params, out.absolutePath)
                Log.i("HecateLampadDebug", "$method -> $report")
            } catch (error: Throwable) {
                Log.e("HecateLampadDebug", "$method failed", error)
            } finally {
                pending.finish()
            }
        }.start()
    }
}

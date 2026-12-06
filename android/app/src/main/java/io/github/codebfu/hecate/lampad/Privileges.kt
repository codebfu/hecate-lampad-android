// Copyright (C) 2026 Gaultier HUBERT
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.codebfu.hecate.lampad

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import rikka.shizuku.Shizuku
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Optional privileges that unlock extra features: root (`su`), Shizuku (shell
 * uid through ADB/wireless debugging) and device owner (Android Enterprise).
 */
object Privileges {
    private const val TAG = "HecateLampad"

    private val SU_CANDIDATES = listOf(
        "/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su",
        "/debug_ramdisk/su", "/data/adb/ksu/bin/su", "/system_ext/bin/su",
    )

    @Volatile private var rootProbe: Pair<Boolean, String?>? = null

    /** First existing `su` binary, without executing it. */
    fun suBinary(): String? = SU_CANDIDATES.firstOrNull { File(it).exists() }

    /**
     * True when `su -c id` returns uid 0. The probe runs once per process
     * (Magisk/KernelSU may show a grant prompt); call [recheckRoot] to retry.
     */
    fun root(): Boolean = (rootProbe ?: probeRoot()).first

    fun suPath(): String? = (rootProbe ?: probeRoot()).second

    @Synchronized
    fun recheckRoot(): Boolean {
        rootProbe = null
        return probeRoot().first
    }

    @Synchronized
    private fun probeRoot(): Pair<Boolean, String?> {
        rootProbe?.let { return it }
        val su = suBinary()
        val ok = su != null && try {
            val process = ProcessBuilder(su, "-c", "id -u").redirectErrorStream(true).start()
            val finished = process.waitFor(15, TimeUnit.SECONDS)
            if (!finished) process.destroyForcibly()
            finished && process.exitValue() == 0 &&
                process.inputStream.bufferedReader().readText().trim().lines().lastOrNull() == "0"
        } catch (error: Exception) {
            Log.i(TAG, "root probe failed: ${error.message}")
            false
        }
        val result = ok to (if (ok) su else null)
        rootProbe = result
        return result
    }

    /** Shizuku is running and this app was granted its permission. */
    fun shizuku(): Boolean = try {
        Shizuku.pingBinder() && !Shizuku.isPreV11() &&
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) {
        false
    }

    /** Shizuku is running but permission has not been granted yet. */
    fun shizukuNeedsPermission(): Boolean = try {
        Shizuku.pingBinder() && !Shizuku.isPreV11() &&
            Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) {
        false
    }

    fun deviceOwner(context: Context): Boolean {
        val dpm = context.getSystemService(DevicePolicyManager::class.java) ?: return false
        return dpm.isDeviceOwnerApp(context.packageName)
    }

    fun adminComponent(context: Context) = ComponentName(context, LampadDeviceAdminReceiver::class.java)

    /** Root or Shizuku: shell-level tools (`input`, `screencap`, `pm`, `am`) are usable. */
    fun privilegedShell(): Boolean = root() || shizuku()
}

// Copyright (C) 2026 Gaultier HUBERT
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.codebfu.hecate.lampad

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import android.os.Process
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Entry point called from the native agent (`HostBridge.call`) on agent
 * worker threads. Each call returns a [BridgeFrame]; exceptions never escape.
 *
 * Method namespaces:
 * - `host.*`: capabilities, package install, reboot, privileged exec;
 * - `desktop.*`: desktop-helper primitives (screenshot, input, apps, windows);
 * - `android.*`: Android-specific commands.
 */
class HostBridge(private val context: Context) {
    companion object {
        private const val TAG = "HecateLampad"
    }

    private val screen = Screen(context)
    private val input = InputController(screen)
    private val installer = PackageInstallerHelper(context)
    private val apps = Apps(context, installer)
    private val ui = UiTree(context, input, apps)
    private val clipboard = Clipboard(context)
    private val unlocker = KeyguardUnlocker(context, RemoteUnlockStore(context))

    /** Called through JNI: `(Ljava/lang/String;Ljava/lang/String;[B)[B`. */
    fun call(method: String, params: String, payload: ByteArray?): ByteArray = try {
        val parsed = if (params.isBlank()) JSONObject() else JSONObject(params)
        val result = dispatch(method, parsed, payload ?: BridgeFrame.EMPTY)
        BridgeFrame.ok(result.json.toString(), result.payload)
    } catch (error: UnsupportedOperation) {
        BridgeFrame.unsupported(error.message ?: method)
    } catch (error: BridgeException) {
        BridgeFrame.failed(error.code, error.message ?: "")
    } catch (error: SecurityException) {
        BridgeFrame.failed("permission_denied", error.message ?: "security exception")
    } catch (error: Throwable) {
        Log.w(TAG, "bridge call $method failed", error)
        BridgeFrame.failed("remote", "${error.javaClass.simpleName}: ${error.message}")
    }

    @Suppress("UNUSED_PARAMETER")
    private fun dispatch(method: String, params: JSONObject, payload: ByteArray): BridgeResult = when (method) {
        // host.*
        "host.capabilities" -> BridgeResult(capabilities())
        "host.package.install" -> BridgeResult(installer.install(File(params.getString("path")), selfUpdate = true))
        "host.reboot" -> reboot()
        "host.shell.privileged" -> privilegedExec(params)
        // desktop.*
        "desktop.info" -> desktopInfo()
        "desktop.screenshot" -> screen.capture(params)
        "desktop.move" -> input.move(params)
        "desktop.click" -> input.click(params)
        "desktop.scroll" -> input.scroll(params)
        "desktop.drag" -> input.drag(params)
        "desktop.type" -> input.type(params)
        "desktop.key" -> input.key(params)
        "desktop.clipboard.get" -> clipboard.get(params)
        "desktop.clipboard.set" -> clipboard.set(params)
        "desktop.app.launch" -> apps.launch(params)
        "desktop.window.list" -> ui.listWindows(params)
        "desktop.window.focus" -> ui.focusWindow(params)
        // android.*
        "android.status" -> BridgeResult(status())
        "android.key" -> input.globalKey(params.getString("key"))
        "android.screen.wake" -> wake()
        "android.screen.unlock" -> unlocker.unlock()
        "android.screen.lock" -> unlocker.lock()
        "android.pinch" -> input.pinch(params)
        "android.gesture" -> input.gesture(params)
        "android.ui.dump" -> ui.dump(params)
        "android.ui.click" -> ui.click(params)
        "android.app.list" -> apps.list(params)
        "android.app.install" -> apps.install(params)
        "android.app.uninstall" -> apps.uninstall(params)
        "android.app.stop" -> apps.stop(params)
        "android.intent.start" -> apps.startIntent(params)
        else -> throw UnsupportedOperation(method)
    }

    private fun guiReady(): Boolean = LampadAccessibilityService.connected() || PrivilegedShell.available()

    fun capabilities(): JSONObject {
        val root = Privileges.root()
        return JSONObject()
            .put("display_backend", "android")
            .put("gui_ready", guiReady())
            .put("root", root)
            .put("shizuku", Privileges.shizuku())
            .put("device_owner", Privileges.deviceOwner(context))
            .put("su_path", if (root) Privileges.suPath() else JSONObject.NULL)
    }

    private fun desktopInfo(): BridgeResult {
        if (!guiReady()) {
            throw BridgeException(
                "no_active_gui_session",
                "enable the Hecate Lampad accessibility service (Settings → Accessibility)",
            )
        }
        val primary = screen.primary()
        val info = JSONObject()
            .put("helper_version", BuildConfig.VERSION_NAME)
            .put("display_backend", "android")
            .put("session_user", "u${Process.myUserHandle().hashCode()}")
            .put("clipboard_supported", true)
            .put("monitors", screen.monitorsJson())
            .put(
                "virtual_desktop",
                JSONObject().put("x", 0).put("y", 0).put("width", primary.width).put("height", primary.height),
            )
            .put("active_sessions", JSONArray())
            .put("accessibility", LampadAccessibilityService.connected())
            .put("input_backend", if (LampadAccessibilityService.connected()) "accessibility" else "shell")
        return BridgeResult(info)
    }

    private fun status(): JSONObject {
        val power = context.getSystemService(PowerManager::class.java)
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val plugged = (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val keyguard = context.getSystemService(android.app.KeyguardManager::class.java)
        return capabilities()
            .put("accessibility", LampadAccessibilityService.connected())
            .put("shizuku_needs_permission", Privileges.shizukuNeedsPermission())
            .put("screen_on", power.isInteractive)
            .put("locked", keyguard.isKeyguardLocked)
            .also { unlocker.putStatus(it) }
            .put("battery_percent", if (level >= 0 && scale > 0) level * 100 / scale else JSONObject.NULL)
            .put("charging", plugged)
            .put("ignoring_battery_optimizations", power.isIgnoringBatteryOptimizations(context.packageName))
            .put("android_release", android.os.Build.VERSION.RELEASE)
            .put("sdk_int", android.os.Build.VERSION.SDK_INT)
            .put("manufacturer", android.os.Build.MANUFACTURER)
            .put("model", android.os.Build.MODEL)
            .put("app_version", BuildConfig.VERSION_NAME)
    }

    private fun wake(): BridgeResult {
        val power = context.getSystemService(PowerManager::class.java)
        if (!power.isInteractive) {
            @Suppress("DEPRECATION")
            val lock = power.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "hecate-lampad:wake",
            )
            lock.acquire(3_000)
        }
        return jsonResult("ok" to true, "screen_on" to true)
    }

    private fun reboot(): BridgeResult {
        if (Privileges.deviceOwner(context)) {
            context.getSystemService(DevicePolicyManager::class.java)
                .reboot(Privileges.adminComponent(context))
            return jsonResult("ok" to true, "method" to "device_owner")
        }
        val mode = PrivilegedShell.requireMode("system.reboot")
        // `svc power reboot` works for the shell uid (Shizuku) and root alike.
        PrivilegedShell.exec(listOf("svc", "power", "reboot"), 20).requireSuccess("svc power reboot")
        return jsonResult("ok" to true, "method" to mode.name.lowercase())
    }

    private fun privilegedExec(params: JSONObject): BridgeResult {
        val argvJson = params.optJSONArray("argv") ?: throw BridgeException("remote", "argv required")
        val argv = (0 until argvJson.length()).map { argvJson.getString(it) }
        if (argv.isEmpty()) throw BridgeException("remote", "argv must not be empty")
        val env = params.optJSONObject("env")?.let { obj -> obj.keys().asSequence().associateWith { obj.getString(it) } }
            ?: emptyMap()
        val cwd = params.optString("cwd").takeIf { it.isNotEmpty() && it != "." }
        val result = PrivilegedShell.exec(argv, params.optLong("timeout_secs", 30), cwd = cwd, env = env)
        val stderr = if (result.timedOut) {
            (result.stderr + "\nprocess timed out after ${params.optLong("timeout_secs", 30)}s").trim()
        } else {
            result.stderr
        }
        return jsonResult("stdout" to result.stdoutText, "stderr" to stderr, "exit_code" to result.exitCode)
    }
}

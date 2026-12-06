// Copyright (C) 2026 Gaultier HUBERT
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.codebfu.hecate.lampad

import android.content.Context
import android.provider.Settings
import android.util.Log
import org.json.JSONObject
import java.io.File

/** Locations of the agent state in the app's private storage. */
class AgentPaths(context: Context) {
    private val dir = File(context.filesDir, "lampad").apply { mkdirs() }
    val config = File(dir, "config.toml")
    val key = File(dir, "agent.key")
    val status = File(File(context.noBackupFilesDir, "runtime").apply { mkdirs() }, "status.json")

    fun enrolled(): Boolean = config.isFile && key.isFile
}

/** JNI surface of `libhecate_lampad_android.so` (see `src/lib.rs`). */
object NativeAgent {
    private const val TAG = "HecateLampad"

    @Volatile private var loaded = false

    @JvmStatic private external fun nativeInit(bridge: Any, cacheDir: String, hostname: String, logFilter: String): Boolean
    @JvmStatic private external fun nativeStart(config: String, key: String, status: String): Boolean
    @JvmStatic private external fun nativeStop(): Boolean
    @JvmStatic private external fun nativeIsRunning(): Boolean
    @JvmStatic private external fun nativeEnroll(serverUrl: String, token: String, tagsCsv: String, config: String, key: String): String
    @JvmStatic private external fun nativeStatus(config: String, key: String, status: String): String
    @JvmStatic private external fun nativeForget(config: String, key: String, status: String): String
    @JvmStatic private external fun nativeInvalidateCapabilities()
    @JvmStatic private external fun nativeVersion(): String
    @JvmStatic private external fun nativeDebugCall(method: String, params: String, payloadOut: String): String

    /** Debug builds: one call through the native host bridge (see DebugBridgeReceiver). */
    fun debugCall(method: String, params: String, payloadOut: String): String =
        nativeDebugCall(method, params, payloadOut)

    /** Load the library and register the host bridge (idempotent). */
    @Synchronized
    fun init(context: Context) {
        if (loaded) return
        System.loadLibrary("hecate_lampad_android")
        val app = context.applicationContext
        nativeInit(HostBridge(app), app.cacheDir.absolutePath, deviceName(app), "info")
        loaded = true
        Log.i(TAG, "native agent ${nativeVersion()} loaded")
    }

    /** Hostname reported to Hecate: the user-visible device name, sanitized. */
    fun deviceName(context: Context): String {
        val name = Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
            ?.takeIf { it.isNotBlank() }
            ?: "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}"
        return name.trim().replace(Regex("[^A-Za-z0-9._-]+"), "-").trim('-').take(63).ifEmpty { "android" }
    }

    fun start(paths: AgentPaths): Boolean = nativeStart(paths.config.path, paths.key.path, paths.status.path)

    fun stop(): Boolean = loaded && nativeStop()

    fun isRunning(): Boolean = loaded && nativeIsRunning()

    /** Blocking network call: run off the main thread. Throws on failure. */
    fun enroll(paths: AgentPaths, serverUrl: String, token: String, tags: String): JSONObject =
        JSONObject(nativeEnroll(serverUrl, token, tags, paths.config.path, paths.key.path))

    /** Blocking (contacts the server): run off the main thread. */
    fun status(paths: AgentPaths): JSONObject =
        JSONObject(nativeStatus(paths.config.path, paths.key.path, paths.status.path))

    fun forget(paths: AgentPaths): JSONObject =
        JSONObject(nativeForget(paths.config.path, paths.key.path, paths.status.path))

    fun invalidateCapabilities() {
        if (loaded) nativeInvalidateCapabilities()
    }

    fun version(): String = if (loaded) nativeVersion() else BuildConfig.VERSION_NAME
}

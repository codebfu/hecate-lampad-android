// Copyright (C) 2026 Gaultier HUBERT
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.codebfu.hecate.lampad

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Package listing, launching and lifecycle (`desktop.app.launch`, `android.app.*`, intents). */
class Apps(private val context: Context, private val installer: PackageInstallerHelper) {
    private val pm: PackageManager get() = context.packageManager

    /** Resolve a package name, `package/.Activity` component, or launcher label. */
    private fun launchIntentFor(app: String): Intent {
        if (app.contains('/')) {
            val component = ComponentName.unflattenFromString(app)
                ?: throw BridgeException("not_found", "invalid component: $app")
            return Intent(Intent.ACTION_MAIN).setComponent(component)
        }
        pm.getLaunchIntentForPackage(app)?.let { return it }
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val match = pm.queryIntentActivities(launcher, 0).firstOrNull {
            it.loadLabel(pm).toString().equals(app, ignoreCase = true)
        } ?: throw BridgeException("not_found", "no launchable app matches '$app'")
        return pm.getLaunchIntentForPackage(match.activityInfo.packageName)
            ?: Intent(Intent.ACTION_MAIN).setClassName(match.activityInfo.packageName, match.activityInfo.name)
    }

    /** `desktop.app.launch` (`app`, optional `args[0]` as data URI, `wait_window_ms`). */
    fun launch(params: JSONObject): BridgeResult {
        val app = params.optString("app").trim()
        if (app.isEmpty()) throw BridgeException("remote", "app required")
        val intent = launchIntentFor(app).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        params.optJSONArray("args")?.optString(0)?.takeIf { it.isNotEmpty() }?.let {
            intent.data = Uri.parse(it)
        }
        startActivity(intent)
        val packageName = intent.component?.packageName ?: intent.`package` ?: app
        val detail = JSONObject().put("package", packageName)
        val waitMs = params.optLong("wait_window_ms", 0)
        if (waitMs <= 0) {
            return BridgeResult(JSONObject().put("launched", true).put("window", JSONObject.NULL).put("detail", detail))
        }
        val deadline = System.currentTimeMillis() + waitMs.coerceAtMost(120_000)
        while (System.currentTimeMillis() < deadline) {
            val root = LampadAccessibilityService.instance?.activeRoot()
            if (root?.packageName?.toString() == packageName) {
                val window = JSONObject().put("app", packageName).put("focused", true)
                return BridgeResult(JSONObject().put("launched", true).put("window", window).put("detail", detail))
            }
            Thread.sleep(200)
        }
        return BridgeResult(JSONObject().put("launched", true).put("window", JSONObject.NULL).put("detail", detail))
    }

    private fun startActivity(intent: Intent) {
        try {
            context.startActivity(intent)
        } catch (error: android.content.ActivityNotFoundException) {
            throw BridgeException("not_found", "no activity handles the intent: ${error.message}")
        } catch (error: SecurityException) {
            throw BridgeException("permission_denied", "cannot start activity: ${error.message}")
        }
    }

    /** `android.app.list` */
    fun list(params: JSONObject): BridgeResult {
        val includeSystem = params.optBoolean("include_system", false)
        val launchableOnly = params.optBoolean("launchable_only", false)
        val apps = JSONArray()
        @Suppress("DEPRECATION")
        val packages = pm.getInstalledPackages(0)
        for (info in packages.sortedBy { it.packageName }) {
            val appInfo = info.applicationInfo ?: continue
            val system = appInfo.flags and ApplicationInfo.FLAG_SYSTEM != 0
            if (system && !includeSystem) continue
            val launchable = pm.getLaunchIntentForPackage(info.packageName) != null
            if (launchableOnly && !launchable) continue
            apps.put(
                JSONObject()
                    .put("package", info.packageName)
                    .put("label", appInfo.loadLabel(pm).toString())
                    .put("version_name", info.versionName ?: "")
                    .put("version_code", info.longVersionCode)
                    .put("system", system)
                    .put("enabled", appInfo.enabled)
                    .put("launchable", launchable),
            )
        }
        return BridgeResult(JSONObject().put("apps", apps).put("count", apps.length()))
    }

    /** `android.app.install` */
    fun install(params: JSONObject): BridgeResult {
        val file = File(params.optString("path"))
        if (!file.isFile) throw BridgeException("not_found", "APK not found: ${file.path}")
        return BridgeResult(installer.install(file, selfUpdate = false))
    }

    /** `android.app.uninstall` */
    fun uninstall(params: JSONObject): BridgeResult {
        val packageName = params.optString("package").trim()
        if (packageName.isEmpty()) throw BridgeException("remote", "package required")
        if (packageName == context.packageName) {
            throw BridgeException("permission_denied", "refusing to uninstall the agent itself")
        }
        return BridgeResult(installer.uninstall(packageName))
    }

    /** `android.app.stop` */
    fun stop(params: JSONObject): BridgeResult {
        val packageName = params.optString("package").trim()
        if (packageName.isEmpty()) throw BridgeException("remote", "package required")
        PrivilegedShell.exec(listOf("am", "force-stop", packageName)).requireSuccess("am force-stop")
        return jsonResult("ok" to true, "package" to packageName)
    }

    /** `android.intent.start` */
    fun startIntent(params: JSONObject): BridgeResult {
        val intent = Intent()
        params.optString("action").takeIf { it.isNotEmpty() }?.let { intent.action = it }
        val data = params.optString("data").takeIf { it.isNotEmpty() }?.let(Uri::parse)
        val mime = params.optString("mime_type").takeIf { it.isNotEmpty() }
        when {
            data != null && mime != null -> intent.setDataAndType(data, mime)
            data != null -> intent.data = data
            mime != null -> intent.type = mime
        }
        params.optString("package").takeIf { it.isNotEmpty() }?.let { intent.`package` = it }
        params.optString("component").takeIf { it.isNotEmpty() }?.let {
            intent.component = ComponentName.unflattenFromString(it)
                ?: throw BridgeException("remote", "invalid component: $it")
        }
        params.optJSONArray("categories")?.let { array ->
            for (i in 0 until array.length()) intent.addCategory(array.getString(i))
        }
        params.optJSONObject("extras")?.let { extras ->
            for (key in extras.keys()) {
                when (val value = extras.get(key)) {
                    is Boolean -> intent.putExtra(key, value)
                    is Int -> intent.putExtra(key, value)
                    is Long -> intent.putExtra(key, value)
                    is Double -> intent.putExtra(key, value)
                    else -> intent.putExtra(key, value.toString())
                }
            }
        }
        if (intent.action == null && intent.component == null && intent.`package` == null) {
            throw BridgeException("remote", "action, component or package is required")
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(intent)
        return jsonResult("ok" to true, "intent" to intent.toUri(0))
    }
}

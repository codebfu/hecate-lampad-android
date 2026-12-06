// Copyright (C) 2026 Gaultier HUBERT
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.codebfu.hecate.lampad

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import org.json.JSONArray
import org.json.JSONObject

/** Windows (`desktop.window.*`) and accessibility node tree (`android.ui.*`). */
class UiTree(private val context: Context, private val input: InputController, private val apps: Apps) {

    private fun rectJson(rect: Rect) = JSONObject()
        .put("x", rect.left).put("y", rect.top).put("width", rect.width()).put("height", rect.height())

    private fun windowType(type: Int) = when (type) {
        AccessibilityWindowInfo.TYPE_APPLICATION -> "application"
        AccessibilityWindowInfo.TYPE_INPUT_METHOD -> "input_method"
        AccessibilityWindowInfo.TYPE_SYSTEM -> "system"
        AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> "accessibility_overlay"
        AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER -> "split_screen_divider"
        else -> "other"
    }

    private fun appLabel(packageName: String): String = try {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
    } catch (_: PackageManager.NameNotFoundException) {
        packageName
    }

    /** `desktop.window.list`: `{windows: [{id, title, app, focused, type, bounds, display_id}]}`. */
    fun listWindows(params: JSONObject): BridgeResult {
        val service = LampadAccessibilityService.require()
        val includeHidden = params.optBoolean("include_hidden", false)
        val windows = JSONArray()
        for (window in service.interactiveWindows()) {
            val type = windowType(window.type)
            if (!includeHidden && type == "accessibility_overlay") continue
            val root = window.root
            val packageName = root?.packageName?.toString().orEmpty()
            val bounds = Rect().also { window.getBoundsInScreen(it) }
            windows.put(
                JSONObject()
                    .put("id", "w${window.id}")
                    .put("title", window.title?.toString() ?: appLabel(packageName))
                    .put("app", packageName)
                    .put("app_label", if (packageName.isEmpty()) "" else appLabel(packageName))
                    .put("focused", window.isFocused || window.isActive)
                    .put("type", type)
                    .put("layer", window.layer)
                    .put("display_id", window.displayId)
                    .put("bounds", rectJson(bounds)),
            )
        }
        return BridgeResult(JSONObject().put("windows", windows))
    }

    /** `desktop.window.focus`: bring the window's app to the foreground. */
    fun focusWindow(params: JSONObject): BridgeResult {
        val listed = listWindows(JSONObject().put("include_hidden", true)).json as JSONObject
        val windows = listed.getJSONArray("windows")
        val match = (0 until windows.length()).map { windows.getJSONObject(it) }.firstOrNull { window ->
            when {
                params.optString("id").isNotEmpty() -> window.optString("id") == params.optString("id")
                params.optString("title").isNotEmpty() ->
                    window.optString("title").contains(params.optString("title"), ignoreCase = true)
                params.optString("app").isNotEmpty() ->
                    window.optString("app").contains(params.optString("app"), ignoreCase = true) ||
                        window.optString("app_label").contains(params.optString("app"), ignoreCase = true)
                else -> false
            }
        }
        val packageName = match?.optString("app")?.takeIf { it.isNotEmpty() }
            ?: params.optString("app").takeIf { it.isNotEmpty() }
            ?: throw BridgeException("not_found", "no window matched id/title/app")
        apps.launch(JSONObject().put("app", packageName))
        return BridgeResult(JSONObject().put("ok", true).put("window", match ?: JSONObject.NULL))
    }

    /** `android.ui.dump`: flattened node list of the active window. */
    fun dump(params: JSONObject): BridgeResult {
        val service = LampadAccessibilityService.require()
        val root = service.activeRoot() ?: throw BridgeException("no_active_gui_session", "no active window")
        val includeInvisible = params.optBoolean("include_invisible", false)
        val maxNodes = params.optInt("max_nodes", 500).coerceIn(1, 5000)
        val nodes = JSONArray()
        var truncated = false
        fun visit(node: AccessibilityNodeInfo, depth: Int, parent: Int) {
            if (nodes.length() >= maxNodes) {
                truncated = true
                return
            }
            if (!includeInvisible && !node.isVisibleToUser) return
            val index = nodes.length()
            val bounds = Rect().also { node.getBoundsInScreen(it) }
            val entry = JSONObject()
                .put("index", index)
                .put("parent", parent)
                .put("depth", depth)
                .put("class", node.className?.toString()?.substringAfterLast('.') ?: "")
                .put("bounds", rectJson(bounds))
            node.text?.takeIf { it.isNotEmpty() && !node.isPassword }?.let { entry.put("text", it.toString()) }
            node.contentDescription?.takeIf { it.isNotEmpty() }?.let { entry.put("content_desc", it.toString()) }
            node.viewIdResourceName?.let { entry.put("resource_id", it) }
            node.hintText?.takeIf { it.isNotEmpty() }?.let { entry.put("hint", it.toString()) }
            if (node.isClickable) entry.put("clickable", true)
            if (node.isLongClickable) entry.put("long_clickable", true)
            if (node.isEditable) entry.put("editable", true)
            if (node.isScrollable) entry.put("scrollable", true)
            if (node.isCheckable) entry.put("checked", node.isChecked)
            if (node.isFocused) entry.put("focused", true)
            if (node.isSelected) entry.put("selected", true)
            if (!node.isEnabled) entry.put("enabled", false)
            if (node.isPassword) entry.put("password", true)
            nodes.put(entry)
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { visit(it, depth + 1, index) }
            }
        }
        visit(root, 0, -1)
        return BridgeResult(
            JSONObject()
                .put("package", root.packageName?.toString() ?: "")
                .put("nodes", nodes)
                .put("truncated", truncated),
        )
    }

    /** `android.ui.click`: click a node found by text / resource id / content description. */
    fun click(params: JSONObject): BridgeResult {
        val service = LampadAccessibilityService.require()
        val root = service.activeRoot() ?: throw BridgeException("no_active_gui_session", "no active window")
        val text = params.optString("text")
        val resourceId = params.optString("resource_id")
        val description = params.optString("content_desc")
        if (text.isEmpty() && resourceId.isEmpty() && description.isEmpty()) {
            throw BridgeException("remote", "one of text, resource_id or content_desc is required")
        }
        val contains = params.optBoolean("contains", false)
        fun matches(value: CharSequence?, needle: String): Boolean {
            if (needle.isEmpty()) return true
            val hay = value?.toString() ?: return false
            return if (contains) hay.contains(needle, ignoreCase = true) else hay == needle
        }
        val found = mutableListOf<AccessibilityNodeInfo>()
        fun visit(node: AccessibilityNodeInfo) {
            if (node.isVisibleToUser &&
                matches(node.text, text) &&
                matches(node.contentDescription, description) &&
                (resourceId.isEmpty() || node.viewIdResourceName == resourceId)
            ) {
                found += node
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let { visit(it) }
        }
        visit(root)
        val index = params.optInt("index", 0)
        val node = found.getOrNull(index)
            ?: throw BridgeException("not_found", "no element matched (${found.size} candidates)")
        val longPress = params.optBoolean("long_press", false)
        val action = if (longPress) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
        var target: AccessibilityNodeInfo? = node
        while (target != null && !(if (longPress) target.isLongClickable else target.isClickable)) {
            target = target.parent
        }
        val bounds = Rect().also { node.getBoundsInScreen(it) }
        val method = if (target != null && target.performAction(action)) {
            "action"
        } else {
            input.tap(bounds.exactCenterX(), bounds.exactCenterY(), if (longPress) 700 else 60)
            "tap"
        }
        return BridgeResult(
            JSONObject()
                .put("ok", true)
                .put("method", method)
                .put("matches", found.size)
                .put("bounds", rectJson(bounds)),
        )
    }
}

// Copyright (C) 2026 Gaultier HUBERT
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.codebfu.hecate.lampad

import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * Touch/keyboard injection with desktop semantics. Uses accessibility
 * gestures when available and `input` through root/Shizuku otherwise.
 */
class InputController(private val screen: Screen) {
    @Volatile private var pointerX = 0f
    @Volatile private var pointerY = 0f

    private fun service(): LampadAccessibilityService? = LampadAccessibilityService.instance

    /** Fail with `no_active_gui_session` when neither accessibility nor a privileged shell exists. */
    private fun requireBackend() {
        if (service() == null && !PrivilegedShell.available()) {
            LampadAccessibilityService.require()
        }
    }

    private fun coords(params: JSONObject): Pair<Float, Float> {
        val x = if (params.has("x")) params.getDouble("x").toFloat() else pointerX
        val y = if (params.has("y")) params.getDouble("y").toFloat() else pointerY
        return x to y
    }

    /** Touchscreens have no hover: remember the pointer for later clicks. */
    fun move(params: JSONObject): BridgeResult {
        val (x, y) = if (params.optBoolean("relative", false)) {
            (pointerX + params.optDouble("x", 0.0).toFloat()) to (pointerY + params.optDouble("y", 0.0).toFloat())
        } else {
            coords(params)
        }
        pointerX = x
        pointerY = y
        return jsonResult("ok" to true, "x" to x.roundToInt(), "y" to y.roundToInt(), "relative" to params.optBoolean("relative", false))
    }

    fun click(params: JSONObject): BridgeResult {
        requireBackend()
        val (x, y) = coords(params)
        pointerX = x
        pointerY = y
        val count = params.optInt("count", 1).coerceIn(1, 3)
        val button = params.optString("button", "left")
        when (button) {
            "left" -> repeat(count) { index ->
                tap(x, y, 60)
                if (index < count - 1) Thread.sleep(80)
            }
            // Desktop right-click ≈ touch long-press (context menu).
            "right" -> tap(x, y, 700)
            else -> throw BridgeException("display_unsupported", "button '$button' has no touch equivalent")
        }
        return jsonResult("ok" to true, "x" to x.roundToInt(), "y" to y.roundToInt(), "count" to count, "button" to button)
    }

    fun scroll(params: JSONObject): BridgeResult {
        requireBackend()
        val (x, y) = coords(params)
        val dy = if (params.has("dy")) params.getInt("dy") else params.optInt("delta", 0)
        val dx = params.optInt("dx", 0)
        if (dx == 0 && dy == 0) return jsonResult("ok" to true, "x" to x.roundToInt(), "y" to y.roundToInt(), "dx" to 0, "dy" to 0)
        val display = screen.primary()
        // One wheel notch ≈ 1/12 of the screen; positive dy scrolls content down
        // (finger moves up), matching desktop wheel semantics.
        val stepX = display.width / 12f
        val stepY = display.height / 12f
        val toX = (x - dx * stepX).coerceIn(1f, display.width - 1f)
        val toY = (y - dy * stepY).coerceIn(1f, display.height - 1f)
        swipe(x, y, toX, toY, 300)
        return jsonResult("ok" to true, "x" to x.roundToInt(), "y" to y.roundToInt(), "dx" to dx, "dy" to dy)
    }

    fun drag(params: JSONObject): BridgeResult {
        requireBackend()
        val from = params.optJSONObject("from") ?: throw BridgeException("remote", "from required")
        val to = params.optJSONObject("to") ?: throw BridgeException("remote", "to required")
        val x0 = from.getDouble("x").toFloat()
        val y0 = from.getDouble("y").toFloat()
        val x1 = to.getDouble("x").toFloat()
        val y1 = to.getDouble("y").toFloat()
        val duration = params.optLong("duration_ms", 500).coerceIn(50, 10_000)
        swipe(x0, y0, x1, y1, duration)
        pointerX = x1
        pointerY = y1
        return jsonResult("ok" to true, "from" to JSONObject().put("x", x0).put("y", y0), "to" to JSONObject().put("x", x1).put("y", y1))
    }

    /** `android.pinch`: two fingers moving symmetrically around a point. */
    fun pinch(params: JSONObject): BridgeResult {
        val service = requireMultiTouch()
        val display = displayOf(params)
        val cx = if (params.has("x")) params.getDouble("x").toFloat() else display.width / 2f
        val cy = if (params.has("y")) params.getDouble("y").toFloat() else display.height / 2f
        val strokes = invalidParams {
            MultiTouch.pinch(
                cx,
                cy,
                params.getDouble("start_distance").toFloat(),
                params.getDouble("end_distance").toFloat(),
                params.optDouble("angle", 0.0),
                params.optLong("duration_ms", MultiTouch.DEFAULT_PINCH_MS),
            )
        }
        val (onScreen, clamped) = MultiTouch.clamp(strokes, display.width, display.height)
        service.gesture(onScreen, display.id)
        val zoom = when {
            params.getDouble("end_distance") > params.getDouble("start_distance") -> "in"
            params.getDouble("end_distance") < params.getDouble("start_distance") -> "out"
            else -> "none"
        }
        return jsonResult("ok" to true, "x" to cx.roundToInt(), "y" to cy.roundToInt(), "zoom" to zoom, "clamped" to clamped)
    }

    /** `android.gesture`: up to 10 simultaneous finger strokes. */
    fun gesture(params: JSONObject): BridgeResult {
        val service = requireMultiTouch()
        val display = displayOf(params)
        val strokes = invalidParams { MultiTouch.parseGesture(params) }
        val (onScreen, clamped) = MultiTouch.clamp(strokes, display.width, display.height)
        service.gesture(onScreen, display.id)
        return jsonResult(
            "ok" to true,
            "fingers" to onScreen.size,
            "duration_ms" to onScreen.maxOf { it.startMs + it.durationMs },
            "clamped" to clamped,
        )
    }

    /** Multi-touch only exists through accessibility gestures (`input` is single-pointer). */
    private fun requireMultiTouch(): LampadAccessibilityService = service()
        ?: throw BridgeException(
            "no_active_gui_session",
            "multi-touch gestures need the Hecate Lampad accessibility service (Settings → Accessibility)",
        )

    private fun displayOf(params: JSONObject): Screen.DisplayInfo {
        val id = params.optInt("display", android.view.Display.DEFAULT_DISPLAY)
        return screen.displays().firstOrNull { it.id == id } ?: throw BridgeException("not_found", "invalid display $id")
    }

    private fun <T> invalidParams(block: () -> T): T = try {
        block()
    } catch (error: IllegalArgumentException) {
        throw BridgeException("remote", error.message ?: "invalid parameters")
    } catch (error: org.json.JSONException) {
        throw BridgeException("remote", error.message ?: "invalid parameters")
    }

    fun type(params: JSONObject): BridgeResult {
        val text = params.optString("text", "")
        if (text.isEmpty()) throw BridgeException("remote", "text required")
        val node = service()?.focusedInput()
        if (node != null && node.isEditable) {
            val current = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
            val start = node.textSelectionStart.takeIf { it in 0..current.length } ?: current.length
            val end = node.textSelectionEnd.takeIf { it in start..current.length } ?: start
            val updated = current.substring(0, start) + text + current.substring(end)
            setText(node, updated, start + text.length)
            return jsonResult("ok" to true, "chars" to text.length, "method" to "accessibility")
        }
        if (PrivilegedShell.available()) {
            PrivilegedShell.exec(listOf("input", "text", ShellQuote.inputText(text))).requireSuccess("input text")
            return jsonResult("ok" to true, "chars" to text.length, "method" to "input")
        }
        throw BridgeException("no_active_gui_session", "no focused text field (tap one first)")
    }

    fun key(params: JSONObject): BridgeResult {
        val key = params.optString("key", "")
        val modifiers = params.optJSONArray("modifiers")?.let { array ->
            (0 until array.length()).map { array.getString(it) }
        } ?: emptyList()
        val action = params.optString("action", "tap")
        if (action == "release") {
            // Key presses are atomic on Android; the matching release is a no-op.
            return jsonResult("ok" to true, "key" to key, "action" to action)
        }
        val candidates = KeyMapping.resolve(key, modifiers)
        var lastError: BridgeException? = null
        for (candidate in candidates) {
            try {
                perform(candidate)
                return jsonResult("ok" to true, "key" to key, "action" to action, "method" to candidate.javaClass.simpleName.lowercase())
            } catch (error: BridgeException) {
                lastError = error
            }
        }
        throw lastError ?: BridgeException("display_unsupported", "unsupported key: $key")
    }

    /** `android.key`: global navigation actions. */
    fun globalKey(name: String): BridgeResult {
        val action = KeyMapping.GLOBAL_KEYS[name] ?: throw BridgeException("remote", "unknown key: $name")
        val service = service()
        if (service != null) {
            service.global(action)
        } else {
            val keycode = when (name) {
                "back" -> "KEYCODE_BACK"
                "home" -> "KEYCODE_HOME"
                "recents" -> "KEYCODE_APP_SWITCH"
                "notifications" -> "KEYCODE_NOTIFICATION"
                "lock_screen" -> "KEYCODE_SLEEP"
                else -> throw BridgeException(
                    "no_active_gui_session",
                    "$name requires the Hecate Lampad accessibility service",
                )
            }
            PrivilegedShell.requireMode("android.key without accessibility")
            PrivilegedShell.exec(listOf("input", "keyevent", keycode)).requireSuccess("input keyevent")
        }
        return jsonResult("ok" to true, "key" to name)
    }

    private fun perform(action: KeyMapping.Action) {
        when (action) {
            is KeyMapping.Action.Global -> LampadAccessibilityService.require().global(action.action)
            is KeyMapping.Action.Edit -> edit(action.op)
            is KeyMapping.Action.KeyEvent -> {
                PrivilegedShell.requireMode("key events")
                val argv = if (action.meta.isEmpty()) {
                    listOf("input", "keyevent", action.keycode)
                } else {
                    listOf("input", "keycombination") + action.meta + action.keycode
                }
                PrivilegedShell.exec(argv).requireSuccess("input ${argv[1]}")
            }
        }
    }

    private fun edit(op: KeyMapping.EditOp) {
        val node = LampadAccessibilityService.require().focusedInput()
            ?: throw BridgeException("no_active_gui_session", "no focused input field")
        val ok = when (op) {
            KeyMapping.EditOp.ENTER ->
                node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            KeyMapping.EditOp.BACKSPACE -> {
                val current = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
                val start = node.textSelectionStart.takeIf { it in 0..current.length } ?: current.length
                val end = node.textSelectionEnd.takeIf { it in start..current.length } ?: start
                when {
                    end > start -> setText(node, current.removeRange(start, end), start)
                    start > 0 -> setText(node, current.removeRange(start - 1, start), start - 1)
                }
                true
            }
            KeyMapping.EditOp.SELECT_ALL -> node.performAction(
                AccessibilityNodeInfo.ACTION_SET_SELECTION,
                Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, node.text?.length ?: 0)
                },
            )
            KeyMapping.EditOp.COPY -> node.performAction(AccessibilityNodeInfo.ACTION_COPY)
            KeyMapping.EditOp.CUT -> node.performAction(AccessibilityNodeInfo.ACTION_CUT)
            KeyMapping.EditOp.PASTE -> node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        }
        if (!ok) throw BridgeException("remote", "edit action $op failed")
    }

    private fun setText(node: AccessibilityNodeInfo, text: String, cursor: Int) {
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            throw BridgeException("remote", "focused field rejected text input")
        }
        node.performAction(
            AccessibilityNodeInfo.ACTION_SET_SELECTION,
            Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, cursor)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, cursor)
            },
        )
    }

    fun tap(x: Float, y: Float, durationMs: Long) {
        val service = service()
        if (service != null) {
            service.tap(x, y, durationMs)
            return
        }
        val (ix, iy) = x.roundToInt().toString() to y.roundToInt().toString()
        val argv = if (durationMs >= 500) {
            listOf("input", "swipe", ix, iy, ix, iy, durationMs.toString())
        } else {
            listOf("input", "tap", ix, iy)
        }
        PrivilegedShell.exec(argv).requireSuccess("input ${argv[1]}")
    }

    fun swipe(x0: Float, y0: Float, x1: Float, y1: Float, durationMs: Long) {
        val service = service()
        if (service != null) {
            service.stroke(listOf(x0 to y0, x1 to y1), durationMs)
            return
        }
        PrivilegedShell.exec(
            listOf(
                "input", "swipe",
                x0.roundToInt().toString(), y0.roundToInt().toString(),
                x1.roundToInt().toString(), y1.roundToInt().toString(),
                durationMs.toString(),
            ),
        ).requireSuccess("input swipe")
    }
}

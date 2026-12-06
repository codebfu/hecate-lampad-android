// Copyright (C) 2026 Gaultier HUBERT
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.codebfu.hecate.lampad

/**
 * Maps desktop-style key names (`desktop.key`) to Android actions.
 *
 * Accessibility can only perform global actions and node actions (IME enter,
 * clipboard, selection); arbitrary key codes need `input keyevent` (root/Shizuku).
 */
object KeyMapping {
    sealed class Action {
        /** `AccessibilityService.performGlobalAction` id. */
        data class Global(val action: Int) : Action()
        /** Editing action on the focused input node. */
        data class Edit(val op: EditOp) : Action()
        /** `input keyevent <name>` (requires root or Shizuku). */
        data class KeyEvent(val keycode: String, val meta: List<String> = emptyList()) : Action()
    }

    enum class EditOp { ENTER, BACKSPACE, SELECT_ALL, COPY, CUT, PASTE }

    // AccessibilityService.GLOBAL_ACTION_* values (stable public API constants).
    const val GLOBAL_BACK = 1
    const val GLOBAL_HOME = 2
    const val GLOBAL_RECENTS = 3
    const val GLOBAL_NOTIFICATIONS = 4
    const val GLOBAL_QUICK_SETTINGS = 5
    const val GLOBAL_POWER_DIALOG = 6
    const val GLOBAL_SPLIT_SCREEN = 7
    const val GLOBAL_LOCK_SCREEN = 8

    /** `android.key` names. */
    val GLOBAL_KEYS = mapOf(
        "back" to GLOBAL_BACK,
        "home" to GLOBAL_HOME,
        "recents" to GLOBAL_RECENTS,
        "notifications" to GLOBAL_NOTIFICATIONS,
        "quick_settings" to GLOBAL_QUICK_SETTINGS,
        "power_dialog" to GLOBAL_POWER_DIALOG,
        "split_screen" to GLOBAL_SPLIT_SCREEN,
        "lock_screen" to GLOBAL_LOCK_SCREEN,
    )

    private val KEYCODES = mapOf(
        "enter" to "KEYCODE_ENTER", "return" to "KEYCODE_ENTER",
        "backspace" to "KEYCODE_DEL", "delete" to "KEYCODE_FORWARD_DEL",
        "tab" to "KEYCODE_TAB", "space" to "KEYCODE_SPACE",
        "escape" to "KEYCODE_ESCAPE", "esc" to "KEYCODE_ESCAPE",
        "up" to "KEYCODE_DPAD_UP", "down" to "KEYCODE_DPAD_DOWN",
        "left" to "KEYCODE_DPAD_LEFT", "right" to "KEYCODE_DPAD_RIGHT",
        "home" to "KEYCODE_MOVE_HOME", "end" to "KEYCODE_MOVE_END",
        "pageup" to "KEYCODE_PAGE_UP", "pagedown" to "KEYCODE_PAGE_DOWN",
        "back" to "KEYCODE_BACK", "menu" to "KEYCODE_MENU",
        "power" to "KEYCODE_POWER", "wakeup" to "KEYCODE_WAKEUP", "sleep" to "KEYCODE_SLEEP",
        "volumeup" to "KEYCODE_VOLUME_UP", "volumedown" to "KEYCODE_VOLUME_DOWN",
        "volumemute" to "KEYCODE_VOLUME_MUTE", "camera" to "KEYCODE_CAMERA",
        "search" to "KEYCODE_SEARCH", "appswitch" to "KEYCODE_APP_SWITCH",
    )

    private val MODIFIER_ALIASES = mapOf(
        "ctrl" to "ctrl", "control" to "ctrl", "cmd" to "ctrl", "meta" to "meta", "super" to "meta",
        "win" to "meta", "shift" to "shift", "alt" to "alt", "option" to "alt",
    )

    private val META_FLAGS = mapOf(
        "ctrl" to "KEYCODE_CTRL_LEFT", "shift" to "KEYCODE_SHIFT_LEFT",
        "alt" to "KEYCODE_ALT_LEFT", "meta" to "KEYCODE_META_LEFT",
    )

    /** Split `ctrl+shift+a` style names and merge explicit modifiers. */
    fun parse(key: String, modifiers: List<String>): Pair<String, Set<String>> {
        val parts = key.split('+').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) throw BridgeException("remote", "key required")
        val mods = (parts.dropLast(1) + modifiers.map { it.trim().lowercase() })
            .map { MODIFIER_ALIASES[it] ?: throw BridgeException("remote", "unknown modifier: $it") }
            .toSet()
        val name = normalize(parts.last())
        return name to mods
    }

    private fun normalize(name: String): String = when (name) {
        "page_up", "page-up" -> "pageup"
        "page_down", "page-down" -> "pagedown"
        "arrowup", "arrow_up" -> "up"
        "arrowdown", "arrow_down" -> "down"
        "arrowleft", "arrow_left" -> "left"
        "arrowright", "arrow_right" -> "right"
        "del" -> "delete"
        else -> name
    }

    /**
     * Ordered candidate actions; callers use the first one they can perform
     * (accessibility first, key events when a privileged shell exists).
     */
    fun resolve(key: String, modifiers: List<String> = emptyList()): List<Action> {
        val (name, mods) = parse(key, modifiers)
        val actions = mutableListOf<Action>()
        if (mods == setOf("ctrl")) {
            when (name) {
                "a" -> actions += Action.Edit(EditOp.SELECT_ALL)
                "c" -> actions += Action.Edit(EditOp.COPY)
                "x" -> actions += Action.Edit(EditOp.CUT)
                "v" -> actions += Action.Edit(EditOp.PASTE)
            }
        }
        if (mods.isEmpty()) {
            when (name) {
                "escape", "esc", "back" -> actions += Action.Global(GLOBAL_BACK)
                "home" -> actions += Action.Global(GLOBAL_HOME)
                "enter", "return" -> actions += Action.Edit(EditOp.ENTER)
                "backspace" -> actions += Action.Edit(EditOp.BACKSPACE)
            }
        }
        val keycode = KEYCODES[name] ?: if (name.length == 1 && name[0].isLetterOrDigit()) {
            "KEYCODE_" + name.uppercase()
        } else {
            null
        }
        if (keycode != null) {
            actions += Action.KeyEvent(keycode, mods.sorted().map { META_FLAGS.getValue(it) })
        }
        if (actions.isEmpty()) throw BridgeException("display_unsupported", "unsupported key: $key")
        return actions
    }
}

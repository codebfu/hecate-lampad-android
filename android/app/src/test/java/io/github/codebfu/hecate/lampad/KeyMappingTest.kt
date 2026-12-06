// Copyright (C) 2026 Gaultier HUBERT
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.codebfu.hecate.lampad

import io.github.codebfu.hecate.lampad.KeyMapping.Action
import io.github.codebfu.hecate.lampad.KeyMapping.EditOp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class KeyMappingTest {
    @Test
    fun escapeIsGlobalBackThenKeyEvent() {
        assertEquals(
            listOf(Action.Global(KeyMapping.GLOBAL_BACK), Action.KeyEvent("KEYCODE_ESCAPE")),
            KeyMapping.resolve("Escape"),
        )
    }

    @Test
    fun enterPrefersImeAction() {
        assertEquals(
            listOf(Action.Edit(EditOp.ENTER), Action.KeyEvent("KEYCODE_ENTER")),
            KeyMapping.resolve("Return"),
        )
    }

    @Test
    fun ctrlComboFromStringOrModifiers() {
        val expected = listOf(Action.Edit(EditOp.COPY), Action.KeyEvent("KEYCODE_C", listOf("KEYCODE_CTRL_LEFT")))
        assertEquals(expected, KeyMapping.resolve("ctrl+c"))
        assertEquals(expected, KeyMapping.resolve("c", listOf("Control")))
    }

    @Test
    fun arrowAliasesAndLetters() {
        assertEquals(listOf(Action.KeyEvent("KEYCODE_DPAD_UP")), KeyMapping.resolve("ArrowUp"))
        assertEquals(listOf(Action.KeyEvent("KEYCODE_PAGE_DOWN")), KeyMapping.resolve("page_down"))
        assertEquals(
            listOf(Action.KeyEvent("KEYCODE_A", listOf("KEYCODE_ALT_LEFT", "KEYCODE_SHIFT_LEFT"))),
            KeyMapping.resolve("shift+alt+a"),
        )
    }

    @Test
    fun unknownKeysAndModifiersFail() {
        assertThrows(BridgeException::class.java) { KeyMapping.resolve("f13") }
        assertThrows(BridgeException::class.java) { KeyMapping.resolve("hyper+a") }
        assertThrows(BridgeException::class.java) { KeyMapping.resolve("") }
    }

    @Test
    fun globalKeysCoverAndroidKeyEnum() {
        assertEquals(
            setOf("back", "home", "recents", "notifications", "quick_settings", "power_dialog", "lock_screen", "split_screen"),
            KeyMapping.GLOBAL_KEYS.keys,
        )
    }
}

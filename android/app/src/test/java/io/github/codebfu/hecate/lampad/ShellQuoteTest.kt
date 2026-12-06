// Copyright (C) 2026 Gaultier HUBERT
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.codebfu.hecate.lampad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ShellQuoteTest {
    @Test
    fun quotesOnlyWhenNeeded() {
        assertEquals("pm", ShellQuote.quote("pm"))
        assertEquals("/data/local/tmp/a.apk", ShellQuote.quote("/data/local/tmp/a.apk"))
        assertEquals("''", ShellQuote.quote(""))
        assertEquals("'a b'", ShellQuote.quote("a b"))
        assertEquals("""'it'\''s'""", ShellQuote.quote("it's"))
        assertEquals("input text 'a;b'", ShellQuote.join(listOf("input", "text", "a;b")))
    }

    @Test
    fun encodesInputText() {
        assertEquals("hello%sworld", ShellQuote.inputText("hello world"))
        assertEquals("""a\&b\'c""", ShellQuote.inputText("a&b'c"))
        assertEquals("""100\%""", ShellQuote.inputText("100%"))
    }

    @Test
    fun rejectsNonAsciiInputText() {
        val error = assertThrows(BridgeException::class.java) { ShellQuote.inputText("café") }
        assertEquals("display_unsupported", error.code)
    }
}

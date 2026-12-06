// Copyright (C) 2026 Gaultier HUBERT
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.codebfu.hecate.lampad

/** POSIX shell quoting helpers for `su -c` and the `input` tool. */
object ShellQuote {
    private val SAFE = Regex("^[A-Za-z0-9_./=:,@%+-]+$")

    fun quote(value: String): String =
        if (value.isNotEmpty() && SAFE.matches(value)) value
        else "'" + value.replace("'", "'\\''") + "'"

    fun join(argv: List<String>): String = argv.joinToString(" ") { quote(it) }

    /**
     * Encode text for `input text`: spaces become `%s` and shell/`input`
     * metacharacters are backslash-escaped. Non-ASCII is rejected because
     * `input text` cannot type it.
     */
    fun inputText(text: String): String {
        val out = StringBuilder()
        for (ch in text) {
            when {
                ch == ' ' -> out.append("%s")
                ch.code > 0x7e || ch.code < 0x20 ->
                    throw BridgeException("display_unsupported", "input text cannot type '${ch}' (non-ASCII)")
                ch in "\\'\"`$&|;<>()[]{}*?!~#%" -> out.append('\\').append(ch)
                else -> out.append(ch)
            }
        }
        return out.toString()
    }
}

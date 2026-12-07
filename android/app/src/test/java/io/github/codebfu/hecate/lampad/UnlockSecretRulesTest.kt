// Copyright (C) 2026 Gaultier HUBERT
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.codebfu.hecate.lampad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class UnlockSecretRulesTest {
    private fun pin(value: String, confirmation: String = value) =
        UnlockSecretRules.validate(UnlockSecretType.PIN, value, confirmation)

    private fun password(value: String, confirmation: String = value) =
        UnlockSecretRules.validate(UnlockSecretType.PASSWORD, value, confirmation)

    @Test
    fun acceptsValidPins() {
        assertNull(pin("1234"))
        assertNull(pin("0000000000000000"))
    }

    @Test
    fun rejectsInvalidPins() {
        assertNotNull(pin("123"))
        assertNotNull(pin("12345678901234567"))
        assertNotNull(pin("12a4"))
        assertNotNull(pin("12 34"))
        assertNotNull(pin(""))
    }

    @Test
    fun acceptsValidPasswords() {
        assertNull(password("abcd"))
        assertNull(password("Correct horse battery staple!"))
        assertNull(password("1234"))
    }

    @Test
    fun rejectsInvalidPasswords() {
        assertNotNull(password("abc"))
        assertNotNull(password("a".repeat(65)))
        assertNotNull(password("line\nbreak"))
        assertNotNull(password("carriage\rreturn"))
    }

    @Test
    fun confirmationMustMatch() {
        assertEquals("The two entries do not match.", pin("1234", "1235"))
        assertEquals("The two entries do not match.", password("secret", "Secret"))
    }
}

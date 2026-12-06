// Copyright (C) 2026 Gaultier HUBERT
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.codebfu.hecate.lampad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EnrollmentLinkTest {
    @Test
    fun parsesEncodedLink() {
        val link = EnrollmentLink.parse(
            "hecate-lampad://enroll?server_url=https%3A%2F%2Fhecate.example%3A18443%2F&token=abc%2B123&tags=env%3Aprod",
        )!!
        assertEquals("https://hecate.example:18443", link.serverUrl)
        assertEquals("abc+123", link.token)
        assertEquals("env:prod", link.tags)
    }

    @Test
    fun rejectsOtherSchemesHostsAndMissingFields() {
        assertNull(EnrollmentLink.parse("https://enroll?server_url=https%3A%2F%2Fa&token=t"))
        assertNull(EnrollmentLink.parse("hecate-lampad://other?server_url=https%3A%2F%2Fa&token=t"))
        assertNull(EnrollmentLink.parse("hecate-lampad://enroll?server_url=https%3A%2F%2Fa"))
        assertNull(EnrollmentLink.parse("hecate-lampad://enroll?token=t"))
        assertNull(EnrollmentLink.parse("hecate-lampad://enroll"))
        assertNull(EnrollmentLink.parse("not a uri at all ::"))
    }

    @Test
    fun linksRequireHttps() {
        assertNull(EnrollmentLink.parse("hecate-lampad://enroll?server_url=http%3A%2F%2Fevil&token=t"))
        assertTrue(EnrollmentLink.isAllowedServerUrl("https://h"))
        assertFalse(EnrollmentLink.isAllowedServerUrl("https://"))
        assertFalse(EnrollmentLink.isAllowedServerUrl("javascript:alert(1)"))
    }
}

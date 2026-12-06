// Copyright (C) 2026 Gaultier HUBERT
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.codebfu.hecate.lampad

import java.net.URI
import java.net.URLDecoder

/**
 * Enrollment data carried by the QR code shown in the Hecate UI:
 * `hecate-lampad://enroll?server_url=<url>&token=<token>[&tags=a:b,c:d]`.
 */
data class EnrollmentLink(val serverUrl: String, val token: String, val tags: String = "") {
    companion object {
        const val SCHEME = "hecate-lampad"
        const val HOST = "enroll"

        /** Parse a scanned/opened link; returns null when it is not an enrollment link. */
        fun parse(raw: String): EnrollmentLink? {
            val uri = try {
                URI(raw.trim())
            } catch (_: Exception) {
                return null
            }
            if (!uri.scheme.equals(SCHEME, ignoreCase = true)) return null
            if (!uri.host.equals(HOST, ignoreCase = true)) return null
            val query = parseQuery(uri.rawQuery ?: return null)
            val server = query["server_url"]?.trim().orEmpty()
            val token = query["token"]?.trim().orEmpty()
            if (token.isEmpty() || !isAllowedServerUrl(server)) return null
            return EnrollmentLink(server.trimEnd('/'), token, query["tags"]?.trim().orEmpty())
        }

        /** Only https servers are accepted from links (plain http only for manual entry). */
        fun isAllowedServerUrl(url: String): Boolean {
            val uri = try {
                URI(url)
            } catch (_: Exception) {
                return false
            }
            return uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrEmpty()
        }

        private fun parseQuery(raw: String): Map<String, String> =
            raw.split('&')
                .filter { it.isNotEmpty() }
                .associate { part ->
                    val index = part.indexOf('=')
                    val key = if (index < 0) part else part.substring(0, index)
                    val value = if (index < 0) "" else part.substring(index + 1)
                    decode(key) to decode(value)
                }

        private fun decode(value: String): String = URLDecoder.decode(value, "UTF-8")
    }
}

// Copyright (C) 2026 Gaultier HUBERT
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.codebfu.hecate.lampad

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer

class BridgeFrameTest {
    private fun decode(frame: ByteArray): Triple<Byte, String, ByteArray> {
        val buffer = ByteBuffer.wrap(frame)
        val status = buffer.get()
        val length = buffer.int
        val json = ByteArray(length).also { buffer.get(it) }
        val payload = ByteArray(buffer.remaining()).also { buffer.get(it) }
        return Triple(status, String(json, Charsets.UTF_8), payload)
    }

    @Test
    fun okFrameCarriesJsonAndPayload() {
        val (status, json, payload) = decode(BridgeFrame.ok("""{"w":1}""", byteArrayOf(9, 8)))
        assertEquals(BridgeFrame.STATUS_OK, status)
        assertEquals("""{"w":1}""", json)
        assertArrayEquals(byteArrayOf(9, 8), payload)
    }

    @Test
    fun failedFrameHasCodeAndMessage() {
        val (status, json, payload) = decode(BridgeFrame.failed("permission_denied", "nope é"))
        assertEquals(BridgeFrame.STATUS_FAILED, status)
        val obj = JSONObject(json)
        assertEquals("permission_denied", obj.getString("code"))
        assertEquals("nope é", obj.getString("message"))
        assertEquals(0, payload.size)
    }

    @Test
    fun unsupportedFrame() {
        val (status, json, _) = decode(BridgeFrame.unsupported("desktop.window.focus"))
        assertEquals(BridgeFrame.STATUS_UNSUPPORTED, status)
        assertEquals("desktop.window.focus", JSONObject(json).getString("message"))
    }
}

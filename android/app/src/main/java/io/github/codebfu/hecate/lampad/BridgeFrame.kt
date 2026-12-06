// Copyright (C) 2026 Gaultier HUBERT
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.codebfu.hecate.lampad

import org.json.JSONObject
import java.nio.ByteBuffer

/**
 * Binary response frame returned to the native library (see `src/frame.rs`).
 *
 * Layout: `status: u8 | json_len: u32 BE | json (UTF-8) | payload bytes`.
 */
object BridgeFrame {
    const val STATUS_OK: Byte = 0
    const val STATUS_FAILED: Byte = 1
    const val STATUS_UNSUPPORTED: Byte = 2

    val EMPTY = ByteArray(0)

    fun ok(json: String, payload: ByteArray = EMPTY): ByteArray = encode(STATUS_OK, json, payload)

    fun failed(code: String, message: String): ByteArray =
        encode(STATUS_FAILED, JSONObject().put("code", code).put("message", message).toString(), EMPTY)

    fun unsupported(message: String): ByteArray =
        encode(STATUS_UNSUPPORTED, JSONObject().put("message", message).toString(), EMPTY)

    fun encode(status: Byte, json: String, payload: ByteArray): ByteArray {
        val jsonBytes = json.toByteArray(Charsets.UTF_8)
        return ByteBuffer.allocate(5 + jsonBytes.size + payload.size)
            .put(status)
            .putInt(jsonBytes.size)
            .put(jsonBytes)
            .put(payload)
            .array()
    }
}

/** Failure with a helper-IPC style error code (`no_active_gui_session`, `permission_denied`, ...). */
class BridgeException(val code: String, message: String) : Exception(message)

/** The method is not implemented on this device or build. */
class UnsupportedOperation(message: String) : Exception(message)

/** Successful handler result: a JSON value (JSONObject/JSONArray) and an optional payload. */
class BridgeResult(val json: Any, val payload: ByteArray = BridgeFrame.EMPTY)

fun jsonResult(vararg pairs: Pair<String, Any?>): BridgeResult {
    val obj = JSONObject()
    for ((key, value) in pairs) obj.put(key, value ?: JSONObject.NULL)
    return BridgeResult(obj)
}

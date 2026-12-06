//! Copyright (C) 2026 Gaultier HUBERT
//! SPDX-License-Identifier: GPL-3.0-or-later

//! Binary frame returned by the Kotlin bridge (`HostBridge.call`).
//!
//! Layout: `status: u8 | json_len: u32 BE | json (UTF-8) | payload bytes`.
//! - status 0: success, json is the result value;
//! - status 1: failure, json is `{"code": "...", "message": "..."}`;
//! - status 2: unsupported, json is `{"message": "..."}`.

use hecate_lampad_core::host_bridge::{BridgeError, BridgeResponse};
use serde_json::Value;

pub const STATUS_OK: u8 = 0;
pub const STATUS_FAILED: u8 = 1;
pub const STATUS_UNSUPPORTED: u8 = 2;

const HEADER_LEN: usize = 5;

pub fn decode(frame: &[u8]) -> Result<BridgeResponse, BridgeError> {
    if frame.len() < HEADER_LEN {
        return Err(BridgeError::failed("protocol", "bridge frame too short"));
    }
    let status = frame[0];
    let json_len = u32::from_be_bytes([frame[1], frame[2], frame[3], frame[4]]) as usize;
    let json_end = HEADER_LEN
        .checked_add(json_len)
        .filter(|end| *end <= frame.len())
        .ok_or_else(|| BridgeError::failed("protocol", "bridge frame json length out of range"))?;
    let json: Value = if json_len == 0 {
        Value::Null
    } else {
        serde_json::from_slice(&frame[HEADER_LEN..json_end])
            .map_err(|error| BridgeError::failed("protocol", format!("bridge json: {error}")))?
    };
    let text = |key: &str| {
        json.get(key)
            .and_then(Value::as_str)
            .unwrap_or_default()
            .to_string()
    };
    match status {
        STATUS_OK => Ok(BridgeResponse {
            result: json,
            payload: frame[json_end..].to_vec(),
        }),
        STATUS_FAILED => {
            let code = text("code");
            Err(BridgeError::failed(
                if code.is_empty() { "remote".into() } else { code },
                text("message"),
            ))
        }
        STATUS_UNSUPPORTED => Err(BridgeError::Unsupported(text("message"))),
        other => Err(BridgeError::failed(
            "protocol",
            format!("unknown bridge status {other}"),
        )),
    }
}

/// Encode a frame (used by tests and by Rust-side synthetic responses).
pub fn encode(status: u8, json: &Value, payload: &[u8]) -> Vec<u8> {
    let json_bytes = serde_json::to_vec(json).unwrap_or_default();
    let mut frame = Vec::with_capacity(HEADER_LEN + json_bytes.len() + payload.len());
    frame.push(status);
    frame.extend_from_slice(&(json_bytes.len() as u32).to_be_bytes());
    frame.extend_from_slice(&json_bytes);
    frame.extend_from_slice(payload);
    frame
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn decodes_success_with_payload() {
        let frame = encode(STATUS_OK, &json!({"width": 2}), &[1, 2, 3]);
        let response = decode(&frame).unwrap();
        assert_eq!(response.result["width"], 2);
        assert_eq!(response.payload, vec![1, 2, 3]);
    }

    #[test]
    fn decodes_failure_and_unsupported() {
        let failed = encode(
            STATUS_FAILED,
            &json!({"code": "permission_denied", "message": "no"}),
            &[],
        );
        assert_eq!(
            decode(&failed).unwrap_err(),
            BridgeError::failed("permission_denied", "no")
        );
        let failed_without_code = encode(STATUS_FAILED, &json!({"message": "x"}), &[]);
        assert_eq!(decode(&failed_without_code).unwrap_err().code(), "remote");
        let unsupported = encode(STATUS_UNSUPPORTED, &json!({"message": "nope"}), &[]);
        assert_eq!(
            decode(&unsupported).unwrap_err(),
            BridgeError::Unsupported("nope".into())
        );
    }

    #[test]
    fn rejects_malformed_frames() {
        assert!(decode(&[]).is_err());
        assert!(decode(&[0, 0, 0, 0]).is_err());
        assert!(decode(&[0, 0, 0, 0, 10, b'{']).is_err());
        assert!(decode(&[9, 0, 0, 0, 0]).is_err());
        let mut bad_json = vec![0, 0, 0, 0, 1];
        bad_json.push(b'{');
        assert!(decode(&bad_json).is_err());
    }

    #[test]
    fn empty_json_is_null() {
        let response = decode(&[0, 0, 0, 0, 0, 7]).unwrap();
        assert_eq!(response.result, Value::Null);
        assert_eq!(response.payload, vec![7]);
    }
}

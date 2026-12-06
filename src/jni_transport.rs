//! Copyright (C) 2026 Gaultier HUBERT
//! SPDX-License-Identifier: GPL-3.0-or-later

//! [`Transport`] calling `HostBridge.call(String, String, byte[]): byte[]` in Kotlin.

use crate::frame;
use crate::host::Transport;
use hecate_lampad_core::host_bridge::{BridgeError, BridgeResponse};
use jni::objects::{GlobalRef, JByteArray, JObject, JValue};
use jni::JavaVM;
use serde_json::Value;

const CALL_SIGNATURE: &str = "(Ljava/lang/String;Ljava/lang/String;[B)[B";

pub struct JniTransport {
    vm: JavaVM,
    bridge: GlobalRef,
}

impl JniTransport {
    pub fn new(vm: JavaVM, bridge: GlobalRef) -> Self {
        Self { vm, bridge }
    }

    fn call_frame(
        &self,
        method: &str,
        params: &Value,
        payload: &[u8],
    ) -> Result<Vec<u8>, BridgeError> {
        // Worker threads stay attached for their lifetime (detached on exit).
        let mut env = self
            .vm
            .attach_current_thread_permanently()
            .map_err(|error| BridgeError::failed("jni", format!("attach: {error}")))?;
        let params_json = params.to_string();
        let result = env.with_local_frame(8, |env| -> Result<Vec<u8>, jni::errors::Error> {
            let method = env.new_string(method)?;
            let params = env.new_string(params_json)?;
            let payload = env.byte_array_from_slice(payload)?;
            let value = env.call_method(
                self.bridge.as_obj(),
                "call",
                CALL_SIGNATURE,
                &[
                    JValue::Object(&method),
                    JValue::Object(&params),
                    JValue::Object(&JObject::from(payload)),
                ],
            )?;
            let array = JByteArray::from(value.l()?);
            env.convert_byte_array(&array)
        });
        match result {
            Ok(bytes) => Ok(bytes),
            Err(error) => {
                if env.exception_check().unwrap_or(false) {
                    let _ = env.exception_describe();
                    let _ = env.exception_clear();
                }
                Err(BridgeError::failed("jni", format!("{method}: {error}")))
            }
        }
    }
}

impl Transport for JniTransport {
    fn call(
        &self,
        method: &str,
        params: &Value,
        payload: &[u8],
    ) -> Result<BridgeResponse, BridgeError> {
        let bytes = self.call_frame(method, params, payload)?;
        frame::decode(&bytes)
    }
}

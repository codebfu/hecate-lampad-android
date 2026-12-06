//! Copyright (C) 2026 Gaultier HUBERT
//! SPDX-License-Identifier: GPL-3.0-or-later

//! [`HostBridge`] implementation for the Android app.
//!
//! Platform primitives (screen capture, gestures, packages, ...) are forwarded
//! to Kotlin through a [`Transport`]. Logic that the desktop helper implements
//! generically (frame sessions, batched input, window polling, process
//! execution) is handled here in Rust so it behaves identically.

use crate::process::{self, ExecRequest};
use crate::sessions::SessionManager;
use hecate_lampad_core::host_bridge::{
    su_argv, BridgeError, BridgeResponse, HostBridge, HostCapabilities, METHOD_CAPABILITIES,
    METHOD_PRIVILEGED_EXEC,
};
use serde_json::{json, Value};
use std::sync::Mutex;
use std::time::{Duration, Instant};

/// Raw call into the Kotlin side.
pub trait Transport: Send + Sync {
    fn call(&self, method: &str, params: &Value, payload: &[u8])
        -> Result<BridgeResponse, BridgeError>;
}

/// Capabilities are probed on every pull-loop iteration and shell.run; cache briefly.
const CAPABILITIES_TTL: Duration = Duration::from_secs(5);
const WINDOW_WAIT_POLL: Duration = Duration::from_millis(250);

pub struct AndroidHost<T: Transport> {
    transport: T,
    sessions: SessionManager,
    capabilities: Mutex<Option<(Instant, HostCapabilities)>>,
}

impl<T: Transport> AndroidHost<T> {
    pub fn new(transport: T) -> Self {
        Self {
            transport,
            sessions: SessionManager::default(),
            capabilities: Mutex::new(None),
        }
    }

    pub fn transport(&self) -> &T {
        &self.transport
    }

    fn capabilities(&self) -> HostCapabilities {
        if let Ok(guard) = self.capabilities.lock() {
            if let Some((at, caps)) = guard.as_ref() {
                if at.elapsed() < CAPABILITIES_TTL {
                    return caps.clone();
                }
            }
        }
        let caps: HostCapabilities = self
            .transport
            .call(METHOD_CAPABILITIES, &json!({}), &[])
            .ok()
            .and_then(|response| serde_json::from_value(response.result).ok())
            .unwrap_or_default();
        if let Ok(mut guard) = self.capabilities.lock() {
            *guard = Some((Instant::now(), caps.clone()));
        }
        caps
    }

    /// Drop cached capabilities (e.g. after Shizuku permission was granted).
    pub fn invalidate_capabilities(&self) {
        if let Ok(mut guard) = self.capabilities.lock() {
            *guard = None;
        }
    }

    fn forward(&self, method: &str, params: &Value) -> Result<BridgeResponse, BridgeError> {
        self.transport.call(method, params, &[])
    }

    fn info(&self, params: &Value) -> Result<BridgeResponse, BridgeError> {
        let mut response = self.forward("desktop.info", params)?;
        if let Some(object) = response.result.as_object_mut() {
            object.insert("active_sessions".into(), json!(self.sessions.active_ids()));
        }
        Ok(response)
    }

    fn session_frame(&self, params: &Value) -> Result<BridgeResponse, BridgeError> {
        let mut capture_error = None;
        let frame = self.sessions.frame(params, |shot_params| {
            match self.forward("desktop.screenshot", shot_params) {
                Ok(response) => Ok((response.result, response.payload)),
                Err(error) => {
                    let message = error.to_string();
                    capture_error = Some(error);
                    Err(message)
                }
            }
        });
        match frame {
            Ok((result, payload)) => Ok(BridgeResponse { result, payload }),
            Err(message) => Err(capture_error.unwrap_or_else(|| BridgeError::failed("remote", message))),
        }
    }

    fn session_input(&self, params: &Value) -> Result<BridgeResponse, BridgeError> {
        let events = params
            .get("events")
            .and_then(Value::as_array)
            .ok_or_else(|| BridgeError::failed("remote", "events required"))?;
        let mut results = Vec::with_capacity(events.len());
        for event in events {
            let action = event.get("action").and_then(Value::as_str).unwrap_or_default();
            if !matches!(action, "move" | "click" | "scroll" | "drag" | "type" | "key") {
                return Err(BridgeError::failed(
                    "remote",
                    format!("unsupported action: {action}"),
                ));
            }
            let mut event_params = event.clone();
            if let Some(object) = event_params.as_object_mut() {
                object.remove("action");
            }
            let response = self.forward(&format!("desktop.{action}"), &event_params)?;
            results.push(response.result);
        }
        Ok(BridgeResponse::json(json!({ "ok": true, "results": results })))
    }

    fn window_wait(&self, params: &Value) -> Result<BridgeResponse, BridgeError> {
        let timeout = Duration::from_millis(
            params
                .get("timeout_ms")
                .and_then(Value::as_u64)
                .unwrap_or(15_000)
                .min(300_000),
        );
        let want_focused = params.get("state").and_then(Value::as_str) == Some("focused");
        let deadline = Instant::now() + timeout;
        loop {
            let listed = self.forward("desktop.window.list", params)?;
            if let Some(window) = first_matching_window(&listed.result, params) {
                let focused = window.get("focused").and_then(Value::as_bool).unwrap_or(false);
                if !want_focused || focused {
                    return Ok(BridgeResponse::json(json!({ "ok": true, "window": window })));
                }
            }
            if Instant::now() >= deadline {
                return Err(BridgeError::failed(
                    "timeout",
                    "no matching window before timeout",
                ));
            }
            std::thread::sleep(WINDOW_WAIT_POLL);
        }
    }

    /// `desktop.shell.run`: run as the app user, or elevated when requested.
    fn shell_run(&self, params: &Value) -> Result<BridgeResponse, BridgeError> {
        if params.get("elevated").and_then(Value::as_bool).unwrap_or(false) {
            return self.privileged_exec(params);
        }
        let request = ExecRequest::from_params(params)
            .map_err(|message| BridgeError::failed("remote", message))?;
        process::run(&request)
            .map(BridgeResponse::json)
            .map_err(|message| BridgeError::failed("remote", message))
    }

    /// Elevated exec: `su -c` locally on rooted devices, otherwise the Kotlin
    /// side runs it through Shizuku.
    fn privileged_exec(&self, params: &Value) -> Result<BridgeResponse, BridgeError> {
        let mut request = ExecRequest::from_params(params)
            .map_err(|message| BridgeError::failed("remote", message))?;
        let caps = self.capabilities();
        if caps.root {
            let su = caps
                .su_path
                .clone()
                .filter(|path| !path.trim().is_empty())
                .unwrap_or_else(|| "su".into());
            request.argv = su_argv(&su, &request.argv);
            return process::run(&request)
                .map(BridgeResponse::json)
                .map_err(|message| BridgeError::failed("remote", message));
        }
        if caps.shizuku {
            return self.forward(METHOD_PRIVILEGED_EXEC, params);
        }
        Err(BridgeError::failed(
            "permission_denied",
            "elevated execution needs root (su) or Shizuku",
        ))
    }
}

impl<T: Transport> HostBridge for AndroidHost<T> {
    fn call(
        &self,
        method: &str,
        params: &Value,
        payload: &[u8],
    ) -> Result<BridgeResponse, BridgeError> {
        let session_err = |message: String| BridgeError::failed("remote", message);
        match method {
            METHOD_CAPABILITIES => Ok(BridgeResponse::json(
                serde_json::to_value(self.capabilities()).unwrap_or_default(),
            )),
            "desktop.info" => self.info(params),
            "desktop.session.open" => self
                .sessions
                .open(params)
                .map(BridgeResponse::json)
                .map_err(session_err),
            "desktop.session.close" => self
                .sessions
                .close(params)
                .map(BridgeResponse::json)
                .map_err(session_err),
            "desktop.session.frame" => self.session_frame(params),
            "desktop.session.input" => self.session_input(params),
            "desktop.window.wait" => self.window_wait(params),
            "desktop.shell.run" => self.shell_run(params),
            METHOD_PRIVILEGED_EXEC => self.privileged_exec(params),
            _ => self.transport.call(method, params, payload),
        }
    }
}

fn window_match_needle(params: &Value) -> Option<(&'static str, String)> {
    ["id", "title", "app"].into_iter().find_map(|key| {
        params
            .get(key)
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|value| !value.is_empty())
            .map(|value| (key, value.to_string()))
    })
}

fn first_matching_window(listed: &Value, params: &Value) -> Option<Value> {
    let (key, needle) = window_match_needle(params)?;
    let needle_lower = needle.to_lowercase();
    listed
        .get("windows")?
        .as_array()?
        .iter()
        .find(|window| {
            let Some(hay) = window.get(key).and_then(Value::as_str) else {
                return false;
            };
            if key == "id" {
                hay == needle
            } else {
                hay.to_lowercase().contains(&needle_lower)
            }
        })
        .cloned()
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Mutex;

    #[derive(Default)]
    struct FakeTransport {
        calls: Mutex<Vec<(String, Value)>>,
        caps: Mutex<HostCapabilities>,
        windows: Mutex<Vec<Value>>,
    }

    impl FakeTransport {
        fn methods(&self) -> Vec<String> {
            self.calls.lock().unwrap().iter().map(|(m, _)| m.clone()).collect()
        }
    }

    impl Transport for FakeTransport {
        fn call(
            &self,
            method: &str,
            params: &Value,
            _payload: &[u8],
        ) -> Result<BridgeResponse, BridgeError> {
            self.calls
                .lock()
                .unwrap()
                .push((method.to_string(), params.clone()));
            match method {
                METHOD_CAPABILITIES => Ok(BridgeResponse::json(
                    serde_json::to_value(&*self.caps.lock().unwrap()).unwrap(),
                )),
                "desktop.info" => Ok(BridgeResponse::json(json!({"display_backend": "android"}))),
                "desktop.screenshot" => Ok(BridgeResponse {
                    result: json!({"width": 4, "format": params["format"]}),
                    payload: vec![7, 7],
                }),
                "desktop.window.list" => Ok(BridgeResponse::json(
                    json!({"windows": *self.windows.lock().unwrap()}),
                )),
                "desktop.click" | "desktop.type" => {
                    Ok(BridgeResponse::json(json!({"ok": true, "echo": params})))
                }
                METHOD_PRIVILEGED_EXEC => Ok(BridgeResponse::json(
                    json!({"stdout": "via-shizuku", "stderr": "", "exit_code": 0}),
                )),
                other => Err(BridgeError::Unsupported(other.into())),
            }
        }
    }

    #[test]
    fn forwards_primitives_and_unknown_methods() {
        let host = AndroidHost::new(FakeTransport::default());
        let response = host.call("desktop.click", &json!({"x": 1}), &[]).unwrap();
        assert_eq!(response.result["echo"]["x"], 1);
        assert_eq!(
            host.call("android.app.list", &json!({}), &[]).unwrap_err(),
            BridgeError::Unsupported("android.app.list".into())
        );
    }

    #[test]
    fn info_reports_active_sessions() {
        let host = AndroidHost::new(FakeTransport::default());
        host.call("desktop.session.open", &json!({"session_id": "a"}), &[])
            .unwrap();
        let info = host.call("desktop.info", &json!({}), &[]).unwrap();
        assert_eq!(info.result["active_sessions"], json!(["a"]));
        assert_eq!(info.result["display_backend"], "android");
    }

    #[test]
    fn session_frame_captures_through_screenshot() {
        let host = AndroidHost::new(FakeTransport::default());
        host.call(
            "desktop.session.open",
            &json!({"session_id": "a", "format": "jpeg"}),
            &[],
        )
        .unwrap();
        let frame = host
            .call("desktop.session.frame", &json!({"session_id": "a"}), &[])
            .unwrap();
        assert_eq!(frame.payload, vec![7, 7]);
        assert_eq!(frame.result["format"], "jpeg");
        assert_eq!(frame.result["filename"], "frame.jpg");
        assert!(host
            .call("desktop.session.frame", &json!({"session_id": "zzz"}), &[])
            .is_err());
    }

    #[test]
    fn session_input_fans_out_events() {
        let host = AndroidHost::new(FakeTransport::default());
        let response = host
            .call(
                "desktop.session.input",
                &json!({"events": [
                    {"action": "click", "x": 5, "y": 6},
                    {"action": "type", "text": "hi"}
                ]}),
                &[],
            )
            .unwrap();
        assert_eq!(response.result["results"].as_array().unwrap().len(), 2);
        assert_eq!(response.result["results"][0]["echo"]["x"], 5);
        assert!(response.result["results"][0]["echo"].get("action").is_none());
        assert_eq!(host.transport().methods(), vec!["desktop.click", "desktop.type"]);

        let err = host
            .call("desktop.session.input", &json!({"events": [{"action": "explode"}]}), &[])
            .unwrap_err();
        assert!(err.to_string().contains("unsupported action"));
    }

    #[test]
    fn window_wait_matches_and_times_out() {
        let transport = FakeTransport::default();
        *transport.windows.lock().unwrap() = vec![
            json!({"id": "1", "title": "Settings", "app": "com.android.settings", "focused": true}),
        ];
        let host = AndroidHost::new(transport);
        let found = host
            .call("desktop.window.wait", &json!({"app": "SETTINGS", "timeout_ms": 10}), &[])
            .unwrap();
        assert_eq!(found.result["window"]["id"], "1");

        let err = host
            .call("desktop.window.wait", &json!({"title": "Chrome", "timeout_ms": 1}), &[])
            .unwrap_err();
        assert_eq!(err.code(), "timeout");
    }

    #[test]
    fn privileged_exec_requires_root_or_shizuku() {
        let host = AndroidHost::new(FakeTransport::default());
        let err = host
            .call(METHOD_PRIVILEGED_EXEC, &json!({"argv": ["id"]}), &[])
            .unwrap_err();
        assert_eq!(err.code(), "permission_denied");
    }

    #[test]
    fn privileged_exec_goes_through_shizuku() {
        let transport = FakeTransport::default();
        transport.caps.lock().unwrap().shizuku = true;
        let host = AndroidHost::new(transport);
        let response = host
            .call("desktop.shell.run", &json!({"argv": ["id"], "elevated": true}), &[])
            .unwrap();
        assert_eq!(response.result["stdout"], "via-shizuku");
    }

    #[test]
    fn capabilities_are_cached() {
        let host = AndroidHost::new(FakeTransport::default());
        host.call(METHOD_CAPABILITIES, &json!({}), &[]).unwrap();
        host.call(METHOD_CAPABILITIES, &json!({}), &[]).unwrap();
        assert_eq!(host.transport().methods(), vec![METHOD_CAPABILITIES]);
        host.invalidate_capabilities();
        host.call(METHOD_CAPABILITIES, &json!({}), &[]).unwrap();
        assert_eq!(host.transport().methods().len(), 2);
    }

    #[test]
    fn unelevated_shell_run_executes_locally() {
        let host = AndroidHost::new(FakeTransport::default());
        let argv = if cfg!(windows) {
            json!(["cmd", "/C", "echo local"])
        } else {
            json!(["sh", "-c", "echo local"])
        };
        let response = host
            .call("desktop.shell.run", &json!({"argv": argv}), &[])
            .unwrap();
        assert!(response.result["stdout"].as_str().unwrap().contains("local"));
        assert!(host.transport().methods().is_empty());
    }
}

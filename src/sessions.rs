//! Copyright (C) 2026 Gaultier HUBERT
//! SPDX-License-Identifier: GPL-3.0-or-later

//! Frame-streaming sessions (`desktop.session.*`), mirroring the desktop helper.

use serde_json::{json, Value};
use std::collections::HashMap;
use std::sync::Mutex;
use std::time::{Duration, Instant};

struct SessionState {
    display: Option<u64>,
    fps: u64,
    format: String,
    expires_at: Instant,
    last_frame: Option<(Value, Vec<u8>)>,
    last_capture_at: Option<Instant>,
}

#[derive(Default)]
pub struct SessionManager {
    inner: Mutex<HashMap<String, SessionState>>,
}

fn session_id(params: &Value) -> Result<String, String> {
    params
        .get("session_id")
        .and_then(Value::as_str)
        .filter(|id| !id.is_empty())
        .map(str::to_string)
        .ok_or_else(|| "session_id required".to_string())
}

impl SessionManager {
    pub fn open(&self, params: &Value) -> Result<Value, String> {
        let session_id = session_id(params)?;
        let fps = params.get("fps").and_then(Value::as_u64).unwrap_or(2).clamp(1, 10);
        let max_duration = params
            .get("max_duration_secs")
            .and_then(Value::as_u64)
            .unwrap_or(600)
            .clamp(30, 3600);
        let format = match params.get("format").and_then(Value::as_str) {
            Some("jpeg") | Some("jpg") => "jpeg",
            _ => "png",
        }
        .to_string();
        let display = params.get("display").and_then(Value::as_u64);
        let mut guard = self.inner.lock().map_err(|_| "session lock poisoned")?;
        guard.insert(
            session_id.clone(),
            SessionState {
                display,
                fps,
                format: format.clone(),
                expires_at: Instant::now() + Duration::from_secs(max_duration),
                last_frame: None,
                last_capture_at: None,
            },
        );
        Ok(json!({
            "session_id": session_id,
            "fps": fps,
            "format": format,
            "max_duration_secs": max_duration,
            "display": display,
        }))
    }

    pub fn close(&self, params: &Value) -> Result<Value, String> {
        let session_id = session_id(params)?;
        let mut guard = self.inner.lock().map_err(|_| "session lock poisoned")?;
        if guard.remove(&session_id).is_none() {
            return Err("session not found".into());
        }
        Ok(json!({ "session_id": session_id, "closed": true }))
    }

    pub fn active_ids(&self) -> Vec<String> {
        let mut ids: Vec<String> = self
            .inner
            .lock()
            .map(|guard| guard.keys().cloned().collect())
            .unwrap_or_default();
        ids.sort();
        ids
    }

    /// Return a frame for the session, capturing at most `fps` times per second.
    pub fn frame<F>(&self, params: &Value, capture: F) -> Result<(Value, Vec<u8>), String>
    where
        F: FnOnce(&Value) -> Result<(Value, Vec<u8>), String>,
    {
        let session_id = session_id(params)?;
        let mut guard = self.inner.lock().map_err(|_| "session lock poisoned")?;
        let session = guard
            .get_mut(&session_id)
            .ok_or_else(|| "session not found".to_string())?;
        let now = Instant::now();
        if now >= session.expires_at {
            guard.remove(&session_id);
            return Err("session expired".into());
        }

        let interval = Duration::from_millis(1000 / session.fps.max(1));
        let need_capture = session
            .last_capture_at
            .is_none_or(|at| now.duration_since(at) >= interval);

        if !need_capture {
            return session
                .last_frame
                .clone()
                .ok_or_else(|| "no frame available".to_string());
        }

        let mut shot_params = json!({ "format": session.format });
        if let Some(display) = session.display {
            shot_params["display"] = json!(display);
        }
        let (mut meta, bytes) = capture(&shot_params)?;
        if let Some(obj) = meta.as_object_mut() {
            obj.insert("session_id".into(), json!(session_id));
            obj.insert(
                "filename".into(),
                json!(if session.format == "jpeg" {
                    "frame.jpg"
                } else {
                    "frame.png"
                }),
            );
        }
        session.last_frame = Some((meta.clone(), bytes.clone()));
        session.last_capture_at = Some(now);
        Ok((meta, bytes))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::cell::Cell;

    #[test]
    fn open_clamps_parameters() {
        let manager = SessionManager::default();
        let opened = manager
            .open(&json!({"session_id": "s1", "fps": 50, "max_duration_secs": 1, "format": "jpg"}))
            .unwrap();
        assert_eq!(opened["fps"], 10);
        assert_eq!(opened["max_duration_secs"], 30);
        assert_eq!(opened["format"], "jpeg");
        assert_eq!(manager.active_ids(), vec!["s1"]);
    }

    #[test]
    fn open_requires_session_id() {
        let manager = SessionManager::default();
        assert!(manager.open(&json!({})).is_err());
        assert!(manager.open(&json!({"session_id": ""})).is_err());
    }

    #[test]
    fn frame_is_rate_limited_and_tagged() {
        let manager = SessionManager::default();
        manager
            .open(&json!({"session_id": "s1", "fps": 1, "display": 0}))
            .unwrap();
        let captures = Cell::new(0);
        let capture = |params: &Value| {
            captures.set(captures.get() + 1);
            assert_eq!(params["format"], "png");
            assert_eq!(params["display"], 0);
            Ok((json!({"width": 10}), vec![1, 2, 3]))
        };
        let (meta, bytes) = manager.frame(&json!({"session_id": "s1"}), capture).unwrap();
        assert_eq!(meta["session_id"], "s1");
        assert_eq!(meta["filename"], "frame.png");
        assert_eq!(bytes, vec![1, 2, 3]);

        // Within the 1 fps interval the cached frame is returned without capture.
        let (_, cached) = manager
            .frame(&json!({"session_id": "s1"}), |_| {
                captures.set(captures.get() + 1);
                Ok((json!({}), vec![9]))
            })
            .unwrap();
        assert_eq!(cached, vec![1, 2, 3]);
        assert_eq!(captures.get(), 1);
    }

    #[test]
    fn close_removes_session() {
        let manager = SessionManager::default();
        manager.open(&json!({"session_id": "s1"})).unwrap();
        assert_eq!(manager.close(&json!({"session_id": "s1"})).unwrap()["closed"], true);
        assert!(manager.close(&json!({"session_id": "s1"})).is_err());
        assert!(manager
            .frame(&json!({"session_id": "s1"}), |_| Ok((json!({}), vec![])))
            .is_err());
    }
}

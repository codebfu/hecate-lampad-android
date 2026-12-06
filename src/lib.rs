//! Copyright (C) 2026 Gaultier HUBERT
//! SPDX-License-Identifier: GPL-3.0-or-later

//! Hecate lampad agent for Android.
//!
//! This library is loaded by the APK (`System.loadLibrary("hecate_lampad_android")`)
//! and runs the shared `hecate-lampad-core` pull loop inside the app process.
//! Kotlin registers a `HostBridge` object at startup; desktop-style commands,
//! `android.*` commands, package installs and reboots are routed to it.

pub mod agent;
pub mod frame;
pub mod host;
pub mod jni_transport;
pub mod logcat;
pub mod process;
pub mod sessions;

use agent::AgentPaths;
use host::AndroidHost;
use jni::objects::{JClass, JObject, JString};
use jni::sys::{jboolean, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use jni_transport::JniTransport;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::path::PathBuf;
use std::sync::{Arc, OnceLock};

static HOST: OnceLock<Arc<AndroidHost<JniTransport>>> = OnceLock::new();

/// Agent version (`HECATE_AGENT_VERSION` from the Gradle build).
pub fn version() -> &'static str {
    hecate_lampad_core::AGENT_VERSION
}

fn read_string(env: &mut JNIEnv, value: &JString) -> Result<String, String> {
    if value.is_null() {
        return Ok(String::new());
    }
    env.get_string(value)
        .map(String::from)
        .map_err(|error| format!("invalid string argument: {error}"))
}

fn throw(env: &mut JNIEnv, message: &str) {
    let _ = env.throw_new("java/lang/RuntimeException", message);
}

/// Run `body`, converting errors and panics into a Java `RuntimeException`.
fn guarded<T, F>(env: &mut JNIEnv, fallback: T, body: F) -> T
where
    F: FnOnce(&mut JNIEnv) -> Result<T, String>,
{
    match catch_unwind(AssertUnwindSafe(|| body(env))) {
        Ok(Ok(value)) => value,
        Ok(Err(message)) => {
            throw(env, &message);
            fallback
        }
        Err(_) => {
            throw(env, "native panic in hecate-lampad");
            fallback
        }
    }
}

fn to_jstring(env: &mut JNIEnv, value: &str) -> Result<jstring, String> {
    env.new_string(value)
        .map(|s| s.into_raw())
        .map_err(|error| error.to_string())
}

fn paths(
    env: &mut JNIEnv,
    config: &JString,
    key: &JString,
    status: &JString,
) -> Result<AgentPaths, String> {
    Ok(AgentPaths {
        config: PathBuf::from(read_string(env, config)?),
        key: PathBuf::from(read_string(env, key)?),
        runtime_status: PathBuf::from(read_string(env, status)?),
    })
}

/// `NativeAgent.nativeInit(bridge, cacheDir, hostname, logFilter): Boolean`
///
/// Must run once on a Java thread before any other call: it captures the
/// bridge object as a global reference and registers the host bridge.
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_codebfu_hecate_lampad_NativeAgent_nativeInit<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    bridge: JObject<'local>,
    cache_dir: JString<'local>,
    hostname: JString<'local>,
    log_filter: JString<'local>,
) -> jboolean {
    guarded(&mut env, JNI_FALSE, |env| {
        let filter = read_string(env, &log_filter)?;
        logcat::init(if filter.is_empty() { "info" } else { &filter });
        if HOST.get().is_some() {
            return Ok(JNI_TRUE);
        }
        let cache_dir = read_string(env, &cache_dir)?;
        let hostname = read_string(env, &hostname)?;
        // SAFETY: called once from the app's main thread before the agent
        // runtime (and any other native thread) is started.
        unsafe {
            if !cache_dir.is_empty() {
                std::env::set_var("TMPDIR", &cache_dir);
            }
            if !hostname.trim().is_empty() {
                std::env::set_var("HOSTNAME", hostname.trim());
            }
        }
        let vm = env.get_java_vm().map_err(|error| error.to_string())?;
        let global = env.new_global_ref(&bridge).map_err(|error| error.to_string())?;
        let host = Arc::new(AndroidHost::new(JniTransport::new(vm, global)));
        if HOST.set(host.clone()).is_ok() {
            hecate_lampad_core::host_bridge::install(host);
        }
        tracing::info!(version = version(), "hecate-lampad native library initialized");
        Ok(JNI_TRUE)
    })
}

/// `NativeAgent.nativeStart(config, key, status): Boolean` — false if already running.
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_codebfu_hecate_lampad_NativeAgent_nativeStart<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    config: JString<'local>,
    key: JString<'local>,
    status: JString<'local>,
) -> jboolean {
    guarded(&mut env, JNI_FALSE, |env| {
        if HOST.get().is_none() {
            return Err("nativeInit must be called first".into());
        }
        let paths = paths(env, &config, &key, &status)?;
        let started = agent::start(paths).map_err(|error| error.to_string())?;
        Ok(if started { JNI_TRUE } else { JNI_FALSE })
    })
}

/// `NativeAgent.nativeStop(): Boolean` — true if a running agent was stopped.
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_codebfu_hecate_lampad_NativeAgent_nativeStop<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jboolean {
    guarded(&mut env, JNI_FALSE, |_| {
        Ok(if agent::stop() { JNI_TRUE } else { JNI_FALSE })
    })
}

/// `NativeAgent.nativeIsRunning(): Boolean`
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_codebfu_hecate_lampad_NativeAgent_nativeIsRunning<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jboolean {
    if agent::is_running() {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

/// `NativeAgent.nativeEnroll(serverUrl, token, tagsCsv, config, key): String` (JSON).
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_codebfu_hecate_lampad_NativeAgent_nativeEnroll<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    server_url: JString<'local>,
    token: JString<'local>,
    tags_csv: JString<'local>,
    config: JString<'local>,
    key: JString<'local>,
) -> jstring {
    guarded(&mut env, std::ptr::null_mut(), |env| {
        let server_url = read_string(env, &server_url)?;
        let token = read_string(env, &token)?;
        let tags: Vec<String> = read_string(env, &tags_csv)?
            .split(',')
            .map(str::trim)
            .filter(|tag| !tag.is_empty())
            .map(str::to_string)
            .collect();
        let paths = AgentPaths {
            config: PathBuf::from(read_string(env, &config)?),
            key: PathBuf::from(read_string(env, &key)?),
            runtime_status: PathBuf::new(),
        };
        let result = agent::enroll(&paths, &server_url, &token, tags)
            .map_err(|error| format!("{error:#}"))?;
        to_jstring(env, &result.to_string())
    })
}

/// `NativeAgent.nativeStatus(config, key, status): String` (JSON report).
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_codebfu_hecate_lampad_NativeAgent_nativeStatus<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    config: JString<'local>,
    key: JString<'local>,
    status: JString<'local>,
) -> jstring {
    guarded(&mut env, std::ptr::null_mut(), |env| {
        let paths = paths(env, &config, &key, &status)?;
        let report = agent::status(&paths).map_err(|error| format!("{error:#}"))?;
        to_jstring(env, &report.to_string())
    })
}

/// `NativeAgent.nativeForget(config, key, status): String` (JSON report).
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_codebfu_hecate_lampad_NativeAgent_nativeForget<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    config: JString<'local>,
    key: JString<'local>,
    status: JString<'local>,
) -> jstring {
    guarded(&mut env, std::ptr::null_mut(), |env| {
        let paths = paths(env, &config, &key, &status)?;
        let report = agent::forget(&paths).map_err(|error| format!("{error:#}"))?;
        to_jstring(env, &report.to_string())
    })
}

/// `NativeAgent.nativeInvalidateCapabilities()` — call after privileges change.
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_codebfu_hecate_lampad_NativeAgent_nativeInvalidateCapabilities<
    'local,
>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
) {
    if let Some(host) = HOST.get() {
        host.invalidate_capabilities();
    }
}

/// `NativeAgent.nativeDebugCall(method, paramsJson, payloadOutPath): String`
///
/// Debug builds only (wired from a debug-only receiver): run one call through
/// the registered core host bridge — the same path the pull loop uses — and
/// report the result; a binary payload is written to `payloadOutPath`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_codebfu_hecate_lampad_NativeAgent_nativeDebugCall<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    method: JString<'local>,
    params: JString<'local>,
    payload_out: JString<'local>,
) -> jstring {
    guarded(&mut env, std::ptr::null_mut(), |env| {
        let method = read_string(env, &method)?;
        let params_text = read_string(env, &params)?;
        let payload_out = read_string(env, &payload_out)?;
        let params: serde_json::Value = if params_text.trim().is_empty() {
            serde_json::json!({})
        } else {
            serde_json::from_str(&params_text).map_err(|error| format!("params: {error}"))?
        };
        let report = match hecate_lampad_core::host_bridge::call(&method, &params, &[]) {
            Ok(response) => {
                if !response.payload.is_empty() && !payload_out.is_empty() {
                    std::fs::write(&payload_out, &response.payload)
                        .map_err(|error| format!("write payload: {error}"))?;
                }
                serde_json::json!({
                    "ok": true,
                    "result": response.result,
                    "payload_len": response.payload.len(),
                })
            }
            Err(error) => serde_json::json!({
                "ok": false,
                "code": error.code(),
                "error": error.to_string(),
            }),
        };
        to_jstring(env, &report.to_string())
    })
}

/// `NativeAgent.nativeVersion(): String`
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_codebfu_hecate_lampad_NativeAgent_nativeVersion<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jstring {
    guarded(&mut env, std::ptr::null_mut(), |env| to_jstring(env, version()))
}

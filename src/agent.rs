//! Copyright (C) 2026 Gaultier HUBERT
//! SPDX-License-Identifier: GPL-3.0-or-later

//! Agent lifecycle (enroll, run, stop, status, forget) exposed to the app.

use anyhow::Context;
use hecate_lampad_core::{
    build_enroll_request, collect_agent_tags, collect_status, forget_agent_enrollment,
    local_hostname, prepare_agent_enrollment, run_agent_service, submit_enrollment,
    AgentRunOptions, ForgetEnrollmentOptions, ServiceProbe, ServiceReport, ServiceStatus,
    StatusOptions,
};
use serde_json::{json, Value};
use std::env::consts::{ARCH, OS};
use std::path::PathBuf;
use std::sync::Mutex;
use std::thread::JoinHandle;
use tokio::sync::oneshot;
use tracing::{info, warn};

/// Paths of the agent state inside the app's private storage.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AgentPaths {
    pub config: PathBuf,
    pub key: PathBuf,
    pub runtime_status: PathBuf,
}

struct RunningAgent {
    shutdown: oneshot::Sender<()>,
    thread: JoinHandle<()>,
}

static AGENT: Mutex<Option<RunningAgent>> = Mutex::new(None);

const SERVICE_NAME: &str = "hecate-lampad (Android foreground service)";

/// True while the pull-loop thread is alive.
pub fn is_running() -> bool {
    AGENT
        .lock()
        .map(|guard| guard.as_ref().is_some_and(|agent| !agent.thread.is_finished()))
        .unwrap_or(false)
}

/// Start the long-running agent service on a dedicated thread.
///
/// Returns `false` when it is already running.
pub fn start(paths: AgentPaths) -> anyhow::Result<bool> {
    let mut guard = AGENT
        .lock()
        .map_err(|_| anyhow::anyhow!("agent lock poisoned"))?;
    if guard.as_ref().is_some_and(|agent| !agent.thread.is_finished()) {
        return Ok(false);
    }
    let (shutdown_tx, shutdown_rx) = oneshot::channel::<()>();
    let thread = std::thread::Builder::new()
        .name("lampad-agent".into())
        .spawn(move || {
            let runtime = match tokio::runtime::Builder::new_multi_thread()
                .worker_threads(2)
                .thread_name("lampad-worker")
                .enable_all()
                .build()
            {
                Ok(runtime) => runtime,
                Err(error) => {
                    warn!(%error, "failed to build agent runtime");
                    return;
                }
            };
            runtime.block_on(async move {
                let options = AgentRunOptions {
                    config_path: paths.config,
                    key_path: paths.key,
                    runtime_status_path: paths.runtime_status,
                };
                tokio::select! {
                    _ = run_agent_service(options) => {}
                    _ = shutdown_rx => info!("agent service stop requested"),
                }
            });
            runtime.shutdown_timeout(std::time::Duration::from_secs(3));
            info!("agent service stopped");
        })
        .context("failed to spawn agent thread")?;
    *guard = Some(RunningAgent {
        shutdown: shutdown_tx,
        thread,
    });
    Ok(true)
}

/// Request the agent loop to stop and wait for its thread to exit.
pub fn stop() -> bool {
    let running = AGENT.lock().ok().and_then(|mut guard| guard.take());
    match running {
        Some(agent) => {
            let _ = agent.shutdown.send(());
            let _ = agent.thread.join();
            true
        }
        None => false,
    }
}

fn block_on<F: std::future::Future>(future: F) -> anyhow::Result<F::Output> {
    let runtime = tokio::runtime::Builder::new_current_thread()
        .enable_all()
        .build()
        .context("failed to build runtime")?;
    Ok(runtime.block_on(future))
}

/// Enroll this device; returns `{agent_id, state, reenroll}`.
pub fn enroll(
    paths: &AgentPaths,
    server_url: &str,
    token: &str,
    custom_tags: Vec<String>,
) -> anyhow::Result<Value> {
    let server_url = server_url.trim().trim_end_matches('/').to_string();
    if !server_url.starts_with("https://") && !server_url.starts_with("http://") {
        anyhow::bail!("server URL must start with https://");
    }
    let token = token.trim().to_string();
    if token.is_empty() {
        anyhow::bail!("enrollment token is empty");
    }
    if let Some(parent) = paths.config.parent() {
        std::fs::create_dir_all(parent).context("failed to create config directory")?;
    }

    // The key lives at its default location: let the core generate it on first enrollment
    // (an "explicit" path would require a pre-existing key).
    let prep = prepare_agent_enrollment(&paths.config, &paths.key, &paths.key, false)?;
    let tags = collect_agent_tags(&custom_tags)?;
    let request = build_enroll_request(
        token,
        &prep.keypair,
        local_hostname(),
        OS.to_string(),
        ARCH.to_string(),
        tags,
        prep.existing_agent_id,
    );
    info!(server = %server_url, reenroll = prep.reenroll, "submitting enrollment request");
    let public_key = prep.keypair.public_key_base64();
    let reenroll = prep.reenroll;
    let response = block_on(submit_enrollment(
        server_url,
        paths.config.clone(),
        paths.key.clone(),
        request,
        custom_tags,
        &public_key,
        "the agent starts automatically",
        prep.existing_agent_id,
        prep.reenroll,
        prep.key_backup,
    ))??;
    Ok(json!({
        "agent_id": response.agent_id,
        "state": response.state,
        "reenroll": reenroll,
    }))
}

struct AndroidServiceProbe;

impl ServiceProbe for AndroidServiceProbe {
    fn probe(&self) -> ServiceReport {
        let running = is_running();
        ServiceReport {
            name: SERVICE_NAME.into(),
            status: if running {
                ServiceStatus::Active
            } else {
                ServiceStatus::Inactive
            },
            detail: None,
            runtime: None,
        }
    }
}

/// Full status report (local files, service, server reachability) as JSON.
pub fn status(paths: &AgentPaths) -> anyhow::Result<Value> {
    let report = block_on(collect_status(
        StatusOptions {
            config_path: paths.config.clone(),
            key_path: paths.key.clone(),
            service_name: SERVICE_NAME.into(),
            service_start_hint: "open the Hecate Lampad app and start the agent".into(),
            enroll_hint: "scan the enrollment QR code in the Hecate Lampad app".into(),
            runtime_status_path: paths.runtime_status.clone(),
        },
        &AndroidServiceProbe,
    ))?;
    Ok(serde_json::to_value(report)?)
}

/// Stop the agent and delete local enrollment material.
pub fn forget(paths: &AgentPaths) -> anyhow::Result<Value> {
    stop();
    let report = forget_agent_enrollment(ForgetEnrollmentOptions {
        config_path: paths.config.clone(),
        key_path: paths.key.clone(),
        runtime_status_path: paths.runtime_status.clone(),
    })?;
    Ok(json!({
        "removed_config": report.removed_config,
        "removed_key": report.removed_key,
        "removed_runtime_status": report.removed_runtime_status,
        "had_agent_id": report.had_agent_id,
    }))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn temp_paths(dir: &std::path::Path) -> AgentPaths {
        AgentPaths {
            config: dir.join("config.toml"),
            key: dir.join("agent.key"),
            runtime_status: dir.join("status.json"),
        }
    }

    fn scratch_dir(name: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!(
            "hecate-lampad-android-test-{name}-{}",
            std::process::id()
        ));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        dir
    }

    #[test]
    fn enroll_validates_inputs_before_network() {
        let dir = scratch_dir("enroll");
        let paths = temp_paths(&dir);
        let err = enroll(&paths, "ftp://example", "tok", vec![]).unwrap_err();
        assert!(err.to_string().contains("https://"));
        let err = enroll(&paths, "https://example", "  ", vec![]).unwrap_err();
        assert!(err.to_string().contains("token"));
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn first_enrollment_generates_key_before_contacting_server() {
        let dir = scratch_dir("first-enroll");
        let paths = temp_paths(&dir);
        // Port 9 on localhost is closed: enrollment must fail on the network, not on the key.
        let err = enroll(&paths, "https://127.0.0.1:9", "token", vec![]).unwrap_err();
        let message = format!("{err:#}");
        assert!(!message.contains("not found"), "{message}");
        assert!(paths.key.exists(), "agent key should be generated");
        assert!(!paths.config.exists());
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn forget_reports_removed_files() {
        let dir = scratch_dir("forget");
        let paths = temp_paths(&dir);
        std::fs::write(&paths.key, b"k").unwrap();
        let report = forget(&paths).unwrap();
        assert_eq!(report["removed_key"], true);
        assert_eq!(report["removed_config"], false);
        assert!(!paths.key.exists());
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn status_without_enrollment_reports_missing_config() {
        let dir = scratch_dir("status");
        let paths = temp_paths(&dir);
        let report = status(&paths).unwrap();
        assert_eq!(report["service"]["status"], "inactive");
        assert!(report["local"]["agent_id"].is_null());
        let _ = std::fs::remove_dir_all(dir);
    }
}

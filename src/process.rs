//! Copyright (C) 2026 Gaultier HUBERT
//! SPDX-License-Identifier: GPL-3.0-or-later

//! Bounded child-process execution for `desktop.shell.run` and `su` elevation.

use serde_json::{json, Value};
use std::collections::HashMap;
use std::io::Read;
use std::process::{Command, Stdio};
use std::time::{Duration, Instant};

/// Parsed `{argv, cwd, env, timeout_secs}` request.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ExecRequest {
    pub argv: Vec<String>,
    pub cwd: Option<String>,
    pub env: HashMap<String, String>,
    pub timeout: Duration,
}

impl ExecRequest {
    pub fn from_params(params: &Value) -> Result<Self, String> {
        let argv: Vec<String> = params
            .get("argv")
            .and_then(Value::as_array)
            .ok_or("argv required")?
            .iter()
            .map(|value| {
                value
                    .as_str()
                    .map(str::to_string)
                    .ok_or_else(|| "argv entries must be strings".to_string())
            })
            .collect::<Result<_, _>>()?;
        if argv.is_empty() {
            return Err("argv must not be empty".into());
        }
        let cwd = params
            .get("cwd")
            .and_then(Value::as_str)
            .filter(|cwd| !cwd.is_empty() && *cwd != ".")
            .map(str::to_string);
        let env = params
            .get("env")
            .and_then(Value::as_object)
            .map(|object| {
                object
                    .iter()
                    .filter_map(|(key, value)| Some((key.clone(), value.as_str()?.to_string())))
                    .collect()
            })
            .unwrap_or_default();
        let timeout_secs = params
            .get("timeout_secs")
            .and_then(Value::as_u64)
            .unwrap_or(30)
            .clamp(1, 3600);
        Ok(Self {
            argv,
            cwd,
            env,
            timeout: Duration::from_secs(timeout_secs),
        })
    }
}

/// Run argv, returning `{stdout, stderr, exit_code}`; a timeout kills the child
/// and reports exit code 124 like `shell.run`.
pub fn run(request: &ExecRequest) -> Result<Value, String> {
    let mut command = Command::new(&request.argv[0]);
    command
        .args(&request.argv[1..])
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped());
    if let Some(cwd) = &request.cwd {
        command.current_dir(cwd);
    }
    for (key, value) in &request.env {
        command.env(key, value);
    }
    let mut child = command
        .spawn()
        .map_err(|error| format!("exec {}: {error}", request.argv[0]))?;

    let stdout_pipe = child.stdout.take();
    let stderr_pipe = child.stderr.take();
    let stdout_reader = std::thread::spawn(move || read_all(stdout_pipe));
    let stderr_reader = std::thread::spawn(move || read_all(stderr_pipe));

    let deadline = Instant::now() + request.timeout;
    let mut timed_out = false;
    let status = loop {
        match child.try_wait() {
            Ok(Some(status)) => break Some(status),
            Ok(None) if Instant::now() >= deadline => {
                let _ = child.kill();
                let _ = child.wait();
                timed_out = true;
                break None;
            }
            Ok(None) => std::thread::sleep(Duration::from_millis(25)),
            Err(error) => return Err(format!("wait {}: {error}", request.argv[0])),
        }
    };

    let stdout = stdout_reader.join().unwrap_or_default();
    let mut stderr = stderr_reader.join().unwrap_or_default();
    let exit_code = if timed_out {
        if !stderr.is_empty() {
            stderr.push('\n');
        }
        stderr.push_str(&format!(
            "process timed out after {}s",
            request.timeout.as_secs()
        ));
        124
    } else {
        status.and_then(|status| status.code()).unwrap_or(-1)
    };
    Ok(json!({ "stdout": stdout, "stderr": stderr, "exit_code": exit_code }))
}

fn read_all<R: Read>(pipe: Option<R>) -> String {
    let mut buffer = Vec::new();
    if let Some(mut pipe) = pipe {
        let _ = pipe.read_to_end(&mut buffer);
    }
    String::from_utf8_lossy(&buffer).into_owned()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_request_defaults() {
        let request = ExecRequest::from_params(&json!({"argv": ["id"], "cwd": "."})).unwrap();
        assert_eq!(request.argv, vec!["id"]);
        assert_eq!(request.cwd, None);
        assert_eq!(request.timeout, Duration::from_secs(30));
        assert!(request.env.is_empty());
    }

    #[test]
    fn rejects_bad_argv() {
        assert!(ExecRequest::from_params(&json!({})).is_err());
        assert!(ExecRequest::from_params(&json!({"argv": []})).is_err());
        assert!(ExecRequest::from_params(&json!({"argv": [1]})).is_err());
    }

    #[test]
    fn clamps_timeout_and_reads_env() {
        let request = ExecRequest::from_params(
            &json!({"argv": ["x"], "timeout_secs": 99999, "env": {"A": "1", "B": 2}}),
        )
        .unwrap();
        assert_eq!(request.timeout, Duration::from_secs(3600));
        assert_eq!(request.env.get("A").map(String::as_str), Some("1"));
        assert!(!request.env.contains_key("B"));
    }

    #[test]
    fn runs_process_and_captures_output() {
        let argv: Vec<String> = if cfg!(windows) {
            vec!["cmd".into(), "/C".into(), "echo hello".into()]
        } else {
            vec!["sh".into(), "-c".into(), "echo hello; echo oops >&2; exit 3".into()]
        };
        let result = run(&ExecRequest {
            argv,
            cwd: None,
            env: HashMap::new(),
            timeout: Duration::from_secs(10),
        })
        .unwrap();
        assert!(result["stdout"].as_str().unwrap().contains("hello"));
        if !cfg!(windows) {
            assert_eq!(result["exit_code"], 3);
            assert!(result["stderr"].as_str().unwrap().contains("oops"));
        }
    }

    #[test]
    fn missing_binary_is_an_error() {
        let result = run(&ExecRequest {
            argv: vec!["/definitely/not/a/binary".into()],
            cwd: None,
            env: HashMap::new(),
            timeout: Duration::from_secs(1),
        });
        assert!(result.is_err());
    }
}

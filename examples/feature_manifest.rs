//! Copyright (C) 2026 Gaultier HUBERT
//! SPDX-License-Identifier: GPL-3.0-or-later

//! Generate `features/android/feature.json`.
//!
//! Command definitions shared with other features are copied verbatim from
//! their manifests: the server upserts definitions by name, so any drift would
//! overwrite the agent/desktop definitions when the android feature installs.
//!
//! cargo run --example feature_manifest -- ../hecate-lampad/features/agent/feature.json \
//!     ../hecate-lampad/features/desktop/feature.json > features/android/feature.json

use serde_json::{json, Value};

/// Agent commands that have no meaning on Android (no helpers to install).
const SKIPPED_AGENT_COMMANDS: &[&str] = &["helper.install"];

fn load(path: &str) -> Value {
    let text = std::fs::read_to_string(path).unwrap_or_else(|error| panic!("read {path}: {error}"));
    serde_json::from_str(&text).unwrap_or_else(|error| panic!("parse {path}: {error}"))
}

fn commands(manifest: &Value) -> Vec<Value> {
    manifest["commands"].as_array().cloned().unwrap_or_default()
}

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let [agent_path, desktop_path] = args.as_slice() else {
        eprintln!("usage: feature_manifest <agent/feature.json> <desktop/feature.json>");
        std::process::exit(2);
    };
    let mut all: Vec<Value> = commands(&load(agent_path))
        .into_iter()
        .filter(|command| {
            !SKIPPED_AGENT_COMMANDS.contains(&command["name"].as_str().unwrap_or_default())
        })
        .collect();
    all.extend(commands(&load(desktop_path)));
    all.extend(hecate_lampad_core::commands::android::android_manifest_commands());

    let lines: Vec<String> = all
        .iter()
        .map(|command| serde_json::to_string(command).expect("serialize command"))
        .collect();
    let tail = json!({
        "mcp": {"skills": ["desktop-commands"], "rules": []},
        "artifacts": [],
        "helper": null,
        "depends_on": []
    });
    let tail = serde_json::to_string(&tail).expect("serialize tail");
    println!(
        "{{\"id\":\"android\",\"kind\":\"agent\",\"version\":\"0.0.0\",\"platforms\":[\"android\"],\"commands\":[\n{}\n],{}",
        lines.join(",\n"),
        &tail[1..]
    );
}

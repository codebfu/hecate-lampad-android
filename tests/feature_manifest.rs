//! Copyright (C) 2026 Gaultier HUBERT
//! SPDX-License-Identifier: GPL-3.0-or-later

//! `features/android/feature.json` must match the core command specs and the
//! server's manifest rules (regenerate with `cargo run --example feature_manifest`).

use hecate_lampad_core::commands::android::android_manifest_commands;
use serde_json::Value;
use std::collections::HashSet;

fn manifest() -> Value {
    let text = std::fs::read_to_string(concat!(
        env!("CARGO_MANIFEST_DIR"),
        "/features/android/feature.json"
    ))
    .expect("read feature.json");
    serde_json::from_str(&text).expect("valid JSON")
}

#[test]
fn identifies_android_agent_feature() {
    let manifest = manifest();
    assert_eq!(manifest["id"], "android");
    assert_eq!(manifest["kind"], "agent");
    assert_eq!(manifest["platforms"], serde_json::json!(["android"]));
    assert!(manifest["helper"].is_null());
}

#[test]
fn android_commands_match_core_specs() {
    let manifest = manifest();
    let declared: Vec<&Value> = manifest["commands"]
        .as_array()
        .unwrap()
        .iter()
        .filter(|command| command["name"].as_str().unwrap().starts_with("android."))
        .collect();
    let expected = android_manifest_commands();
    assert_eq!(declared.len(), expected.len());
    for (declared, expected) in declared.iter().zip(expected.iter()) {
        assert_eq!(*declared, expected);
    }
}

#[test]
fn commands_are_unique_and_valid_for_the_server() {
    let manifest = manifest();
    let mut names = HashSet::new();
    for command in manifest["commands"].as_array().unwrap() {
        let name = command["name"].as_str().unwrap();
        assert!(names.insert(name), "duplicate {name}");
        assert!(
            matches!(command["risk_level"].as_str(), Some("low" | "high")),
            "{name} risk level"
        );
        assert_eq!(command["input_schema"]["type"], "object", "{name}");
    }
    for required in ["system.info", "shell.run", "agent.update", "desktop.screenshot", "desktop.click"] {
        assert!(names.contains(required), "missing {required}");
    }
    assert!(!names.contains("helper.install"));
}

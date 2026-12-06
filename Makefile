.PHONY: help prerequisites build test test-rust test-android apk manifest clean

# Override GRADLE_USER_HOME (e.g. on a data drive) to relocate Gradle caches.
GRADLE_USER_HOME ?= $(HOME)/.gradle
export GRADLE_USER_HOME
HECATE_AGENT_VERSION ?= $(shell sed -n 's/^version = "\(.*\)"/\1/p' Cargo.toml | head -n1)
export HECATE_AGENT_VERSION

help:
	@echo "hecate-lampad-android — Android lampad (APK + Rust JNI library)"
	@echo ""
	@echo "Targets:"
	@echo "  help           Show this help (default)"
	@echo "  prerequisites  Verify cargo, cargo-ndk, Android targets and JAVA_HOME"
	@echo "  build          Build the debug APK (includes the Rust library)"
	@echo "  test           Run Rust host tests and Kotlin unit tests"
	@echo "  apk            Build the release APK into dist/"
	@echo "  manifest       Regenerate features/android/feature.json"
	@echo "  clean          Remove build artifacts"

prerequisites:
	@command -v cargo >/dev/null 2>&1 || { echo "Error: cargo not found"; exit 1; }
	@command -v cargo-ndk >/dev/null 2>&1 || { echo "Error: cargo-ndk not found (cargo install cargo-ndk)"; exit 1; }
	@rustup target list --installed | grep -q aarch64-linux-android || { echo "Error: rustup target add aarch64-linux-android x86_64-linux-android"; exit 1; }
	@test -n "$$JAVA_HOME" || { echo "Error: JAVA_HOME must point to a JDK 17"; exit 1; }
	cargo fetch

build: prerequisites
	cd android && bash gradlew --no-daemon :app:assembleDebug

test-rust:
	cargo test

test-android:
	cd android && bash gradlew --no-daemon -PskipCargo=true :app:testDebugUnitTest

test: test-rust test-android

apk: prerequisites
	bash scripts/package-apk.sh

manifest:
	cargo run -q --example feature_manifest -- ../hecate-lampad/features/agent/feature.json ../hecate-lampad/features/desktop/feature.json > features/android/feature.json

clean:
	cargo clean
	cd android && bash gradlew --no-daemon clean
	rm -rf dist android/app/src/main/jniLibs

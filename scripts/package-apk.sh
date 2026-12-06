#!/usr/bin/env bash
# Copyright (C) 2026 Gaultier HUBERT
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Build the release APK (Rust JNI library for arm64-v8a + x86_64, then Gradle)
# into dist/hecate-lampad-<version>-android.apk with a .sha256 file.
#
# Environment:
#   VERSION / HECATE_AGENT_VERSION  package version (default: Cargo.toml version)
#   REQUIRE_RELEASE_SIGNING=1       fail unless android/keystore.properties exists
#                                   (always set in CI: never publish debug-signed APKs)
#
# Requirements: JAVA_HOME (JDK 17), ANDROID_HOME (SDK with NDK 28.2.13676358),
# cargo-ndk, Rust targets aarch64-linux-android and x86_64-linux-android.
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
version="${HECATE_AGENT_VERSION:-${VERSION:-}}"
version="${version#v}"
if [[ -z "${version}" ]]; then
  version="$(sed -n 's/^version = "\(.*\)"/\1/p' "${repo_root}/Cargo.toml" | head -n1)"
fi
: "${version:?cannot resolve the package version}"
export HECATE_AGENT_VERSION="${version}"

if [[ ! -f "${repo_root}/android/keystore.properties" ]]; then
  if [[ "${REQUIRE_RELEASE_SIGNING:-0}" == "1" ]]; then
    echo "error: android/keystore.properties is required for a release build" >&2
    exit 1
  fi
  echo "warning: android/keystore.properties missing; APK will be debug-signed (do not publish)" >&2
fi

cd "${repo_root}/android"
bash gradlew --no-daemon :app:assembleRelease

mkdir -p "${repo_root}/dist"
rm -f "${repo_root}"/dist/*.apk "${repo_root}"/dist/*.apk.sha256
output="${repo_root}/dist/hecate-lampad-${version}-android.apk"
cp app/build/outputs/apk/release/app-release.apk "${output}"
(cd "${repo_root}/dist" && sha256sum "$(basename "${output}")" > "$(basename "${output}").sha256")
echo "${output}"

#!/usr/bin/env bash
# Copyright (C) 2026 Gaultier HUBERT
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Install the Android SDK packages the build needs (idempotent).
# Works with both sdkmanager package id styles: legacy `a;b` and Android CLI `a/b`.
set -euo pipefail

: "${ANDROID_HOME:?ANDROID_HOME must point to the Android SDK}"
sdkmanager="${SDKMANAGER:-${ANDROID_HOME}/cmdline-tools/latest/bin/sdkmanager}"
packages=("platforms;android-36" "build-tools;36.0.0" "ndk;28.2.13676358")

yes | "${sdkmanager}" --sdk_root="${ANDROID_HOME}" --licenses >/dev/null 2>&1 || true

if ! "${sdkmanager}" --sdk_root="${ANDROID_HOME}" "${packages[@]}" >/tmp/sdkmanager.log 2>&1 \
  || grep -q "not found" /tmp/sdkmanager.log; then
  echo "retrying with Android CLI package ids" >&2
  "${sdkmanager}" --sdk_root="${ANDROID_HOME}" "${packages[@]//;//}"
fi

test -d "${ANDROID_HOME}/ndk/28.2.13676358" || { echo "NDK 28.2.13676358 missing" >&2; exit 1; }
test -d "${ANDROID_HOME}/platforms/android-36" || { echo "platform android-36 missing" >&2; exit 1; }
echo "Android SDK ready in ${ANDROID_HOME}"

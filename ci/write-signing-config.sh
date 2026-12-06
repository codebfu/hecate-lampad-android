#!/usr/bin/env bash
# Copyright (C) 2026 Gaultier HUBERT
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Materialize the APK release signing key from CI secrets into
# android/release.jks + android/keystore.properties (both git-ignored).
#
# Required environment (GitHub secrets):
#   ANDROID_SIGNING_KEYSTORE_B64   base64 of the PKCS12/JKS keystore
#   ANDROID_SIGNING_STORE_PASSWORD
#   ANDROID_SIGNING_KEY_ALIAS
#   ANDROID_SIGNING_KEY_PASSWORD
# The key must never change: Android refuses updates signed with another key.
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
: "${ANDROID_SIGNING_KEYSTORE_B64:?ANDROID_SIGNING_KEYSTORE_B64 secret is required}"
: "${ANDROID_SIGNING_STORE_PASSWORD:?ANDROID_SIGNING_STORE_PASSWORD secret is required}"
: "${ANDROID_SIGNING_KEY_ALIAS:?ANDROID_SIGNING_KEY_ALIAS secret is required}"
: "${ANDROID_SIGNING_KEY_PASSWORD:?ANDROID_SIGNING_KEY_PASSWORD secret is required}"

umask 077
printf '%s' "${ANDROID_SIGNING_KEYSTORE_B64}" | base64 -d > "${repo_root}/android/release.jks"
cat > "${repo_root}/android/keystore.properties" <<PROPS
storeFile=release.jks
storePassword=${ANDROID_SIGNING_STORE_PASSWORD}
keyAlias=${ANDROID_SIGNING_KEY_ALIAS}
keyPassword=${ANDROID_SIGNING_KEY_PASSWORD}
PROPS
echo "Release signing configured"

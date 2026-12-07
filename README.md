# hecate-lampad-android

Android Hecate Lampad agent. Like the other lampads it **pulls** signed work from the
control plane and never accepts inbound connections. Everything ships in one APK: the
shared `hecate-lampad-core` runs in-process (Rust JNI library) and the app provides
screen capture and input itself — no separate desktop helper.

## How it works

```
Hecate ──signed tasks──▶ hecate-lampad-core (Rust, pull loop)
                              │  host_bridge (in-process)
                              ▼
                 AndroidHost (Rust: sessions, window wait, su, shell.run)
                              │  JNI: HostBridge.call(method, json, bytes) → frame
                              ▼
          Kotlin: AccessibilityService · PackageInstaller · Shizuku · DevicePolicyManager
```

- `desktop.*` commands keep their desktop semantics: click = tap, right click =
  long-press, drag/scroll = swipe, `desktop.type` sets text on the focused field.
- `android.*` commands cover what desktops lack (see `features/android/feature.json`).
- The app publishes feature `android` (kind `agent`, installer `apk`); the server maps
  the `agent` component of `os:android` machines to it, so the APK has its own versions.

## Capabilities by privilege level

| Feature | No extra privilege | Shizuku | Root | Device owner |
|---|---|---|---|---|
| Screenshots, taps, swipes, text, UI tree | ✅ accessibility service | ✅ (`screencap`/`input` fallback) | ✅ | — |
| Multi-touch: `android.pinch`, `android.gesture` (up to 10 fingers) | ✅ accessibility service | ❌ (`input` is single-pointer) | ❌ | — |
| Arbitrary key events (`tab`, arrows, combos) | ❌ | ✅ | ✅ | — |
| `shell.run` | app user | elevated | elevated (`su -c`) | — |
| `system.reboot` | ❌ | ✅ | ✅ | ✅ |
| `android.app.stop` | ❌ | ✅ | ✅ | ❌ |
| Silent APK install/uninstall | ❌ (prompt on device) | ✅ | ✅ | ✅ |
| `agent.update` | prompt once, then silent (installer of record) | silent | silent | silent |

Privileges are probed at runtime and reported as machine tags `android:shizuku`,
`android:root` and `android:device-owner`; `gui:ready` + `display:android` appear when
screen control is possible.

## Remote unlock (opt-in)

`android.screen.unlock` (high risk; approval as configured in your Hecate grants) types the lock-screen PIN or
password into the keyguard through the accessibility service; `android.screen.lock` locks
the screen. Remote unlock is **off by default** and is enabled only on the device, in
*Hecate Lampad → Remote unlock…*, after an explicit risk acknowledgement:

- the code is stored on the device only, encrypted with a non-exportable Android Keystore
  key; it is never sent to or through Hecate and never logged;
- one attempt per command, never retried; a failed attempt disables the feature and
  erases the code (re-enable it on the device);
- nothing is typed when the lock type on screen (PIN, password, pattern) does not match
  the stored type; pattern locks are not supported;
- it cannot work after a reboot until the device has been unlocked once by hand, and it
  never re-locks automatically (use `android.screen.lock`);
- never store a duress (wipe) PIN or password.

## Setup on a device

1. Install the APK (from Hecate → Machines → Enrollment → *Latest packages*).
2. Open **Hecate Lampad** and grant the checklist items: notifications, accessibility
   service, unrestricted battery, install apps, all files access (for `file.*`).
3. Enroll: in Hecate create an enrollment token and scan the **QR code** shown under
   *Android* (or type the server URL and token). Only `https` servers are accepted from QR
   codes.
4. Optional: start [Shizuku](https://shizuku.rikka.app/) and tap *Grant*, use a rooted
   device, or provision device owner on a freshly reset device:
   `adb shell dpm set-device-owner io.github.codebfu.hecate.lampad/.LampadDeviceAdminReceiver`

## Build

Requirements: Rust + `cargo-ndk` + targets `aarch64-linux-android` and
`x86_64-linux-android`, JDK 17 (`JAVA_HOME`), Android SDK with NDK `28.2.13676358`
(`android/local.properties` → `sdk.dir=...`).

```bash
make test     # Rust host tests + Kotlin unit tests
make build    # debug APK: android/app/build/outputs/apk/debug/app-debug.apk
make apk      # release APK: dist/hecate-lampad-<version>-android.apk
```

Release signing reads `android/keystore.properties` (never committed):

```properties
storeFile=/path/to/release.jks
storePassword=...
keyAlias=lampad
keyPassword=...
```

Keep the same signing key forever: Android refuses updates signed with another key.

Manual publish (the APK holds both ABIs, so add it for each architecture):

```bash
hecate-repo add-agent --repo <repo> --feature-json features/android/feature.json --artifact dist/hecate-lampad-0.1.0-android.apk --os android --arch aarch64 --installer-type apk
hecate-repo add-agent --repo <repo> --feature-json features/android/feature.json --artifact dist/hecate-lampad-0.1.0-android.apk --os android --arch x86_64 --installer-type apk
```

`Cargo.toml` uses `hecate-lampad-core` by local path (`../hecate-lampad-core`); CI checks
the core out next to this repository at the ref in `ci/hecate-lampad-core.ref`. Pin that
file to a commit SHA for reproducible releases (`cargo build --locked` relies on it).

## CI / release

| Workflow | Trigger | What it does |
|---|---|---|
| `ci.yml` | push / PR on `master` | Rust tests; Gradle unit tests, Android Lint and debug APK (uploaded as an artifact) |
| `release.yml` | GitHub release `vX.Y.Z` published | Signed release APK + `.sha256` attached to the release |
| `publish-feature-repo.yml` | GitHub release published, or manual with a tag | Signed APK published to the feature repository (feature `android`, os `android`, arch `aarch64` and `x86_64`, installer `apk`) through `hecate-repo/ci/publish-to-repo-ftp.sh` |

The release tag is the package version (`HECATE_AGENT_VERSION` → APK `versionName`,
`versionCode = major·10⁶ + minor·10³ + patch`, and the version reported by the agent).

Repository secrets:

| Secret / variable | Used by |
|---|---|
| `ANDROID_SIGNING_KEYSTORE_B64` | base64 of the release keystore (`base64 -w0 release.jks`) |
| `ANDROID_SIGNING_STORE_PASSWORD`, `ANDROID_SIGNING_KEY_ALIAS`, `ANDROID_SIGNING_KEY_PASSWORD` | release signing |
| `hecate_REPO_SIGNING_KEY_B64`, `hecate_REPO_FTP_USER`, `hecate_REPO_FTP_PASSWORD` (secrets) and `hecate_REPO_FTP_HOST`, `hecate_REPO_FTP_REMOTE_DIR`, `hecate_REPO_FTP_PORT`, `hecate_REPO_FTP_PROTOCOL` (variables) | feature repository publish (same as the other lampad repositories) |

Release builds fail when the signing secrets are missing (`REQUIRE_RELEASE_SIGNING=1`):
a debug-signed APK is never published.

### Debug hook

Debug builds include a receiver that runs one host-bridge call from adb (requires the
adb shell, `DUMP` permission):

```bash
adb shell am broadcast -a io.github.codebfu.hecate.lampad.DEBUG_CALL -n io.github.codebfu.hecate.lampad/.DebugBridgeReceiver --es method desktop.screenshot --es params '{}'
adb logcat -s HecateLampadDebug
```

## Documentation

- Product docs: [Hecate wiki](https://github.com/codebfu/hecate/wiki) · [Agents (Lampad)](https://github.com/codebfu/hecate/wiki/Agents-Lampad)
- Ecosystem: [docs/ecosystem.md](https://github.com/codebfu/hecate/blob/master/docs/ecosystem.md)

## License

GPL-3.0-or-later — Copyright (C) 2026 Gaultier HUBERT.

See [LICENSE](LICENSE).

# Changelog

## 0.3.0 — 2026-12-07

- Multi-touch through the accessibility service: `android.pinch` (two-finger zoom in/out
  around a point, configurable distances, axis angle and duration) and `android.gesture`
  (up to 10 simultaneous finger strokes with per-finger paths, start delay and duration:
  rotations, multi-finger swipes, custom gestures). Points are kept on screen; both need
  the accessibility service (`input` through Shizuku/root is single-pointer).

## 0.2.2 — 2026-12-07

- Fix `android.screen.unlock` on phones with an under-display fingerprint sensor (Pixel,
  GrapheneOS): the swipe that reveals the bouncer now avoids the device-entry icon, which
  otherwise took the gesture as a sensor touch. Each retry uses another lane, and the
  unlock waits longer after leaving always-on display.

## 0.2.1 — 2026-12-07

- Correct the remote unlock risk warning (EN/FR) and docs: `android.screen.unlock` is a
  high-risk command like `shell.run`; whether it waits for operator approval is decided by
  the Hecate grants (`requires_approval_for_shell`), not forced by the agent. The device-side
  opt-in remains the only agent gate.

## 0.2.0 — 2026-12-07

- Opt-in remote unlock: `android.screen.unlock` (high risk) types the
  lock-screen PIN or password stored on the device (Android Keystore encrypted, never sent
  to Hecate) into the keyguard; one attempt, never retried, auto-disabled on failure.
  Enabled from a dedicated screen with an explicit risk warning (FLAG_SECURE).
- `android.screen.lock` locks the screen; `android.status` reports `remote_unlock_enabled`
  and `remote_unlock_type`.
- French translation of the app strings.

## 0.1.1 — 2026-12-07

- Fix the QR code scanner crashing on open (`NoClassDefFoundError: androidx.core.content.ContextCompat`): zxing-android-embedded needs `androidx.core` at runtime but does not ship it.

## 0.1.0 — 2026-12-06

- Initial Android lampad: a single APK (minSdk 30, arm64-v8a + x86_64) embedding
  hecate-lampad-core through a Rust JNI library and an in-process host bridge.
- Enrollment by form, `hecate-lampad://enroll` deep link, or QR code scan; foreground
  service with boot/update restart and optional wake lock.
- `desktop.*` commands without a helper: accessibility screenshots, taps, long-press,
  swipes, text input, keys, windows, app launch, frame sessions (shell `input`/`screencap`
  fallback with root or Shizuku).
- `android.*` commands: status, global keys, screen wake, accessibility tree dump/click,
  package list/install/uninstall/stop, intent start.
- Optional privileges detected at runtime (root `su`, Shizuku, device owner) and reported
  as `android:*` tags; they unlock elevated `shell.run`, `system.reboot`, silent installs.
- `agent.update` installs the signed APK through PackageInstaller (silent as device owner
  or installer of record, `pm install` with root/Shizuku, otherwise confirmed on device).
- CI: Rust tests, Gradle unit tests, Android Lint and debug APK on every push; signed release
  APK attached to GitHub releases and published to the feature repository (aarch64 + x86_64).

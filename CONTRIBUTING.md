# Contributing

Thank you for contributing to hecate-lampad-android.

## Development setup

1. Install [Rust](https://rustup.rs) (stable toolchain), `cargo install cargo-ndk`, and
   `rustup target add aarch64-linux-android x86_64-linux-android`.
2. Install a JDK 17 and the Android SDK with NDK `28.2.13676358`, platform 36 and build-tools 36.
3. Run `make test` (Rust host tests + Kotlin unit tests) and `make build` (debug APK).

## Pull requests

- Target the `master` branch.
- Keep changes focused; include tests when behavior changes.
- When `android.*` commands change in hecate-lampad-core, run `make manifest` and commit
  `features/android/feature.json` (a test fails when it drifts).
- Version bumps happen via GitHub Releases (`vX.Y.Z`), not direct commits to `master`.

## License

By contributing, you agree that your contributions are licensed under GPL-3.0-or-later.

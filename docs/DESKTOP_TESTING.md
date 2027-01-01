# Shuno Desktop — Testing & Verification Report

**Date:** 1 January 2027
**Environment:** Linux x86_64 (Ubuntu 24.04), Rust 1.100.0 (CI pinned to 1.101.0)

## Automated Checks (Verified Locally)
| Check | Command | Result |
|---|---|---|
| Rust Core (`shuno-core`) | `cargo test --manifest-path rust/Cargo.toml -p shuno-core` | **PASS** (19/19 passed) |
| Desktop Unit Tests | `cargo test --locked -p shuno-desktop` | **PASS** (23/23 passed in 0.03s) |
| Clippy (`-D warnings`) | `cargo clippy --locked --all-targets -- -D warnings` | **PASS** (0 warnings) |
| Brand Generator Parity | `cargo run --locked -p xtask -- brand --check` | **PASS** |
| i18n Key Parity (`bn`/`en`) | `cargo run --locked -p xtask -- check-i18n` | **PASS** (116 keys matched) |
| Privacy Network Audit | `cargo run --locked -p xtask -- check-network` | **PASS** (network restricted to `data/languages.rs` & `data/updates.rs`) |
| CLI Doctor | `shuno doctor` | **PASS** (all 4 models, audio, permissions reported cleanly) |
| TinyASR WebAssembly (`site/`) | `wasm32-unknown-unknown` + `simd128` | **PASS** (758 KB binary; 5.8s Bangla clip transcribed in **3.60 s** -> `এভাবে কলম মানুষের কাছে বন্ধুত্বে পরিণত হল।`) |

## Cross-Platform CI Matrix (`.github/workflows/desktop.yml`)
- **Windows:** `windows-2022` (x64) & `windows-11-arm` (ARM64) — builds static-CRT slim `.exe`, runs `shuno --version` & `shuno doctor`, publishes to `desktop-qa-latest`.
- **Linux:** `ubuntu-22.04` (x64) & `ubuntu-22.04-arm` (ARM64) — builds slim binary, runs `shuno --version` & `shuno doctor`, publishes to `desktop-qa-latest`.
- **macOS:** `macos-26` (Apple Silicon) & `macos-26-intel` (Intel) — builds & signs `Shuno.app` via `xtask package`, verifies CLI, discards bundle (source-only, never published).

## Not Tested Locally (Requires Real Hardware / CI Runners)
- Real Windows UI, SmartScreen, WASAPI loopback, and SendInput into Notepad/Word/Chrome/VS Code (see `docs/DESKTOP_OWNER_TESTS.md`).
- Real macOS hardware build, Accessibility prompt, and macOS 14.6+ system audio capture (marked **Beta, not tried on a real Mac**; volunteer template in `.github/ISSUE_TEMPLATE/mac-volunteer-test.yml`).
- Real Linux GNOME/KDE Wayland desktop sessions (see `docs/DESKTOP_OWNER_TESTS.md`).

# Shuno (শুনো)

**Shuno (শুনো)** turns your voice into text, right on your **Android phone, Windows PC, Linux computer, or Mac**. No internet needed. Speak in Bangla, English, or mix both — it writes it down. Free and open source. No account, no ads, nothing leaves your device.

> **বাংলায়:** শুনো (Shuno) তোমার কথা সরাসরি লেখা করে দেয় — ফোন (Android) আর কম্পিউটার (Windows, Linux, macOS) সব জায়গায়। ইন্টারনেট বা অ্যাকাউন্ট লাগে না। বাংলা, ইংরেজি বা দুটো মিশিয়েই কথা বলা যায়।

## Try it in your browser (WebAssembly)

The landing page in [`site/`](site/) runs TinyASR directly inside your browser via WebAssembly (`site/shuno_tinyasr.wasm`) — zero audio leaves your device.

## Download

| System | File | Notes |
|---|---|---|
| Android | `Shuno-<version>.apk` | Slim APK; Bangla & English download on first launch |
| Windows 10 & 11 (x64 / ARM64) | `Shuno-<version>-windows-x64.exe` | Single `.exe`, no installer. On SmartScreen: **More info → Run anyway** |
| Linux (x64 / ARM64) | `Shuno-<version>-linux-x64` | Single binary (Ubuntu 22.04+, Debian 12+, Fedora, Arch). Run `./shuno --install` |
| macOS 13+ (Apple Silicon & Intel) | Source only | No published `.dmg`/`.app`. [Build it yourself](#macos) in one command |

All builds and `SHA256SUMS.txt` are published on the [Releases](https://github.com/r0ktlm/shuno/releases) page.

## Build Desktop Yourself

One repository holds all four apps. The speech engine in `rust/shuno-core` is shared.
Our code is pure Rust + Slint; SQLite is compiled in via `rusqlite` (`bundled`), and each OS's standard system libraries are used.

You need Git, Rust 1.101.0 from https://rustup.rs, and CMake.

| System | Extra build tools |
|---|---|
| Windows | Visual Studio Build Tools ("Desktop development with C++"), CMake, Git Bash |
| Ubuntu / Debian | `sudo apt install build-essential cmake pkg-config libasound2-dev libpulse-dev libfontconfig-dev libxkbcommon-dev libxkbcommon-x11-dev libwayland-dev libgl1-mesa-dev libxcb-shape0-dev libxcb-xfixes0-dev` |
| macOS | `xcode-select --install`, `brew install cmake` |

```bash
git clone https://github.com/r0ktlm/shuno.git
cd shuno
bash scripts/fetch-models.sh --cache-dir models/cache --unpack models/unpacked
cd desktop
# Slim binary (bundles core VAD + LID; downloads Bangla/English on first launch):
cargo build --release --locked -p shuno-desktop --features bundled-core
# Or fully offline binary with Bangla + English bundled inside:
cargo build --release --locked -p shuno-desktop --features bundled-models
```

### macOS

There is no pre-built Mac download because notarized distribution requires a paid Apple Developer account. Build and sign `Shuno.app` locally:

```bash
cd desktop
cargo run -p xtask --release -- package
cp -R dist/Shuno.app /Applications/
open /Applications/Shuno.app
```

Allow **Microphone** and **Accessibility** when prompted. After rebuilding a newer version with ad-hoc signing, remove Shuno from **System Settings → Privacy & Security → Accessibility** and add it again. See [`docs/BUILD_MACOS.md`](docs/BUILD_MACOS.md) for using a local self-signed certificate.

### Run Desktop Tests

```bash
cd desktop
cargo test --locked -p shuno-desktop
```

## Change the Logo

See [`docs/CHANGE_LOGO.md`](docs/CHANGE_LOGO.md) (Bangla & English).

## Privacy & License

- The network is used **only** when you open the Languages list, download a language model, or click **Check for updates**.
- Source code: **GPL-3.0-or-later**. Distributed desktop binaries (linked with Slint GPL-3.0-only): **GPLv3**. See [`NOTICE`](NOTICE) and [`LICENSE`](LICENSE).

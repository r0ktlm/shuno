# Building Shuno on macOS (Source-Only)

Shuno does not publish pre-built `.dmg` or `.app` downloads for macOS because notarized distribution requires a paid Apple Developer account. Instead, macOS users build and sign `Shuno.app` locally in one command.

## Requirements
- macOS 13.0 or newer (macOS 14.6+ for computer/call audio capture)
- Xcode Command Line Tools: `xcode-select --install`
- CMake (`brew install cmake`)
- Rust 1.101.0+ from https://rustup.rs

## Build & Install
```bash
git clone https://github.com/r0ktlm/shuno.git
cd shuno
bash scripts/fetch-models.sh --cache-dir models/cache --unpack models/unpacked
cd desktop
cargo run -p xtask --release -- package
cp -R dist/Shuno.app /Applications/
open /Applications/Shuno.app
```

## Permissions & Rebuilding
Allow **Microphone** and **Accessibility** when prompted.

Because the default build uses an ad-hoc signature (`codesign --force --sign -`), macOS treats each newly built version as a new app. After rebuilding a newer version:
1. Open **System Settings → Privacy & Security → Accessibility**
2. Select **Shuno** and click the minus (`-`) button to remove it
3. Click `+` and add `/Applications/Shuno.app` again

### Optional: Keep Permissions Across Rebuilds (Local Self-Signed Certificate)
If you rebuild frequently:
1. Open **Keychain Access → Certificate Assistant → Create a Certificate...**
2. Name: `Shuno Local Sign`, Identity Type: **Self Signed Root**, Certificate Type: **Code Signing**
3. Build with:
   ```bash
   SHUNO_SIGN_IDENTITY="Shuno Local Sign" cargo run -p xtask --release -- package
   ```

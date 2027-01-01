# Shuno Desktop — Engineering Decisions Log

Every deviation from or clarification of `DESKTOP_PLAN.md` is recorded here with its date and reason.

---

## 2027-01-01 — Owner Product & Packaging Decisions

1. **Slim release binary with bundled core VAD + LID (`--features bundled-core`):**
   - Per owner preference (matching Android v2 in `docs/DECISIONS.md`), default Windows and Linux release binaries bundle only `tinylid.bin.gz` + `silero_vad.onnx.gz` (~5.8 MB).
   - Bangla (`bn.tzf.gz`, ~35 MB), English (`en-ru-uk.tzf.gz`, ~33 MB), and 80+ other TinyASR languages download on-demand from HuggingFace with live `%` progress and SHA-256 verification.
   - The `--features bundled-models` Cargo feature is preserved so offline CI tests and offline self-builds can bundle all 4 built-in models.

2. **Owner UX Defaults (aligned with Android v2):**
   - Default UI language: **Bangla (`bn`)**
   - Default speech language mode: **Bangla (`bn`)** (with Smart: বাংলা + English and English selectable)
   - Default theme: **White (`light`)** labeled **সাদা / কালো (White / Black)**
   - Voice typing keeps the **4-second Undo button** on the dark overlay slate, and uses the **fast-path live finish** (`LiveSession::finish()`) for single-language (`bn`/`en`) dictation while using the full final pass for `smart` mixed mode.

3. **Automated `desktop-qa-latest` Pre-release:**
   - Every green build on `desktop` or `main` publishes `Shuno-windows-x64.exe`, `Shuno-windows-arm64.exe`, `Shuno-linux-x64`, `Shuno-linux-arm64`, and `SHA256SUMS.txt` to the `desktop-qa-latest` pre-release for easy testing.
   - Tagged `desktop-v*` builds create a draft release via `.github/workflows/desktop-release.yml`.
   - macOS remains strictly **source-only** (`xtask package` verified in CI on `macos-26` and `macos-26-intel`, never published).

4. **Additive `rust/shuno-core` helpers:**
   - Added `Engine::set_threads(usize)` and `Engine::update_model_paths(ModelPaths)` (and corresponding `ModelCache` methods) so desktop can use `(cores / 2).clamp(2, 8)` threads and hot-reload newly downloaded speech models without changing any existing signature or Android behavior.

5. **Landing Page with Live WebAssembly TinyASR Demo (`site/`):**
   - Added `site/` showcasing Windows, Linux, macOS, and Android, real design screens, and a zero-dependency WebAssembly build of vendored `tinyasr` (`site/wasm/` -> `shuno_tinyasr.wasm`, ~657 KB) running inside a Web Worker with browser Cache API + `DecompressionStream('gzip')`.

# Shuno — Engineering Decisions Log

Every deviation from or concrete clarification of `SHUNO_PLAN.md` is recorded here with its date and reason.

---

## 2027-01-01 — Step 1: Repository, Line Endings, and Pinned CI Actions

1. **Preserved existing remote `README.md` history:** Initialized git in `d:\Projects\Shuno`, connected to `https://github.com/r0ktlm/shuno`, and pulled `origin/main` (`ca15e09`) without force pushing so the owner's initial commit stays intact.
2. **Added `.gitattributes` enforcing LF for text/shell files:** The owner's Windows environment has `core.autocrlf=true`. Enforcing `eol=lf` on `*.sh` and source files prevents CRLF interpreter errors on Ubuntu GitHub Actions runners while keeping `.ps1` scripts on CRLF.
3. **Pinned GitHub Actions to commit SHAs (verified 1 Jan 2027):**
   - `actions/checkout` v7.0.1 (`3d3c42e5aac5ba805825da76410c181273ba90b1`)
   - `actions/cache` v6.1.0 (`55cc8345863c7cc4c66a329aec7e433d2d1c52a9`)
   - `actions/upload-artifact` v7.0.2 (`cf430e030ddbb5b0abf93d22962f4752f3646cd9`)
   - `actions/setup-java` v6.3.0 (`d1374f8ac74474200d16ef8ecee22c7ae7a51880`)
   - `gradle/actions/setup-gradle` v6.5.0 (`e8fca55a592a1b6a1217db26eec54c8faaf5aceb`)
   - `dtolnay/rust-toolchain` v1 (`d915a31d3cb64096b97269d1c7dd6373c82e7d31`)
   - `android-actions/setup-android` v4.0.4 (`be39fa834029ff78f1a44aa3bb0819b8fc2bd8fd`)
   - `reactivecircus/android-emulator-runner` v2.38.0 (`a421e43855164a8197daf9d8d40fe71c6996bb0d`)
   - `softprops/action-gh-release` v3.1.1 (`4b16ca36ffa01f3b44351ceb81325d21f48602d5`)
4. **License:** Added official GNU GPL v3.0 text (`GPL-3.0-or-later` per section 17).

---

## 2027-01-01 — Step 4: `compileSdk = 37.1` & UniFFI 0.33 Config

1. **Raised `compileSdk` to `37.1` (keeping `targetSdk = 36`):** Compose BOM `2026.12.00` (`androidx.compose.*:1.13.1`) requires `compileSdk >= 37.1` in its AAR metadata, as anticipated in Section 3. Installed `platforms;android-37.1` in CI while keeping `targetSdk = 36`.
2. **UniFFI 0.33 config schema:** Used `[defaults.bindings.kotlin]` in `rust/shuno-ffi/uniffi.toml` per UniFFI 0.33's global config format so Kotlin bindings are emitted into `app.shuno.voice.ffi`.
3. **16 KB page alignment:** Passed `-C link-arg=-Wl,-z,max-page-size=16384` in `scripts/build-rust.sh` and verified every `LOAD` segment of `libshuno.so` and JNA's `libjnidispatch.so` inside the QA APK is `>= 0x4000`.
4. **In-app GitHub Release updater (owner request):** Will add a manual, user-triggered in-app updater in Settings → About Shuno (`REQUEST_INSTALL_PACKAGES` + `FileProvider`) that checks `releases/latest` on `r0ktlm/shuno`, verifies the APK's SHA-256 checksum, downloads the APK, and launches Android's in-place installer without needing to visit GitHub manually. No background network calls are made unless the user taps "Check for updates".

---

## 2027-01-01 — Steps 6–7 Combined Phone-Test Batch (Owner Approved)

1. **Combined Steps 6 and 7 into a single QA APK:** Per the owner's request to minimize separate APK installs and token overhead while still verifying critical hardware/OS features on a real phone, Steps 6 (Room DB, screen-off `RecordingService`, crash recovery) and 7 (floating button, `ShunoAccessibilityService`, keyboard avoidance, `TextInserter`) are delivered together in `0.1.0-step7`.

---

## 2027-01-01 — Owner UX Preferences (Before Full UI Build, Steps 8–14)

1. **Default language mode set to Bangla (`bn`):** Owner requested Bangla as the default language mode (while keeping Smart: বাংলা + English and English selectable in onboarding, recording, import, and floating button menu).
2. **Removed post-insert "ফেরত নাও" (Undo) pill on floating button:** Owner found the 4-second Undo pill distracting after inserting text; after insertion, the floating button now shows the 1-second green tick (`Done`) and returns directly to the idle circle.
3. **Automated `qa-latest` GitHub Pre-release:** Every green build on `main` publishes `shuno-qa-latest.apk` + `.sha256` directly to GitHub Releases so the owner can update in one tap via Shuno's in-app updater without `.zip` files.

---

## 2027-01-02 — Owner v2 Phone-Test Fixes & Product Decisions

1. **Slim APK with on-demand speech language downloads on D1:** Owner requested not bundling large Bangla/English speech models inside the QA/Release APK; instead only core `tinylid.bin` + `silero_vad.onnx` (~5.8 MB) ship in `main/assets/models/`, while Bangla (~35 MB), English (~33 MB), and other languages download on-demand during Onboarding (D1) or Settings → Languages (L1) with live `%` and MB progress. Full models remain bundled in `debug` assets so offline CI emulator instrumented tests continue passing.
2. **Default UX settings updated per owner request:**
   - App language default: **Bangla (`bn`)**
   - Theme default: **White (`light`)** with labels **সাদা / কালো (White / Black)** instead of "হালকা / গাঢ়"
   - Floating button show mode default: **With keyboard only (`keyboard_only`)**
3. **Floating button fast-path latency fix:** For single-language modes (including default `bn` and `en`), `BubbleService` now uses the already-streamed live words + `liveHandle.finish()` directly instead of re-transcribing the full WAV from scratch, reducing stop-to-insert latency from ~1–2 s to ~150–250 ms.
4. **Permissions, Insets, Languages, Home quick menu, and Feedback:**
   - Applied global `systemBarsPadding()` + `imePadding()` + light/dark bar icon contrast in `MainActivity.kt` so no UI overlaps status or navigation bars.
   - Added "Allow all" ("সবগুলো অনুমতি দাও") on C1 and fixed false "1 permission remaining" / Settings bubble toggle check (`accOk || overlayOk` + `ON_RESUME` refresh).
   - Mapped all 80+ TinyASR catalog codes to full human-readable names with code subtitles and live `%` + MB download progress.
   - Added 3-dot quick Share/Copy/Delete menu directly on Home transcript cards and a "Send feedback / Request feature" entry in Settings & About.





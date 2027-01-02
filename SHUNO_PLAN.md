# শুনো (Shuno): Complete Build Plan

> **For the owner (বাংলা সারাংশ)**
>
> - এই ফাইলটাই Antigravity-কে দেবে। সাথে `design` ফোল্ডারটাও একই জায়গায় রাখবে। লিখবে: *"Read SHUNO_PLAN.md and design/DESIGN.html fully. Build the app by following section 15 step by step. Do not skip a checkpoint."*
> - ইংরেজি ও বাংলা মডেল APK-র ভেতরেই থাকবে। ইনস্টল করেই ইন্টারনেট ছাড়া চলবে। বাকি ভাষা ইউজার চাইলে ডাউনলোড করবে।
> - বাংলা মডেল একা ইংরেজি কিছুটা পারে, কিন্তু ভুল বেশি করে। তাই অ্যাপ কথার প্রতিটা অংশের ভাষা চিনে বাংলা অংশ বাংলা মডেলে, ইংরেজি অংশ ইংরেজি মডেলে পাঠাবে (section 4)।
> - অ্যাপ বিল্ড হবে GitHub Actions-এ, তোমার পিসিতে না। তুমি APK নামিয়ে ফোনে পরীক্ষা করবে (section 3)।
> - ফ্লোটিং বাটন কিবোর্ডের ওপরে উঠে যাবে (section 9)।

---

## 0. Instructions for the coding agent

You are building an Android app from an empty folder. The owner is not a programmer, so make the technical decisions yourself and explain problems in simple words.

1. Read this whole file first, then `design/DESIGN.html`, and look at the pictures in `design/screens/`. Then follow **section 15** in order.
   - **The design folder decides how things look** (layout, colours, icons, spacing, words on screen). **This file decides how things behave.** If they disagree about looks, follow the design folder.
2. Every step has a **checkpoint**. Do not start the next step until it passes. If it fails, fix it. Never fake a result, leave a `TODO`, or show made-up transcript text.
3. Facts marked **[verified]** were checked against the TinyASR source or by running the real models on 1 January 2027. Facts marked **[unverified]** must be tested before you rely on them.
4. Code here shows the required design. It has **not been compiled**. If a library's real API differs, follow the library and keep the behaviour described here.
5. Do not invent TinyASR features. Section 2 lists what exists and what does not.
6. Record every change from this plan in `docs/DECISIONS.md`, with the reason.
7. Commit after each passed checkpoint. Never commit model files, signing keys or passwords.
8. **All builds and automatic tests run on GitHub Actions** (section 3). Do not ask the owner to install Android Studio, Java, Rust or the NDK. A checkpoint counts as passed only when its Actions run is green **and** the owner has confirmed any phone test.
9. When something needs the owner's hand (signing in to GitHub, installing an APK, turning on a phone setting), stop and give exact click-by-click instructions.

### What "finished" means

A release APK that, on a real arm64 phone in airplane mode, passes every item in section 16.

---

## 1. The product

**Shuno** (শুনো, "listen") turns speech into text on the phone, offline. Free, open source, with no ads, account, tracking or paid tier.

| Mode | What it does |
|---|---|
| **Voice typing** | Tap the floating button in any app, speak, tap again. The text appears in the text box. |
| **Meeting / long recording** | Records with the screen off, shows live text, then makes a cleaner final transcript with audio playback. |
| **File transcription** | Import or share in audio/video, including voice notes from chat apps. |

All three modes use the same Rust speech core.

### Not in version 1

- **Automatic speaker detection.** TinyASR does not have it. Users can label speakers by hand.
- **AI summaries, translation, cloud sync.**
- **Recording the other side of phone or internet calls.** Android normally blocks it. Shuno hears what the microphone hears.
- **Smart mode for languages other than Bangla and English.** Other languages work one at a time.

---

## 2. TinyASR: what is really inside

Source: <https://github.com/dkaraush/tinyasr>, pinned to commit
`82df8aaa266baacd80f54f80459028dd24e55b31`. The project changes often, so **do not use `main`**.

### Facts [verified]

| Topic | Fact |
|---|---|
| License | Apache 2.0, for code and for the model files |
| Language | Rust, edition 2024, no dependencies. Crate types `rlib` and `staticlib` |
| Library version | `tinyasr::version()` returns `10` |
| Audio input | 16 kHz, mono, `f32` in [-1, 1] |
| Live | `Session`: `push()` and `finish()` return events |
| Recorded audio | `Transcription`: `push()`, `finish()`, then iterate. More accurate than live |
| Word times | Every word has `text`, `start`, `end` (seconds) and `join` (no space before it) |
| Languages per run | **Exactly one.** Passing `"en,bn"` is an error |
| Language detection | `tinyasr::lid` (tinylid) chooses among candidate languages |
| Voice detection | Silero VAD, a separate file that is always required |
| Names / rare words | `set_context_phrases(&[&str], score)` on both `Session` and `Transcription` |
| Punctuation | Built in, but the Bangla model writes few commas and sometimes misses a `।` |
| RAM | README says around 120 MiB per loaded speech model |
| Speed | README says ~48× real time on a Galaxy Z Fold7. No figure for cheap phones |

### Corrections to the first brief

- Bangla is **not** served from `gu-bn-pa-si-or-as` any more. `models.json` gives Bangla its own model, **`bn.tzf.gz`**. Use that one.
- `bn.tzf` accepts only the code `bn`. Asking it for `en` returns an error.
- English comes from `en-ru-uk.tzf.gz`, with code `en`.

### What TinyASR does not have

Speaker detection, summaries, translation, noise removal, audio file decoding, microphone capture, or a ready Android library. Shuno builds the last three itself.

### Model files [verified]

Base URL: `https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/`

| File | Download bytes | Unpacked bytes | SHA-256 of the `.gz` |
|---|---:|---:|---|
| `bn.tzf.gz` | 35,834,382 | 40,115,488 | `acf676cdf33b97072f83224a5af7af105f1a4d86d7e448b6a4afc5d387cba791` |
| `en-ru-uk.tzf.gz` | 33,400,935 | 38,257,705 | `5215d4e6c90b9c119f1267862d83833ba5b6ea9c28c5df4ebefe4265e26f2f53` |
| `tinylid.bin.gz` | 3,877,996 | 4,443,098 | `40237963d6012b31ac8a62a3efe887f0a1a1a07ed6dd99bf0b3e48b739029876` |
| `silero_vad.onnx.gz` | 1,936,861 | 2,204,103 | `4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13` |

If a hash does not match, the file changed upstream. Stop and tell the owner. Do not silently accept it.

`tinypar` (automatic paragraphs) also exists. **Do not use it in v1**: with it, live sessions send an extra `Replace` event, and Shuno makes paragraphs itself after joining two languages.

---

## 3. Tools and versions

### Where things happen

| Place | Work |
|---|---|
| Owner's computer | Edit code, commit, push. Nothing is compiled here |
| GitHub Actions | Build Rust and the APK, run all automatic tests |
| Owner's phone | Install the APK and test microphone, floating button and real speech |

The computer has Git. It has little free disk space and no Android or Rust tools, so keep it that way. All `scripts/` must work on the Linux runner; the `.ps1` copies are optional, for contributors.

### One-time GitHub setup

1. The owner creates an empty **public** GitHub repository named `shuno`. Standard runners are free for public repositories; private ones have a monthly limit.
2. The owner signs in to GitHub when Git asks. Installing the GitHub CLI (`gh`) and running `gh auth login` is recommended, so the agent can read build results and logs itself. Never ask for a password or token in chat.
3. Ask the owner before the first push, because the code becomes public.

### Workflows

**`.github/workflows/build.yml`**: on every push to `main`, on pull requests, and by hand (`workflow_dispatch`). Use `ubuntu-latest` and cancel older runs of the same branch.

Job 1, `rust`:

1. Install the pinned Rust version. Restore caches for Cargo and models.
2. Run `scripts/fetch-models.sh`, which checks every SHA-256.
3. Run `cargo test` and `cargo clippy`.
4. Run `shuno-cli` on the small Bangla, English and mixed test files. Write text and error rates to the job summary, so the owner can read them.

Job 2, `android` (after `rust`):

1. Install JDK 17, Platform 37, Build-Tools 36.0.0, NDK `28.2.13676358`, both Rust Android targets and `cargo-ndk` 4.1.2.
2. Fetch models, build the `.so` files, then generate the Kotlin bindings (section 6.7). This must happen **before** Gradle.
3. Check 16 KB page alignment. Fail the run if it is wrong.
4. Run unit tests, lint and `assembleQa`.
5. Upload `shuno-test-<run number>.apk` as an artifact, kept for 14 days. On failure, also upload test and lint reports.

Job 3, `device-tests`: run instrumented tests on an x86_64 emulator with KVM. Use a debug build that includes the `x86_64` library.

**`.github/workflows/release.yml`**: on a tag such as `v1.0.0`. Run all tests, build the release APK, sign it from secrets, and create a **draft** GitHub Release with the APK and its SHA-256. The owner publishes it.

Rules:

- Give workflows only the permissions they need: `contents: read`, and `contents: write` only for the release job. Pull requests must never receive secrets.
- Look up the current major version of each action. Pin third-party actions to a commit hash.
- Java is not on the owner's computer, so the Gradle wrapper cannot be created there. Install Gradle 9.6.0 in the workflow with Gradle's official setup action, and call `gradle` directly.
- Do not commit generated bindings, `.so` files, models or APKs.
- If a run fails, read the log, fix the cause and push again. Never turn off a test just to make a run green.

### Build types and signing

| Build | ID | Signed with | Use |
|---|---|---|---|
| `debug` | `app.shuno.voice.debug` | Test key | Emulator tests |
| `qa` | `app.shuno.voice.test` | Test key | Owner's phone. Minified like release, `arm64-v8a` only |
| `release` | `app.shuno.voice` | Owner's private key | Public download |

Each runner normally makes a new random debug key, and then Android refuses to install a new APK over the old one. So create **one** fixed test key and commit it as `android/keys/test.p12`. It is public on purpose and must never sign a release. Git for Windows includes `openssl`, which can create it.

### Giving a test build to the owner

After each step with a phone test, tell the owner in simple words:

1. Open the GitHub repository → **Actions** → the newest green run → **Artifacts** → download the APK. Sign-in is required, and it arrives as a ZIP.
2. Open the ZIP on the phone and install the APK.
3. A short numbered list of what to try, and what should happen.

There is no `adb`, so `qa` builds need a hidden **Test info** page: tap the version number 7 times. It shows model load time, speed compared with real time, memory, microphone state and the last crash, with a Copy button. It must never contain spoken text.

### Pinned versions

These were the latest stable versions on 1 January 2027. The combination has not been built together.

| Tool | Version |
|---|---|
| Rust | 1.101.0 |
| Android Gradle Plugin / Gradle | 9.5.3 / 9.6.0 or newer |
| Kotlin and its Compose + serialization plugins | 2.5.0 |
| KSP | 2.3.16 |
| NDK | 28.2.13676358 |
| Compose BOM | 2026.12.00 |
| Room | 2.8.5 |
| Media3 ExoPlayer | 1.11.2 |
| Navigation Compose / Activity Compose | 2.10.2 / 1.13.1 |
| Lifecycle / Core KTX / Splashscreen | 2.11.1 / 1.20.0 / 1.2.0 |
| DataStore Preferences | 1.3.0 |
| Coroutines / kotlinx-serialization-json | 1.11.0 / 1.13.0 |
| OkHttp | 5.5.1 |
| UniFFI / JNA | 0.33.0 / 5.19.1 (`@aar`) |

Notes:

- AGP 9 has Kotlin built in. **Do not apply `org.jetbrains.kotlin.android`.** Do apply `org.jetbrains.kotlin.plugin.compose`.
- `minSdk = 29`, `compileSdk = 37`, `targetSdk = 36`. Target 36 avoids Android 17's stricter background-audio rules in v1.
- If the build says a library needs API 37.1, raise only `compileSdk`.
- ABIs: `arm64-v8a` for release. Add `x86_64` in debug builds for the emulator.
- Application ID: `app.shuno.voice`. It cannot change after release.

---

## 4. The language design (most important part)

### The question

"If we install the Bangla model, does it also write English?" The real models were run to find out.

### Results [verified]

Test audio: Google FLEURS, clean read speech. Lower is better. These are small tests, so treat them as direction, not as final accuracy.

| Test | Word error rate |
|---|---:|
| Bangla speech, Bangla model (13 clips) | about 17.5% |
| English speech, **Bangla** model (18 clips) | about 23%, mostly in English letters |
| English speech, **English** model (18 clips) | about 7% |
| Bangla speech, English model (5 clips) | Unusable: mostly blank or nonsense |
| Bangla + English + Bangla in one recording, Bangla model only | **29.5%**; whole English sentences sometimes vanished |
| Same recordings, each part sent to the right model | **13.2%** |

In the last test, tinylid chose the right language for **54 of 54** parts (each 4 to 18 seconds long). Other findings:

- With only 1 second of speech, tinylid's confidence was often below 0.5. Short pieces need care.
- Volume matters. Before the volume of the parts was made equal, quiet sentences were lost. **Normalize the volume.**
- English words *inside* a Bangla sentence usually come out in Bangla letters ("ট্রাফিক ফ্লো", "কিবোর্ড"). That is normal Bangla writing and is fine.
- Switching language in the middle of a sentence **without a pause is unreliable**. An artificial cut-and-join test gave poor results. Do not promise perfection here.

The mixed recordings were joined clips with 0.8 s pauses, not natural conversation. Real recordings must confirm this (section 14).

### The three language choices

| Choice | Live text | Final text |
|---|---|---|
| **Smart: বাংলা + English** (default) | Bangla model | Routed per part, as below |
| **বাংলা only** | Bangla model | Bangla model |
| **English only**, or one downloaded language | That model | That model |

In Smart mode the live text is a **preview**. English may look wrong until the final pass replaces it. Show a small label: "খসড়া · শেষে ঠিক হবে" / "Draft · improves when you stop".

### Smart final pass: the exact algorithm

Input: a 16 kHz mono WAV. Output: words with times and a language.

1. **Find speech.** Read at most 120 s at a time and call `lid::Model::speech_ranges`. Carry speech that touches the window's end into the next window.
2. **Make utterances.**
   - Join ranges with a gap under 500 ms.
   - Attach an utterance shorter than 1.5 s to the nearer neighbour if the gap is under 2 s.
   - Split one longer than 25 s at its longest inner gap.
3. **Normalize each utterance.** Take the RMS of 20 ms frames, find the 85th percentile, and apply a gain that moves it to 0.1. Limit the gain to 0.5–20 and clamp samples to [-1, 1]. Use this audio in steps 4 and 6.
4. **Detect.** Call `detect(audio, &["bn", "en"])`.
   - `en` with p ≥ 0.60 and at least 1.5 s long → English.
   - Shorter than 1.5 s → English only if p ≥ 0.75. Otherwise use the neighbour's language if the gap is under 2 s.
   - Everything else → Bangla.
5. **Merge** neighbouring utterances with the same language into runs of at most 120 s, cutting only at gaps. This avoids broken sentences.
6. **Recognize.** Do all Bangla runs, then all English runs, so only one speech model must be loaded. For each run create `Transcription::new(&models, lang, 4)`, push the audio with 200 ms before and 300 ms after, call `finish()`, and collect the words. Padding must not enter a neighbouring run. Add the run's start time to every word.
7. **Sort by time and clean** (below).

Keep these numbers as named constants in one file, `routing.rs`, because they will be tuned with real recordings.

### Text cleaning

Apply to live and final text:

- `।.` → `।`. The Bangla model really does produce this.
- Repeated `।।` or `..` → one mark. Keep `...`, which TinyASR uses for an unfinished sentence.
- No space before `। , ? ! . : ;`.
- In a Bangla run, a final `.` after a Bangla letter → `।`.
- Start a new paragraph after a pause of 1.5 s or more, or at the first sentence end after 350 characters.
- Number setting: **As heard** (default), **বাংলা ১২৩**, or **English 123**.

---

## 5. Project structure

```text
Shuno/
├─ design/               DESIGN.html, screens/, logo/, fonts/ (finished, do not redraw)
├─ SHUNO_PLAN.md   README.md   CONTRIBUTING.md   LICENSE   NOTICE   PRIVACY.md
├─ docs/           DECISIONS.md, TESTING.md, screenshots/
├─ scripts/        fetch-models.(ps1|sh), build-rust.(ps1|sh)
├─ rust/
│  ├─ Cargo.toml           workspace
│  ├─ vendor/tinyasr/      pinned source, unchanged, with its LICENSE
│  ├─ shuno-core/          all speech logic, no Android code
│  │  └─ src/ lib.rs models.rs live.rs job.rs routing.rs
│  │          audio.rs clean.rs export.rs cpu.rs
│  ├─ shuno-ffi/           thin UniFFI layer (cdylib, "shuno")
│  ├─ shuno-cli/           desktop test tool
│  └─ uniffi-bindgen/      binding generator
└─ android/app/src/main/
   ├─ AndroidManifest.xml
   ├─ assets/models/       filled by fetch-models, ignored by git
   ├─ jniLibs/             filled by build-rust, ignored by git
   ├─ res/                 values (English), values-bn (Bangla), font, xml
   └─ java/app/shuno/voice/
      ├─ core/     EngineHost, ModelStore, LanguageCatalog
      ├─ audio/    MicRecorder, WavWriter, MediaDecoder, AacEncoder
      ├─ bubble/   BubbleService, BubbleView, BubblePositioner
      ├─ typing/   ShunoAccessibilityService, TextInserter
      ├─ record/   RecordingService
      ├─ jobs/     TranscriptionJobService
      ├─ data/     Room database, repositories, settings
      └─ ui/       theme, onboarding, home, record, transcript, languages, settings
```

### Who does what

- **Rust:** model loading, live recognition, routing, resampling, normalization, cleaning, TXT/SRT export.
- **Kotlin:** screens, microphone, media decoding, permissions, floating button, text insertion, database, downloads.

### Connection: UniFFI

Use **UniFFI**. It generates the Kotlin side automatically, turns Rust errors into Kotlin exceptions, and avoids hand-written unsafe JNI code. `shuno-core` depends on TinyASR as a normal Rust crate, so its C API is not needed.

Use **no callbacks** from Rust to Kotlin. Kotlin calls a function and gets a result. This is simpler and harder to break.

---

## 6. Rust core

### 6.1 Get TinyASR

A full clone is very large and timed out. This source-only clone took a few seconds **[verified in PowerShell]**:

```powershell
git clone --filter=blob:none --no-checkout https://github.com/dkaraush/tinyasr tinyasr-src
```

```powershell
git -C tinyasr-src sparse-checkout set --no-cone "/src/" "/include/" "/Cargo.toml" "/LICENSE" "/README.md" "/INTEGRATION.md" "/models.json"
```

```powershell
git -C tinyasr-src checkout 82df8aaa266baacd80f54f80459028dd24e55b31
```

Copy the files (not `.git`) to `rust/vendor/tinyasr/` and write the commit in `rust/vendor/TINYASR_COMMIT`. In Git Bash the `/src/` patterns get changed into Windows paths and nothing is downloaded, so use PowerShell.

### 6.2 Workspace

```toml
# rust/Cargo.toml
[workspace]
resolver = "3"
members = ["shuno-core", "shuno-ffi", "shuno-cli", "uniffi-bindgen"]
exclude = ["vendor/tinyasr"]

[profile.release]
opt-level = 3
lto = "thin"
codegen-units = 1
# No panic = "abort": UniFFI must catch panics.
# No strip: the binding generator reads metadata. Gradle strips the APK copy.
```

- `shuno-core`: `tinyasr = { path = "../vendor/tinyasr" }`, `thiserror`, and `libc` for Android only.
- `shuno-ffi`: `crate-type = ["cdylib"]`, `[lib] name = "shuno"`, `uniffi = "=0.33.0"`, and `uniffi::setup_scaffolding!();`.
- `uniffi-bindgen`: `uniffi` with feature `cli`, and `fn main() { uniffi::uniffi_bindgen_main() }`.
- Set the Kotlin package to `app.shuno.voice.ffi` in UniFFI's Kotlin configuration.
- Commit `Cargo.lock`.

### 6.3 The functions Kotlin sees

```rust
pub struct ModelPaths { bn: Option<String>, en: Option<String>, lid: String, vad: String }

pub enum LanguageMode { Smart, Fixed { code: String, model_path: String } }

pub struct WordOut {
    text: String, start_ms: u32, end_ms: u32,
    lang: String, no_space_before: bool, paragraph_before: bool,
}

pub struct LiveUpdate { committed: Vec<WordOut>, partial: String }
pub struct JobUpdate  { progress: f32, new_words: Vec<WordOut>, done: bool }

pub enum ShunoError { ModelMissing, ModelBroken{reason}, BadAudio{reason}, Busy, Cancelled, Internal{reason} }

// object Engine
Engine::new(paths: ModelPaths, keep_two_models: bool) -> Result<Engine, ShunoError>
engine.start_live(mode, phrases: Vec<String>) -> Result<LiveSession, ShunoError>
engine.start_job(wav_path: String, mode, phrases: Vec<String>) -> Result<FileJob, ShunoError>
engine.unload_models()

// object LiveSession
live.push(pcm16: Vec<i16>) -> Result<LiveUpdate, ShunoError>
live.finish() -> Result<LiveUpdate, ShunoError>

// object FileJob
job.run_step() -> Result<JobUpdate, ShunoError>   // one small piece of work
job.cancel()

// functions
clean_text(..), export_txt(..), export_srt(..), resample_file(..), engine_version()
```

`new_words` of a Smart job may arrive out of time order (Bangla first, then English). Kotlin shows progress only and saves the sorted list when `done` is true. Return the full sorted list in the final update.

### 6.4 Lifetimes and threads

`tinyasr::Session<'m>` and `Transcription<'m>` **borrow** `Models`, so they cannot sit next to it in a UniFFI object. Do not use unsafe code to get around this. Use one worker thread per session:

```rust
pub struct LiveSession { tx: Mutex<Option<Sender<Cmd>>> }
enum Cmd { Push(Vec<i16>, Sender<Reply>), Finish(Sender<Reply>) }

std::thread::spawn(move || {
    let t0 = std::time::Instant::now();
    let opt = tinyasr::Options {
        clock: Some(Box::new(move || t0.elapsed().as_secs_f64())),
        low_cpu,                       // true on phones with under 6 GB RAM
        ..Default::default()
    };
    let mut s = match tinyasr::Session::new(&models, &lang, opt) { /* report the error */ };
    // models is an Arc<Models> owned by this thread, so the borrow is valid.
    while let Ok(cmd) = rx.recv() { /* push or finish, then send the reply */ }
});
```

- `push` and `run_step` block. Kotlin must never call them on the main thread.
- **Cores:** before the first TinyASR call, pin the worker thread to the fast cores. Read `/sys/devices/system/cpu/cpuN/cpu_capacity`, keep cores with at least 90% of the maximum, and call `sched_setaffinity`. The C version is in `include/tinyasr.h`. Call `set_threads(big)` on the `Models` before it is shared, limited to 1–4. If the files cannot be read, use 1 thread and no pinning.
- **Memory:** with under 6 GB RAM, keep one speech model loaded and swap. With more, keep both for fast dictation. Unload after 2 idle minutes and in `onTrimMemory`.
- **One job at a time.** `EngineHost` in Kotlin holds a mutex. File jobs release it between steps, so voice typing can go first.

### 6.5 Resampling

Write a streaming windowed-sinc resampler with a low-pass filter in `audio.rs`. It must keep its state between chunks. Unit tests:

- A 1 kHz tone at 44.1 kHz and 48 kHz keeps its level within 0.5 dB.
- A 10 kHz tone is reduced by at least 40 dB.
- Random chunk sizes give the same output as one big chunk.

### 6.6 `shuno-cli`

A desktop program for testing without a phone:

```text
shuno-cli transcribe --models DIR --mode smart|bn|en --out srt|txt|json FILE.wav
shuno-cli wer --models DIR --mode smart TESTSET_DIR      # *.wav with matching *.txt
shuno-cli live --models DIR --mode smart FILE.wav        # sends 320 ms chunks
```

### 6.7 Build for Android

```bash
cargo ndk -t arm64-v8a -t x86_64 -o ../android/app/src/main/jniLibs build --release -p shuno-ffi
```

```bash
cargo run -p uniffi-bindgen -- generate target/aarch64-linux-android/release/libshuno.so --language kotlin --out-dir ../android/app/src/main/java
```

- Run both from `rust/` on the GitHub runner, and put them in `scripts/build-rust.sh`.
- Set `CARGO_NDK_PLATFORM=29`.
- Android needs 16 KB page alignment. Run NDK `llvm-readelf -l` on `libshuno.so` and on JNA's library. Every `LOAD` line must show `0x4000` or more.
- Add R8 keep rules for `com.sun.jna.**` and `app.shuno.voice.ffi.**`. **Test the minified release build**, because JNA often breaks only there.

---

## 7. Models on the phone

### Built-in languages

`scripts/fetch-models` downloads the four files in section 2, checks the SHA-256, and saves them in `assets/models/` with the extension **`.pack`** instead of `.gz`. Android's build tools have treated `.gz` assets specially in the past; a new extension avoids that. Add `pack` to `noCompress`.

On first launch, while the intro plays, unpack to `filesDir/models/`. Write to a temporary file, check the unpacked size, then rename. If there is not enough space, say how many MB to free. The models add about 75 MB to the APK. They use about 85 MB more after unpacking.

### More languages

- Ship a copy of `models.json` in the app so the list shows offline.
- Refresh it only when the user opens the Languages screen and is online. No background network use.
- Follow TinyASR's version rule: for each language code, use the entry with the highest `version` that is ≤ `engine_version()`. Ignore newer entries.
- One file can contain several languages. Downloading Hindi also brings Marathi and Urdu. Show this.
- Show size, progress, pause and cancel. Ask before using mobile data. Continue partial downloads with HTTP `Range`.
- After download: unpack, try loading once, then mark as installed. If loading fails, delete and offer a retry.
- Never allow deleting VAD, tinylid, `bn` or `en`.

---

## 8. Audio

### Microphone

- `AudioRecord`, source `VOICE_RECOGNITION`, 16 kHz, mono, 16-bit, buffer of at least 1 second. If this cannot start, try 48 kHz and resample.
- Read 100 ms at a time on its own high-priority thread. That thread only copies data, updates the level meter and writes the file. It never runs recognition.
- Send recognition 320 ms (5,120 samples) at a time through a queue.
- If recognition falls behind by more than 10 seconds, pause the live text, keep recording, and show "Recording continues. Text will be ready at the end." **Never lose audio.**
- Register `AudioRecordingCallback`. If `isClientSilenced()` is true, show "অন্য অ্যাপ মাইক ব্যবহার করছে" / "Another app is using the microphone".

### Saving a recording

- Write a 16-bit WAV while recording. Update its header and flush every 5 seconds.
- On app start, look for unfinished recordings, repair the header from the file size, and offer "Recover recording".
- One hour of WAV is about 115 MB. Check free space before starting. Warn under 500 MB and stop safely under 100 MB.
- After the final transcript is ready, convert to AAC `.m4a` (mono, 48 kbps, about 22 MB per hour). Check the duration, then delete the WAV.

### Import

- Use the system file picker for `audio/*` and `video/*`, plus Android's Share menu. No storage permission is needed.
- Decode with `MediaExtractor` and `MediaCodec`. Required: mp3, m4a, wav, mp4. Also test ogg/opus, used by many voice notes.
- Read the real output format from `MediaCodec`. Handle 16-bit and float output, format changes, and any channel count by averaging.
- Stream decoder → mono → Rust resampler → temporary WAV. Never hold the whole file in memory.
- Save a playable copy, because access to the original may end.
- Errors: no audio track, unsupported format, protected file, no space. Each needs its own plain message.

---

## 9. Floating button and voice typing

### 9.1 Why old floating buttons go under the keyboard [verified]

Android's documentation says a normal floating window (`TYPE_APPLICATION_OVERLAY`) is drawn **below the keyboard**. Moving it is necessary, but the better window type is `TYPE_ACCESSIBILITY_OVERLAY`, available to an enabled accessibility service. It is expected to draw above the keyboard **[unverified]**; move the button out of the way anyway.

| Situation | Window used | Result |
|---|---|---|
| Accessibility on (recommended) | `TYPE_ACCESSIBILITY_OVERLAY`, created with the service's context | Knows where the keyboard is, moves above it, types into the text box |
| Accessibility off | `TYPE_APPLICATION_OVERLAY` | Button is allowed only in the top 55% of the screen. Text is copied; the user pastes |

### 9.2 Microphone rule that decides the design [verified in Android docs]

An app cannot normally start a microphone service from the background, even with overlay permission. Therefore:

1. The user turns on the floating button **inside Shuno**, while Shuno is visible. That starts `BubbleService`, a foreground service of type `microphone`.
2. The service stays alive and shows a quiet notification: "শুনো বাটন চালু আছে" / "Shuno button is on", with **Turn off**.
3. The microphone opens **only** after a tap on the button and closes right after. Say this clearly in the app.
4. After a restart or if Android stops the service, do not try to start it silently. Show "শুনো বাটন চালু করতে চাপো" / "Tap to turn on the Shuno button". Starting from a notification tap is allowed.
5. Use `START_NOT_STICKY`. Catch `SecurityException` and `ForegroundServiceStartNotAllowedException` and show the same notification.

Test this on a real phone early (step 7), before building the polished button.

### 9.3 Look

- 46 dp circle inside a **56 dp touch area**. Bottle-green background, white mark, 1 dp light ring and a soft shadow, so it is visible on light and dark apps.
- Rests 8 dp from the left or right edge. After 3 seconds without use it fades to 70%.
- Settings: size small / normal / large, opacity, and "Show always" (default) or "Only when the keyboard is open".
- Use a custom `View` with Canvas, not Compose, to keep the window light.

| State | Look |
|---|---|
| Ready | Circle with the Shuno mark |
| Listening | Opens into a pill, up to 280 dp wide: ✕, moving matra line, time, ✓. Above it, one line with the latest draft text |
| Working | Small pill with a running line, "লিখছি…" |
| Done | Tick for 1 second, then **Undo** for 4 seconds |
| Problem | Short message in the pill, for example "কথা শোনা যায়নি" |

### 9.4 Actions

- **Tap:** start. **Tap again or ✓:** stop and insert. **✕:** cancel; nothing is inserted or saved.
- **Drag:** move, then snap to the nearest side. **Drag to the bottom target:** hide until turned on again.
- **Long press:** small menu with Smart / বাংলা / English, Open Shuno, Hide.
- Auto-stop after 8 seconds of silence (adjustable or off). Maximum 5 minutes.
- Light vibration on start and stop.
- If a recording is running in Shuno, a tap shows "রেকর্ড চলছে" and does nothing else.
- Hide the button over password fields and on the lock screen.

### 9.5 Keyboard avoidance

`ShunoAccessibilityService` listens for `TYPE_WINDOWS_CHANGED` with `flagRetrieveInteractiveWindows`. Find the window of type `TYPE_INPUT_METHOD`.

```kotlin
// userPos = where the user put the button. It is saved.
// A keyboard move never changes userPos.
fun targetPosition(userPos: Rect, ime: Rect?, safe: Rect): Point {
    if (ime == null || ime.isEmpty) return clamp(userPos, safe)
    val m = 12.dp
    val blocked = Rect(ime.left, ime.top - m, ime.right, ime.bottom)
    if (!Rect.intersects(userPos, blocked)) return clamp(userPos, safe)
    return clamp(userPos.withTop(ime.top - m - userPos.height()), safe)
}
```

- After each event check again at 100, 250 and 500 ms, because keyboards slide in. Animate the move in about 180 ms.
- When the keyboard closes, return to `userPos`.
- If the user drags while the keyboard is open, keep it above the keyboard and remember that height only until the keyboard closes.
- On Android 13+ use the window's `getRegionInScreen`, so small floating keyboards and transparent areas are handled. Older versions use `getBoundsInScreen`.
- The open pill must also fit above the keyboard. Put the draft line above the pill.
- Recalculate on rotation, split screen, fold/unfold and navigation-bar changes. Keep the position as side + height percentage.
- `BubblePositioner` must be pure Kotlin with unit tests.

### 9.6 Putting text in the box

On stop, run the **final pass** on the recording, then insert once. This is more accurate than live text and avoids half-finished words in other apps. Keep the audio in `cacheDir/work/` only for this, and delete it right after inserting, cancelling or an error.

Try in this order:

1. **Android 13+:** with `flagInputMethodEditor`, call `inputMethod?.currentInputConnection?.commitText(text, 1, null)`.
2. **Older versions, or no connection:** find the focused editable node. Build new text from the old text, the selection and the new words. Use `ACTION_SET_TEXT`, then `ACTION_SET_SELECTION`. Treat hint text as empty.
3. **If that fails:** copy to the clipboard and use `ACTION_PASTE`.
4. **If that fails:** leave it on the clipboard and show "কপি হয়েছে, পেস্ট করো" / "Copied. Paste it."

Rules:

- Use exactly one successful method. **Never insert twice.** Go to the next method only when the previous one clearly was not performed.
- Add a space before the text if the character before the cursor is not a space or line break.
- If the user moved to another app while it was working, do not type there. Copy and notify.
- **Undo** removes the text only if the text before the cursor is exactly what was inserted.
- Never insert into password fields.

### 9.7 Accessibility service settings

```xml
<accessibility-service
    android:accessibilityEventTypes="typeWindowsChanged|typeWindowStateChanged|typeViewFocused"
    android:accessibilityFeedbackType="feedbackGeneric"
    android:accessibilityFlags="flagRetrieveInteractiveWindows|flagInputMethodEditor"
    android:canRetrieveWindowContent="true"
    android:notificationTimeout="50"
    android:description="@string/accessibility_description"
    android:settingsActivity="app.shuno.voice.MainActivity" />
```

- Never save, log or send anything read from other apps. Read only the focused text box, and only when inserting.
- Keep `isAccessibilityTool` false. Shuno is a general voice-typing app. **Known result:** on Android 17, a user who turns on *Advanced Protection* cannot use this service. Detect that the service is off and use clipboard mode.

---

## 10. Permissions

| Permission | Why | If refused |
|---|---|---|
| Microphone | Hear speech | File import still works |
| Notifications (13+) | Recording controls | Recording works. Explain that controls are hidden |
| Display over other apps | Floating button without accessibility | No fallback button |
| Accessibility | Type into other apps, avoid the keyboard | Clipboard mode |
| Internet | Download more languages only | Built-in languages work |

Manifest: `RECORD_AUDIO`, `POST_NOTIFICATIONS`, `SYSTEM_ALERT_WINDOW`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MICROPHONE`, `FOREGROUND_SERVICE_DATA_SYNC`, `FOREGROUND_SERVICE_MEDIA_PROCESSING`, `INTERNET`, `ACCESS_NETWORK_STATE`, `WAKE_LOCK`, `RECEIVE_BOOT_COMPLETED`, `VIBRATE`.

`TranscriptionJobService` uses type `mediaProcessing` on Android 15+ and `dataSync` below. Android limits how long these may run, so save progress and allow resuming.

### "Restricted setting" help

Android can block accessibility for apps installed from an APK. If the user returns without turning it on, show picture steps:

1. Open phone Settings → Apps → Shuno.
2. Tap ⋮ at the top right → **Allow restricted settings**.
3. Come back and turn on Shuno under Accessibility.

Menus differ between phone brands, so add an "Open app settings" button. For brands that stop background apps (Xiaomi, Oppo, Vivo, Realme, Samsung), show a short battery-settings tip only if the service was stopped unexpectedly.

---

## 11. Visual design

**The finished design is in `design/`.** Copy it; do not invent another look.

| File | Use |
|---|---|
| `design/DESIGN.html` | All 30 screens, all floating-button states, colours, type, icons, intro timing, and the Bangla and English words as `t('বাংলা','English')`. Inside a phone frame 1 px = 1 dp |
| `design/screens/ID.png`, `ID-dark.png` | A picture of every screen, light and dark, 360 × 760 dp |
| `design/logo/` | Logo SVGs. `logo/android/` has vector drawables for the launcher, monochrome, notification and floating-button icons |
| `design/fonts/` | Both fonts and their licenses |

The names and sentences inside the pictures are examples. Never ship them as app content, and never show an example as a real transcript. The language rows in L1 are examples too.

### The idea: the matra line

Bangla letters hang from a horizontal line, the **মাত্রা**. In Shuno this line *is* the sound wave. It moves while you speak, then becomes straight, and letters hang from it. Use this one idea for the logo, intro, recording screen and floating button. Keep everything else quiet.

**Logo:** the voice comes in from the left as a wave, becomes the straight মাত্রা, and the letter **শ** hangs from it. Use the files in `design/logo/`.

**Progress uses the same line:** the finished part is straight, the remaining part still waves.

### Colours

| Name | Light | Dark | Use |
|---|---|---|---|
| Background | `#F5F8F6` | `#0B1512` | Screen |
| Surface | `#FFFFFF` | `#13211C` | Sheets, rows |
| Ink | `#10231D` | `#E6F0EB` | Text |
| Soft ink | `#52665E` | `#9BB0A7` | Secondary text |
| Bottle green | `#0B6B52` | `#4CC9A0` | Main actions |
| Joba red | `#D92D3A` | `#FF6B70` | Recording, and a missing permission |
| Marigold | `#F0B429` | `#F6C65B` | Current word, bookmarks |

Do not use Android dynamic colour. Text contrast must be at least 4.5:1.

### Type and layout

- **Anek Bangla** for titles and **Noto Sans Bengali** for text and controls. Both use the SIL Open Font License. Include the fonts and licenses in the app.
- Transcript text 18 sp with line height 1.7, because Bangla vowel signs need space. Support system font size up to 200%.
- 20 dp side margins, 8 dp spacing steps. Use lists and dividers; do not put every item in its own card.
- Touch targets at least 48 dp. Every icon button needs a TalkBack label.

### Motion

Natural, 180–300 ms. Only the intro and recording line have longer motion. If the system "Remove animations" setting is on, show still versions.

### Words on screen

Full Bangla and English text in `values-bn` and `values`. Start in Bangla if the phone language is Bangla or the region is Bangladesh; otherwise English. The user can change it. Use simple, friendly words, and never say "model", "inference" or "ASR" in the main screens.

---

## 12. Screens

Screen IDs in `design/DESIGN.html`: intro **A1**, pages **B1–B3**, permissions **C1**, accessibility **C2**, restricted setting **C3**, languages **D1**, try it **E1**, home **H1–H2**, record **R1–R3**, import **I1–I2**, transcript **T1**, edit **T2**, speaker **T3**, share **T4**, floating button **F1–F5**, notifications **N1**, languages **L1**, my words **W1**, settings **S1–S2**.

### 12.1 First launch

The three intro pages have dots at the bottom; the setup pages show 1/3, 2/3, 3/3. Back always works. If the app closes midway, continue from the same page.

**A. Intro animation (about 2.5 s, tap to skip).** A flat line appears, moves like a voice, becomes straight, and the letters **শুনো** hang from it. Below: "তুমি বলো, শুনো লিখবে।" / "You speak. Shuno writes." Models unpack in the background.

**B. Three short pages.** Swipe or **পরের / Next**; **বাদ দাও / Skip** goes to C.

1. *যেকোনো অ্যাপে বলে লেখো* / *Type by voice in any app*. Animation: the floating button rises as a keyboard opens, then text appears.
2. *মিটিং, ক্লাস, আড্ডা লিখে রাখো* / *Keep meetings and classes as text*. Animation: lines of text appear, one word is tapped, a play mark jumps.
3. *সবকিছু তোমার ফোনেই থাকে* / *Everything stays on your phone*. Airplane icon. "No account, no ads, free forever."

**C. Permissions.** One page with rows, each with a reason, its own button and a live state.

1. Microphone (main).
2. Notifications (recommended).
3. Floating button: opens its own explanation page.
   - Says exactly what accessibility is used for: finding the keyboard and typing your words.
   - Says what it never does: read, save or send what is on the screen.
   - Needs an **I understand** tap before opening Settings.
   - Display over other apps is offered only if the user skips accessibility.

**এগিয়ে যাও / Continue** is always available. Refused items can be fixed later in Settings.

**D. Languages.**

- বাংলা and English are shown as **ইনস্টল করা আছে / Installed**.
- Choice: **Smart: বাংলা + English** (selected), বাংলা only, English only.
- **আরও ভাষা / More languages** opens the download list. This can be skipped.

**E. Try it.** A large button and the line: "বলো: আজ আবহাওয়া খুব সুন্দর। Let's start the meeting." The real recognizer shows the result. Buttons: **আবার / Again**, **শুরু করি / Start using Shuno**.

### 12.2 Home

- Top: শুনো, search icon, settings icon.
- **Floating button row:** state and switch. If something is missing, it says what and opens the fix.
- Two main actions: **রেকর্ড করো / Record** and **ফাইল আনো / Import file**.
- History grouped by Today, Yesterday and date. Each row: title, first line, length, type, and status (Ready / Writing 43% / Needs attention).
- Tap opens. Long press selects for share or delete. Delete asks first and then offers Undo for 5 seconds.
- Empty state: "এখনো কিছু নেই। একটা রেকর্ড করে দেখো।" with a Record button.

### 12.3 Record

- **Before:** optional title, language choice, **Live text** switch (on), and "Tell people before you record them."
- **During:** large timer, moving matra line, live text that scrolls by itself. Final words use full ink; draft words use soft ink. If the user scrolls up, stop auto-scroll and show "নিচে যাও / Latest".
- Buttons: **Pause/Resume**, **Stop** (large, red), **Bookmark**.
- Recording continues with the screen off. The notification has Pause, Stop and Bookmark.
- Back does not stop the recording; the app shows a red bar at the top of other screens.
- **Stop** saves at once, opens the transcript with the draft, and starts the final pass.
- A phone call may silence the microphone. Mark the gap and continue.

### 12.4 Import

Choose a file → show name, length and size → choose language → **লেখা শুরু করো / Start**. Steps shown: Preparing audio → Listening → Done. Cancel is available. The work continues in the background. Several shared files go in a queue.

### 12.5 Transcript

- Top: editable title, share, menu (Find, Transcribe again, Delete audio only, Delete).
- Text in paragraphs with time and optional speaker name.
- **Tap a word:** playback jumps to that word. The word being spoken has a marigold background.
- Bottom player: play/pause, back 5 s, forward 5 s, speed 0.75×–2×, seek bar with bookmark marks.
- **Speaker:** tap the small label beside a paragraph and choose Person 1, Person 2 or type a name. "Use from here down" is offered. Say that labels are added by hand.
- **Edit:** a clear Edit button opens one paragraph at a time. Save, Cancel and Undo. Edits keep word times (section 13).
- **Transcribe again** warns that edits will be replaced and keeps the old version until the new one is ready.
- Playback stops when the app leaves the screen in v1.

**Share / Export:** Copy text, TXT, SRT, and audio. Options for TXT: times and speaker names. Save with the system file picker or use the Share menu.

### 12.6 Languages

Installed languages with size and delete; available languages with search, size and Download. Built-in languages show an "Included" label. Downloaded languages appear in the language chooser as "only" modes.

### 12.7 My words

Names and special words that Shuno should know, one per row, maximum 200. Sent with `set_context_phrases`. Say "helps", not "guarantees". Use TinyASR's default score. **[unverified]** Measure that it does not harm normal Bangla before turning it on by default.

Second list: **Replace** ("if Shuno writes X, change it to Y"), applied after cleaning to whole words only.

### 12.8 Settings

- **Voice typing:** floating button, size, opacity, when to show, silence stop, vibration, save typed-text history (off by default; audio from voice typing is never kept).
- **Writing:** default language mode, number style, My words.
- **Recording:** live text, keep audio after writing.
- **Storage:** space used by audio and languages, delete old audio.
- **App:** Bangla/English, light/dark/system.
- **Permissions check:** each permission with a Fix button.
- **About:** version, source code, licenses, privacy, report a problem. "Copy problem details" contains app version, phone and error, and **never** transcript text.

Also add a **Quick Settings tile** that opens Shuno and starts recording.

---

## 13. Data

Room database, schema export on, with migration tests from version 1.

```text
transcripts   id, title, type(RECORDING|IMPORT|TYPING), status, createdAt, durationMs,
              languageMode, audioPath?, progress, errorCode?, isDraft
paragraphs    id, transcriptId, position, speaker?, startMs, endMs, text, wordsJson
bookmarks     id, transcriptId, atMs
my_words      id, text
replacements  id, fromText, toText
downloads     fileName, url, version, installedAt, state
```

- `wordsJson` holds `[{t, s, e, lang, j}]`: text, start ms, end ms, language, and join.
- Settings go in DataStore.
- Files: `filesDir/models/`, `filesDir/audio/`, temporary work in `cacheDir/work/`.
- Status: `RECORDING → PROCESSING → READY`, or `FAILED`. On app start, continue `PROCESSING` and recover `RECORDING`.
- Save the final transcript in one database transaction.
- Search title and text with `LIKE`, after Unicode NFC normalization.
- Disable Android cloud backup for the database and audio (`dataExtractionRules`), so transcripts do not leave the phone without the user knowing.

**Editing keeps time:** split old and new text into words and compare them (longest common subsequence). Unchanged words keep their times. New words share the time between their neighbours.

**SRT rules:** UTF-8; at most 2 lines of 42 characters; 1–6 seconds each; break at sentence ends or gaps over 0.6 s; times never overlap. Count visible characters, so Bangla letters with vowel signs are never cut apart.

---

## 14. Testing

### Automatic

- **Rust:** routing rules, cleaning (include `।.`), resampler, SRT, damaged model file, empty audio, silence, 1-second audio.
- **Rust with real models:** Bangla, English and mixed WAV files. Check word times increase and stay inside the audio length.
- **Kotlin:** `BubblePositioner`, insertion text building, spacing, edit-time mapping, version rule for `models.json`, database migration.
- **On a device:** mp3, m4a, wav, mp4, ogg; 44.1 and 48 kHz; mono and stereo.

### Real recordings

Make a folder with matching `.wav` and `.txt` files. The `.txt` is exactly what was said, typed by a person. Use at least 5 speakers, with permission, and do not publish private voices.

| Set | At least | Example |
|---|---:|---|
| Clear Bangla | 20 clips | Normal talking |
| Regional Bangla | 15 | Sylhet, Chattogram, Noakhali and others |
| Clear English, Bangladeshi accent | 15 | |
| Bangla and English in separate sentences | 20 | "মিটিং শেষ। Please send me the file." |
| English words inside Bangla | 20 | "ফাইলটা ইমেইল করে দিও" |
| Noise | 15 | Fan, traffic, tea shop, market |
| Meeting, 2–4 people, phone on table | 3 × 10 min | |

Run `shuno-cli wer` in Smart, Bangla-only and English-only modes. Report word and character error rates for each set in `docs/TESTING.md`. Ignore punctuation and accept both spellings of common loanwords.

- Clean Bangla should be near 17% and clean English near 7% in the test in section 4. If yours is **much** worse, look for an audio bug (sample rate, volume, channels) before changing anything else.
- Smart must beat Bangla-only on the "separate sentences" set. If not, tune the constants in `routing.rs`.
- Noise, dialect and meetings have no known target. Write down the real result honestly.

### Floating button checklist

Test on at least one Samsung and one Xiaomi/Redmi phone if possible. Use Gboard and one more keyboard, in WhatsApp, Messenger, Chrome, Gmail and a notes app.

- [ ] Button at the bottom, keyboard opens → it moves above and returns afterwards
- [ ] Button at the top, keyboard opens → it does not move
- [ ] Keyboard height changes (emoji, suggestions), floating keyboard, rotation, split screen, gesture and 3-button navigation
- [ ] Text goes in once, at the cursor, in empty and filled boxes, and with text selected
- [ ] Password box → button hidden, nothing typed
- [ ] Accessibility off → clipboard mode works
- [ ] Phone restarted → notification appears and turns the button on
- [ ] Button on for 8 hours → no microphone indicator while idle; note battery use

### Long run

Record 60 minutes with the screen off. Check there are no gaps, memory stays steady and the final transcript finishes. Force-stop during another recording and check that recovery works.

---

## 15. Build order

Work in this order. Each checkpoint must pass.

1. **Prepare.** Create the folders, Git repository, `.gitignore`, `LICENSE`, `docs/DECISIONS.md` and the GitHub setup in section 3. Add a first workflow that only prints tool versions.
   *Checkpoint:* the first Actions run is green.

2. **Models and TinyASR.** Write `fetch-models`, vendor the pinned source.
   *Checkpoint:* Actions confirms all four SHA-256 values.

3. **Rust core.** Build `shuno-core` and `shuno-cli`: fixed mode, then routing, cleaning and export. Use a few short FLEURS clips (CC BY 4.0, credit them) as test files, and join some for the mixed test.
   *Checkpoint:* the Actions summary shows correct Bangla, English and mixed text. Smart is better than Bangla-only on the mixed file. Unit tests pass.

4. **Connect to Android.** Create the app, build the `.so`, generate Kotlin, unpack models, transcribe a test WAV on the phone. Add the Test info page.
   *Checkpoint:* the emulator test passes, and the minified `qa` APK from Actions shows correct text on the owner's phone. A second `qa` APK installs over the first. Page alignment is correct. Record model load time, speed and memory.

5. **Microphone and live text.** `MicRecorder`, `EngineHost`, a plain test screen.
   *Checkpoint:* speaking Bangla shows live text. Stopping gives the final Smart text.

6. **Database and recording service.** Recording with screen off, recovery, final pass, notification.
   *Checkpoint:* a 10-minute screen-off recording works; a force-stopped one is recovered.

7. **Floating button test version.** Plain circle, service started from the app, tap to record inside another app, insert text, keyboard avoidance.
   *Checkpoint:* works in WhatsApp and Chrome, with the microphone receiving real sound (not silence). Keyboard test passes. **Solve any problem here before visual work.**

8. **Design system.** Take everything from `design/`: colours, fonts, icons, matra line, logo, strings in both languages, light and dark.
   *Checkpoint:* a preview screen shows all parts with correct Bangla letters at 100% and 200% text size.

9. **Main screens.** Compare a screenshot of each with its picture in `design/screens/`, light and dark. Home, Record, Transcript with word tap, edit, speakers, bookmarks, export.
   *Checkpoint:* tapped words play from the right place. TXT and SRT open correctly in another app.

10. **Import and share-in.** Decoder, resampler, job service, queue.
    *Checkpoint:* every format in section 14 works, including a shared voice note and a one-hour file.

11. **Finished floating button.** All states, menu, Undo, hiding, settings.
    *Checkpoint:* the full floating button checklist passes.

12. **First launch.** Animation, pages, permissions, languages, try-it.
    *Checkpoint:* fresh install in airplane mode reaches a working transcript. Refusing every permission causes no crash or dead end.

13. **Languages, My words, Settings, tile.**
    *Checkpoint:* download, pause, resume, use and delete one extra language.

14. **Quality.** Run section 14, TalkBack, dark mode, small phone and tablet. Fix problems.
    *Checkpoint:* results are written in `docs/TESTING.md`.

15. **Release.** README, screenshots, privacy page, licenses, `release.yml`, signed APK.
    *Checkpoint:* section 16 passes using the signed APK from the draft GitHub Release.

### Signing key

Only needed at step 15. The owner runs these commands in PowerShell and chooses the password. The agent must not see it. If `openssl` is not found, use the **Git Bash** window.

```powershell
openssl req -x509 -newkey rsa:4096 -keyout shuno-key.pem -out shuno-cert.pem -days 10000 -subj "/CN=Shuno"
```

```powershell
openssl pkcs12 -export -inkey shuno-key.pem -in shuno-cert.pem -name shuno -out shuno-release.p12
```

Run them in a folder **outside** the project. Make two backups of `shuno-release.p12` and its password, then delete the two `.pem` files. If the key is lost, existing users cannot receive updates.

Copy the key as text:

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes("$PWD\shuno-release.p12")) | Set-Clipboard
```

The owner then adds two secrets in GitHub → Settings → Secrets and variables → Actions: `RELEASE_KEY_BASE64` (paste) and `RELEASE_KEY_PASSWORD`. The key alias is `shuno`.

---

## 16. Final acceptance list

- [ ] Fresh install works fully in airplane mode
- [ ] Live Bangla text appears while speaking
- [ ] Bangla sentences come out in Bangla; separate English sentences come out in English
- [ ] Floating button works in other apps and never stays under the keyboard
- [ ] No double insertion; nothing typed in password boxes
- [ ] 60-minute recording with the screen off loses no audio
- [ ] mp3, m4a, wav and mp4 import works
- [ ] Tapping a word plays from that word
- [ ] Edit, history, search, TXT and SRT work
- [ ] The microphone is closed whenever Shuno is not listening
- [ ] No network connection except in language list and downloads
- [ ] All screens complete in Bangla and English, light and dark
- [ ] No crash when permissions are refused, storage is full or a model file is damaged
- [ ] No `TODO`, fake data or dead buttons

---

## 17. Open source setup

**License: GPL-3.0-or-later** for Shuno. Anyone may use, change and share it, and published changed versions must also stay open. This fits "free forever" better than a license that allows closed copies. Apache 2.0 code such as TinyASR can be used inside a GPLv3 app.

`NOTICE` and the About screen must credit:

- TinyASR and its models: Apache 2.0
- Silero VAD: MIT
- YODAS v3, TinyASR's main training data: CC BY 3.0
- Anek Bangla and Noto Sans Bengali: SIL OFL 1.1
- All other libraries, generated automatically

**README:** what Shuno is (Bangla and English), screenshots, install steps including the "restricted setting" fix, privacy, honest limits, build steps, credits.

**CONTRIBUTING:** set-up, how to run tests, how to fix translations, and how to report a wrong transcript. Ask people **not** to upload private recordings. Good first tasks: translations, test phrases, phone-specific fixes.

**GitHub:** issue forms for bug, accuracy and idea. Builds and releases follow section 3.

**Installing outside Google Play:** Google is introducing developer verification for Android apps, with a wider rollout during 2027. Apps from unregistered developers may need extra steps to install. Reports differ on dates and details, so check Google's official page before release. The owner decides whether to register.

---

## 18. Windows later

> Replaced by [`DESKTOP_PLAN.md`](DESKTOP_PLAN.md) (Windows, Linux, and macOS).

After Android works, `shuno-core` is reused without changes, because it contains no Android code. `shuno-cli` already proves it runs on Windows. The Windows app adds its own microphone input (WASAPI), a floating button, a global shortcut, text insertion and a desktop screen, for example with Tauri or Slint. TinyASR includes faster code paths for AVX2 and newer processors. Do not start this before section 16 passes.

---

## 19. Known risks

| Risk | What to do |
|---|---|
| Cheap phones may be slow; no measurement exists | Measure in step 4. Use `low_cpu`, then beam 1, then turn live text off. The final pass can take longer |
| Language change inside one sentence | Keep the limit in the README. Collect real examples |
| Microphone silent when started from the floating button | Test in step 7 on real phones. Start the service only from the app or a notification |
| Phone brands stop background services | Notification to restart, plus battery tip |
| Accessibility blocked (APK install, Advanced Protection) | Help steps and clipboard mode |
| TinyASR changes | Pinned commit and hashes. Update only on purpose, with the tests run again |
| Problems appear only on the phone, and there is no cable debugging | Test info page with the last crash |
| UniFFI/JNA breaks in release build | Test the minified build from step 4 onward |

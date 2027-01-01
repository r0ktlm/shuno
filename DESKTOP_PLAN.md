# Shuno (শুনো) for Windows, Linux and macOS: complete build plan

> ### মালিকের জন্য, সহজ ভাষায়
> - এটা একটাই প্ল্যান, কিন্তু তিনটা অ্যাপের জন্য: Windows, Linux আর Mac। ফোনের অ্যাপের প্ল্যান আলাদা (`SHUNO_PLAN.md`)।
> - সব কোড Rust-এ। তিনটা অ্যাপ একই কোড থেকে বানানো হয়, শুধু মাইক, চাবি আর লেখা বসানোর অংশ আলাদা।
> - Windows আর Linux-এ একটাই ফাইল: ডাউনলোড করে চালাও। Mac-এর জন্য ডাউনলোড ফাইল থাকবে না: যার দরকার, সে README দেখে নিজের Mac-এ এক কমান্ডে বানিয়ে নেবে।
> - বাংলা আর English মডেল ফাইলের ভেতরেই থাকবে, তাই ইন্টারনেট লাগবে না। প্রতিটা ফাইল ১০০ MB-র কিছু বেশি হতে পারে।
> - ডিজাইন `design/desktop/` ফোল্ডারে। লোগো পরে বদলাতে চাইলে সেকশন ৫ দেখো: একটা ফাইল বদলালেই সব জায়গায় বদলে যাবে।
> - মাইক, চাবি আর অন্য অ্যাপে লেখা বসানো আসল কম্পিউটারে তোমাকেই চালিয়ে দেখতে হবে। GitHub সেটা পুরোপুরি পরীক্ষা করতে পারে না।

**Date of research:** 1 January 2027. **Repository:** `https://github.com/r0ktlm/shuno`. **License:** GPL-3.0-or-later.

---

## 0. Instructions for the coding agent

The owner is not a programmer. Make technical decisions yourself and explain problems in simple words.

1. Read, in this order: this whole file; `design/desktop/DESIGN.html` and the pictures in `design/desktop/screens/`; sections 2, 4, 7 and 17 of `SHUNO_PLAN.md`; the source of `rust/shuno-core`. Then follow **section 17** in order.
2. **The design folder decides how things look. This file decides how things behave.** Screen names such as K3 or T1 are the ids in the design file.
3. This file replaces section 18 of `SHUNO_PLAN.md`.
4. Nothing here has been compiled. Version numbers were checked on crates.io on the date above. Facts marked **[test]** come from documentation or other projects and must be proven by you before you build on them. If a real API differs, follow the API and keep the behaviour.
5. Work through all steps in one go. Do not wait for the owner between steps. Collect everything that needs human hands in `docs/DESKTOP_OWNER_TESTS.md` (section 16) and continue.
6. Stop and ask only for: a password or secret, a cost, a force push, a model hash that does not match, or a shared file that the Android work is changing at the same time.
7. Never fake a result. No made-up transcript text, no dead buttons, no `TODO`. If something cannot be tested, write "not tested" and why.
8. Record every change from this plan in `docs/DESKTOP_DECISIONS.md`, with the reason.
9. All builds run on GitHub Actions. Do not ask the owner to install Rust or Visual Studio.

### Another agent is building the Android app right now

It works in `D:\Projects\Shuno` on `main`. Two agents in one folder will damage each other's work. So:

1. In `D:\Projects\Shuno`, commit **only** the plan and the design, without touching anything else that is staged or changed:

   ```powershell
   git add -- DESKTOP_PLAN.md design/desktop
   ```
   ```powershell
   git commit --only -m "docs: add desktop plan and design" -- DESKTOP_PLAN.md design/desktop
   ```

   If they are already committed, skip this. If Git says `index.lock` exists, the other agent is busy: wait 30 seconds and retry. Do not delete the lock.
2. Create your own folder and branch, and do everything else there:

   ```powershell
   git worktree add ..\Shuno-desktop -b desktop
   ```
3. Never edit files, switch branches or run `git stash` in `D:\Projects\Shuno` after this.
4. Your files: `desktop/`, `design/desktop/`, `docs/DESKTOP_*.md`, `.github/workflows/desktop*.yml`, `DESKTOP_PLAN.md`.
5. Shared files: `rust/shuno-core`, `.gitignore`, `.gitattributes`, `README.md`, `NOTICE`, `CONTRIBUTING.md`, `design/logo`. Change them only by **adding**. Never change what an existing function returns. The Android workflow must stay green.
6. Never touch `android/`, `rust/shuno-ffi`, `rust/vendor`, `build.yml` or the Android release workflow.
7. Push the branch, open one pull request, and merge `origin/main` into `desktop` before each checkpoint. Resolve conflicts by keeping both sides. Never force push. Merge the pull request only when Android and desktop checks are both green.

---

## 1. The product

A free, open source, offline voice app for the computer, with the same engine and the same look as the phone app.

| The user can | How |
|---|---|
| Type by voice in any app | Hold `Ctrl Alt Space`, speak, let go. Text appears at the cursor |
| Keep listening without holding | Press the same keys once, press again to stop |
| Start with the mouse | Click the small "thread" at the edge of the screen |
| Record a meeting or an online call | Own microphone and computer sound together, each on its own track |
| See who spoke | "You" and "Other side", taken from the two tracks |
| Turn audio and video files into text | Drop files on the window, or use the command line |
| Read, play, edit, search, name people, export | Transcript page, with TXT, DOCX, SRT and FLAC |
| Mix Bangla and English | Smart mode, the same rules as the phone |
| Add languages, own words and corrections | Same as the phone |

**Not in version 1:** automatic separation of several people on the other side, translation, summaries, cloud, sync with the phone, automatic updates, app stores.

**Privacy rules that may never be broken**

- The network is used only when the user opens the language list, downloads a language, or presses "Check for updates".
- No analytics, no crash upload, no account.
- The microphone is open only while the app shows that it listens. Logs never contain spoken text, window titles or file names.

---

## 2. Main decisions

| Topic | Decision | Why |
|---|---|---|
| Language | Rust everywhere. UI in Slint `.slint` files, compiled into Rust | Owner's wish; one code base |
| UI | **Slint 1.19.1**, with winit and FemtoVG | Shapes Bangla correctly, custom windows, tray, accessibility, no browser engine |
| Not Tauri | It needs HTML, JavaScript and a system web view | Not pure Rust, and no single file on Linux |
| Engine | Existing `rust/shuno-core` used by path | Same results as the phone |
| Files | One executable per processor for Windows and Linux. macOS: no download, users build `Shuno.app` themselves | Owner's decision: no Apple Developer account. Section 13 |
| Database | SQLite, compiled in | No install needed |
| Linux display | X11, also through XWayland, by default | GNOME does not let a Wayland app stay on top or know its position |
| Text insertion | Paste, then restore the clipboard | One undo step, safe for Bangla vowel signs |

**Honest note for the README:** our code is Rust. SQLite and libopus are small, well known C libraries that are compiled into the file. System libraries of each OS are also used.

Slint is used under its GPL-3.0-only option. Our source stays GPL-3.0-or-later; the finished app files are distributed under **GPLv3**. Say this in `NOTICE`.

### Versions

Rust **1.101.0**, edition 2024. Commit `desktop/Cargo.lock`, and always build with `--locked`.

| Crate | Version | For |
|---|---|---|
| slint, slint-build | 1.19.1 | UI, tray |
| winit | 0.30.13 | Must match the version Slint uses |
| cpal | 0.18.2 | Microphone, computer sound, playback |
| symphonia | 0.6.1 | Reading media files |
| symphonia-adapter-libopus | 0.3.0 | WhatsApp, Telegram and Messenger voice notes |
| flacenc | 0.5.1 | Saving audio |
| rusqlite | 0.44.0, `bundled` | Data |
| global-hotkey | 0.11.0 | Shortcut on Windows, macOS, X11 |
| arboard | 3.7.0 | Clipboard |
| rfd | 0.18.0 | File dialogs |
| ureq | 3.6.1, rustls | Downloads |
| windows | 0.101.0 | Windows APIs |
| objc2 and its framework crates | 0.6.5 | macOS APIs |
| ashpd / zbus / reis | 0.14.3 / 6.12.0 / 0.7.1 | Wayland portals, typing |
| x11rb / atspi | 0.14.0 / 0.30.0 | X11, Linux cursor position |
| unicode-segmentation / similar | 1.14.0 / 3.3.0 | Visible letters, edit times |
| resvg | 0.51.0 | Logo generator (`xtask` only) |
| cargo-deny / cargo-about | 0.22.3 / 0.9.3 | License check, credits page |

Also use `flate2`, `sha2`, `serde_json`, `zip` (DOCX), `tracing` and `clap`, at the newest version on the day you start. If two crates need different versions of the same system crate, accept the duplicate; do not downgrade Slint. Pin all GitHub Actions to the commit hashes already listed in `docs/DECISIONS.md`.

---

## 3. Systems and downloads

| File | Runs on | Built on |
|---|---|---|
| `Shuno-<version>-windows-x64.exe` | Windows 10 22H2, Windows 11 | `windows-2022` |
| `Shuno-<version>-windows-arm64.exe` | Windows 11 on ARM | `windows-11-arm` |
| `Shuno-<version>-linux-x64` | glibc 2.35 or newer: Ubuntu 22.04+, Debian 12+, Fedora, Arch, Mint 21+ | `ubuntu-22.04` |
| `Shuno-<version>-linux-arm64` | Same, ARM | `ubuntu-22.04-arm` |
| `SHA256SUMS.txt` | | |

**macOS 13+, Apple silicon and Intel: source only.** Nothing for macOS is published. The user builds `Shuno.app` for their own Mac (section 13). Computer sound needs **14.6**. CI still builds and tests it on `macos-26` and `macos-26-intel`, so the source always works.

Windows 7 and 8, 32-bit systems and Alpine (musl) are not supported. On an older system show a clear message where possible.

---

## 4. Project structure

One repository holds everything. The phone app and the desktop app share `rust/shuno-core`, the fonts, the logo and the model scripts.

```text
README.md                     all four systems, and how to build each
SHUNO_PLAN.md                 phone plan
DESKTOP_PLAN.md               this file
android/                      phone app (do not touch)
rust/                         shared engine (add only)
design/
  logo/                       the one place for the logo (section 5)
  fonts/
  desktop/DESIGN.html, screens/
desktop/
  Cargo.toml                  its own workspace
  Cargo.lock
  brand.toml                  name, app id, links, colours of the icon
  deny.toml  about.toml
  app/                        crate "shuno-desktop", program name "shuno"
    build.rs                  slint-build, Windows icon and manifest
    ui/                       .slint files: tokens, pieces, one file per page, overlay
    i18n/bn.toml, en.toml     every word on screen
    src/
      main.rs                 starts the UI or the command line
      cli.rs
      engine/                 one worker thread, live and final jobs
      audio/                  capture, loopback, mixer, import, playback, flac
      data/                   sqlite, migrations, models, languages
      text/                   line layout, edit times, docx
      dictation/              state machine, insertion rules, undo
      platform/
        mod.rs                the trait below
        windows/  macos/  linux/
    tests/
  xtask/                      crate "xtask": brand, package, screenshots, licenses
.github/workflows/
  desktop.yml
  desktop-release.yml
```

`desktop/` is a separate workspace so that its large dependency list can never slow or break the phone build. It uses `shuno-core = { path = "../../rust/shuno-core" }`. Use `panic = "unwind"` so one bad job cannot close the whole app.

### Who may contain system code

Only `platform/`. Everything else must compile the same on all three systems.

```rust
pub trait Platform: Send + Sync {
    fn focus_info(&self) -> FocusInfo;                 // app id, password box?, elevated?
    fn caret_rect(&self) -> Option<ScreenRect>;        // physical pixels; None when unknown
    fn insert(&self, text: &str, how: InsertMode) -> InsertResult; // Inserted | CopiedOnly | Blocked
    fn undo_last(&self) -> bool;
    fn register_hotkey(&self, keys: &Hotkey) -> Result<(), HotkeyError>; // sends Pressed / Released
    fn prepare_overlay(&self, window: &slint::Window); // on top, never takes focus
    fn permissions(&self) -> Vec<PermissionState>;
    fn open_permission(&self, which: Permission);
    fn set_start_with_system(&self, on: bool) -> Result<(), Error>;
    fn fullscreen_app_active(&self) -> bool;
}
```

### Threads

| Thread | Work | Rule |
|---|---|---|
| UI | Slint only | Never waits for disk, audio, models or another app |
| Audio callback | Copies samples into a ring buffer | No locks, no memory allocation, no logging |
| Writer | Saves audio, levels for the line | |
| Engine | Owns `shuno_core::Engine` and runs jobs one after another | Live typing goes before file jobs. A file job pauses between its steps |
| Platform | Cursor position and insertion | Every call to another app has a 250 ms limit |

Model memory: unload after 3 minutes without use. On computers with 8 GB RAM or more, call `Engine::new` with `keep_two_models = true`. Use at most half of the processor's cores, between 2 and 8; read how `shuno-core` chooses threads first and add an optional setting there if needed, without changing the phone's default.

---

## 5. Changing the logo and name later

The owner wants to change the logo later without a programmer. Build it this way from the first step:

```text
design/logo/mark-green.svg     mark for light places
design/logo/mark-white.svg     mark for dark places
design/logo/app-icon.svg       square icon, 1024 x 1024
desktop/brand.toml             name_bn, name_en, app_id, website, colours
```

`cargo run -p xtask -- brand` reads only these files and writes to `desktop/app/assets/generated/`:

- Windows `.ico`: 16, 20, 24, 32, 40, 48, 64, 256
- macOS `.icns` (16 to 1024) and a black template image for the menu bar
- Linux PNG 16 to 512 and the scalable SVG
- Tray icons for idle and listening, in light and dark
- The mark used inside Slint

Rules:

- CI runs the generator and fails if the result differs from what is committed. Nobody edits generated files by hand.
- The first-start animation draws the word from `name_bn` in Anek Bangla. If a new logo is not built on the line, the setting `intro = "fade"` in `brand.toml` shows `app-icon.svg` instead. Implement both.
- Name, app id and links never appear as plain text in the code. Read them from `brand.toml` at build time.
- App id: `app.shuno.Shuno`. **Never change it after the first release**: settings, macOS permissions and Linux shortcuts belong to it.
- Write the steps in `docs/CHANGE_LOGO.md` in Bangla and English: replace the SVG files, run the "Update logo" job on GitHub, merge. Add this as a manual job in `desktop.yml` that opens a pull request with the new files. It also names the two Android icon files that must be replaced for the phone.

---

## 6. Design rules the code must keep

Read the design file for the full picture. The idea: Bangla letters hang from a line, the মাত্রা. On the phone that line is the voice. On the desktop it is also the window: menu, days, player and voice typing all hang from it.

- **Line and letters become one.** In Anek Bangla 600 the top line of the letters sits .635 to .539 em above the baseline. Draw the line from the font's baseline, rounded to whole physical pixels, at every scale from 100% to 300%. Check at 4x zoom that there is no double edge.
- Titles that contain Latin letters hang a little lower, as in the design.
- **Straight means finished. Moving means sound or work.** Nothing else moves for decoration.
- Red only while the microphone is open or when something is missing.
- No cards in a grid, no gradients, no glass, no emoji, no illustrations.
- Fonts come from `design/fonts` and are compiled in. Never depend on fonts installed on the computer. For other scripts (Arabic, Hindi and so on) use the system's own fonts as fallback.
- All sizes are logical pixels. Move between screens with different scaling without blur or jumps.
- All words come from `i18n/`. A test fails if a key is missing in one language. Use Bangla digits in Bangla.
- Every control has an accessible name and role. Everything works with the keyboard.
- "Less motion" turned on in the system: no waves; level is shown by line thickness, 2 to 6 px.

### Drawing the lines

Build the SVG path text in Rust and bind it to one Slint `Path`. Redraw at 30 frames per second only while something moves, and not at all when the window is hidden. Target: under 3% of one core for the overlay, 0% when idle.

- `live`: both directions, amplitude from the sound level.
- `settle`: straight up to the written part, moving after it.
- `duo`: user's level pushes up, the other side pulls down. New sound enters at the right and moves left at 90 px per second.
- Level: RMS over 33 ms, −50 dB to −10 dB mapped to 0–1, rise 40 ms, fall 180 ms.

### Transcript text

Slint cannot tell which word inside a long text was clicked. So lay out the text in Rust:

1. Split a paragraph at spaces. Each piece is one word from the engine, with its time. Splitting at spaces never breaks Bangla shaping.
2. Measure each word once with the real font; cache by word, font size and scale.
3. Fill lines up to the column width, without dividing a word. Words longer than the line are cut between grapheme clusters.
4. Show only visible lines with a virtual list. A 3-hour transcript must scroll smoothly.
5. Click finds the word by position. Dragging selects across words and paragraphs. `Ctrl C` copies clean text.
6. Double click replaces that paragraph with a normal multi-line text field at the same place and size, with the cursor at the clicked word. Leaving the field saves. Unchanged words keep their times and new words share the gap, as in `SHUNO_PLAN.md` section 13.

---

## 7. Voice typing

### State machine

```text
Resting → Starting → Listening → Writing → Done (4 s) → Resting
                         ↘ Cancelled          ↘ Problem (3 s)
```

- Key down starts at once. Keep the last 300 ms of microphone sound **only while in Starting or Listening**, never before.
- Released after more than 350 ms: stop and write. Released sooner: stay listening until the next press. Setting: hold and press (default), hold only, press only.
- Stop by itself after 8 s of silence, only in press mode. Maximum 10 minutes.
- `Esc` cancels. Register it only while listening, and release it afterwards.
- On start, save the focused app and box. If another app is in front when the text is ready, do not type there: copy the text and say "কপি হয়েছে, পেস্ট করো" / "Copied. Paste it".
- Live words come from `LiveSession`. Send 320 ms of 16 kHz sound at a time. At the end run the normal final pass (`start_job`) on the temporary file and insert **only its result**, once.
- If the final pass takes more than 8 s, insert the live text, and do not replace it later.
- Delete the temporary sound right after insertion. Typed text is not kept in Notes unless the user turns on "বলা লেখা খাতায় রাখো" / "Keep what I dictate"; off by default.
- Put a space before the text only if the character before the cursor is known and is not a space, line start or opening bracket.

### The overlay (K1 to K7)

- Two small borderless, transparent, always-on-top windows: the thread and the slate. They **never take the focus**. Clicking their buttons must leave the cursor in the other app.
- Slate under the cursor: 8 px below it, left edge at the cursor, kept 12 px inside the screen's working area, above the cursor if there is no room below. It does not follow while the user speaks.
- Cursor unknown: bottom centre of the screen with the focused window, 24 px above the working area's edge. Never guess from the mouse.
- Thread: remembered per screen by edge and percentage. If that screen is gone, use the main one. Hidden in full screen apps and during screen sharing if the system tells us.
- Hover opens after 150 ms, closes after 300 ms.
- Draft text: one row, the newest words visible.

### Inserting text

1. If the focused box is a password box, do nothing and say "পাসওয়ার্ডের ঘরে লিখি না" / "I do not write in password boxes". Best effort on Linux.
2. Save the clipboard: text, HTML, image and files where possible. If it holds something that cannot be restored, use typing mode.
3. Put the text on the clipboard, marked as excluded from clipboard history.
4. Wait until the user has released all modifier keys (at most 1 s), then send paste: `Ctrl V`, macOS `⌘ V`, terminals `Ctrl Shift V`. Keep the list of terminals in one file.
5. Restore the old clipboard after 400 ms, and only if nobody else has changed it since.
6. Setting per app: paste, type letter by letter, or copy only.
7. **Never try a second method after a paste was sent.** Double text is worse than no text.

"Undo" sends `Ctrl Z` / `⌘ Z` once, to the same app only. Remove the Undo button at the first key or click there, where the system lets us see that; otherwise after 4 s. Do not install a general key logger to detect it.

---

## 8. System parts

### Windows

| Part | How |
|---|---|
| Keys | `global-hotkey` for press. For release, poll `GetAsyncKeyState` every 15 ms while held. No keyboard hook |
| Cursor place, first answer wins | `GetGUIThreadInfo`; then MSAA `OBJID_CARET` on the focused window; then UI Automation `TextPattern2.GetCaretRange`; then the selection of `TextPattern`. On the platform thread **[test in Notepad, Word, Chrome, VS Code]** |
| Password box | UI Automation `IsPassword` |
| Typing mode | `SendInput` with `KEYEVENTF_UNICODE`, whole text in one call |
| Programs run as administrator | Windows blocks input from normal programs. Detect, then copy only and explain. Never ask for administrator rights |
| Overlay | `WS_EX_NOACTIVATE`, `WS_EX_TOOLWINDOW`, `WS_EX_TOPMOST`; answer `WM_MOUSEACTIVATE` with `MA_NOACTIVATE` |
| Main window | No frame; keep snap layouts and shadow by answering `WM_NCHITTEST` correctly for the edges, title strip and maximize button |
| Start with computer | `HKCU\Software\Microsoft\Windows\CurrentVersion\Run` |
| Manifest | Per-monitor DPI v2, UTF-8, long paths, `asInvoker` |
| Console | GUI program. For command line use call `AttachConsole`; file output with `-o` must always work |

### macOS

| Part | How |
|---|---|
| Keys | `global-hotkey` (gives press and release) |
| Cursor place | Accessibility API: focused element, selected range, bounds for range. Coordinates start at the top of the main screen |
| Password box | Role of the focused element, and `IsSecureEventInputEnabled` |
| Insert | `CGEvent` for `⌘ V`. Typing mode: at most 20 UTF-16 units per event, never cutting a grapheme cluster |
| Overlay | Must be a non-activating `NSPanel`, level above normal windows, shown on all Spaces **[test]**. winit creates an `NSWindow`; change its class or use the fallback in step 2 of section 17 |
| App style | Menu bar item; Dock icon only while the main window is open |
| Info.plist | `NSMicrophoneUsageDescription`, `NSAudioCaptureUsageDescription`, in Bangla and English; minimum system 13.0 |
| Permissions | Microphone, Accessibility, and system audio on first use. Page F3 updates when the user returns |
| Start with computer | `SMAppService` |
| System menu | Shuno, Edit, Window with normal shortcuts, or `⌘ C` and `⌘ V` will not work in text fields |

Permissions are tied to the signature. See section 13.

### Linux

Use X11, also inside Wayland through XWayland, whenever `DISPLAY` exists. Set this before Slint starts. `SHUNO_WAYLAND=1` forces native Wayland for testing.

| Part | X11 session | Wayland session |
|---|---|---|
| Keys | `global-hotkey` | `GlobalShortcuts` portal through `ashpd`. Works on KDE, Hyprland and GNOME 48+ **[test]**. Otherwise show the command `shuno toggle`, which the user can assign in the desktop's own keyboard settings |
| Cursor place | AT-SPI | Not possible in general: use the bottom centre |
| Insert | XTest `Ctrl V` | `RemoteDesktop` portal with a saved token, keyboard only. Otherwise copy only |
| Overlay | Override-redirect window, or notification type with no focus | Through XWayland |
| Password box | AT-SPI role | Unknown: say so in settings |
| Tray | Slint's tray. GNOME has none without an extension, so the app must be usable without a tray |
| Start with computer | `~/.config/autostart/` file | Same |

Portal notes: the portal needs the installed `.desktop` file with the same app id first; repeated "activated" signals while a key is held count as one press; if the release signal never comes, switch to press mode and tell the user.

`shuno --install` copies the program to `~/.local/bin/shuno` and writes the `.desktop` file and icons. `shuno --uninstall` removes exactly those, and asks before deleting recordings. On first start the app offers the same with one button. No root rights, ever.

---

## 9. Sound

### Recording

- Ask the device for its own format, mix to mono, and convert to 16 kHz with the existing `SincResampler`.
- Write each source to its own 16-bit WAV, flush and fix the header every 5 s.
- **Both tracks share one clock.** Count time from the recording's start using the timestamps from cpal. Fill missing time with silence. If a source drifts more than 50 ms, correct it by inserting or dropping samples in a quiet part.
- Device unplugged: switch to the new default device, keep recording, show a short message. Computer going to sleep: save, and continue as the same recording after waking.
- Free space: warn under 1 GB, stop safely under 200 MB. Prevent sleep while recording.
- On start look for unfinished recordings, repair them and offer "রেকর্ড ফেরত আনো" / "Recover recording".

### Computer sound

| System | How |
|---|---|
| Windows | cpal: open the output device as an input (WASAPI loopback). It sends **nothing** while silent, so gaps must be filled |
| macOS 14.6+ | cpal's process tap **[test]**. The first use asks for permission. Open it off the UI thread. Below 14.6 hide the switch and say which version is needed |
| Linux | The `.monitor` source of the default output, through cpal's PulseAudio host, which also works with PipeWire **[test]** |

The app always records **everything** the computer plays, including notifications. Say that in the help text.

### Two voices, one transcript

1. Run the microphone track and the computer track as two file jobs, one after the other.
2. Words from the microphone belong to "You". Words from the computer belong to "Other side".
3. Put them together by time into paragraphs. A new paragraph starts when the side changes or by the rules in `clean.rs`. If both speak at once, finish one sentence before changing side.
4. **Echo:** without headphones the microphone also hears the other side. Drop a microphone utterance if a computer utterance overlaps at least 60% of its time, their texts are at least 0.7 similar, and the microphone is quieter than the user's normal level. Keep these numbers as constants, with tests. When unsure, keep the text.
5. While recording, show live text from the side that is louder, and keep the other for the final pass. If the processor cannot keep up, stop live text, never the recording.

Afterwards, store both tracks as FLAC, check that they open and have the right length, and then delete the WAV files. Play them mixed.

### Importing files

Symphonia: mp3, m4a and mp4 (AAC-LC, ALAC), wav, flac, ogg, and mkv or webm with supported audio. Opus through the libopus adapter. Read piece by piece; never the whole file in memory. Take the first audio track of a video.

Not supported: HE-AAC, AC-3, WMA, protected files. Say "এই ধরনের ফাইল পড়তে পারি না। MP3 বা WAV করে দাও।" / "I cannot read this kind of file. Convert it to MP3 or WAV." Several files wait in a queue, which survives closing the app.

---

## 10. Data

| System | Folder |
|---|---|
| Windows | `%LOCALAPPDATA%\Shuno` |
| macOS | `~/Library/Application Support/Shuno` |
| Linux | `$XDG_DATA_HOME/shuno`, normally `~/.local/share/shuno` |

Inside: `shuno.db`, `settings.json`, `models/`, `audio/`, `work/`, `logs/` (at most 5 MB in total).

Use the tables from `SHUNO_PLAN.md` section 13 with these differences: `transcripts` has `micPath` and `computerPath`; `paragraphs` has `side` (`me`, `other`, `none`) and `speaker`. Each word in `wordsJson` also stores its side. WAL mode, foreign keys on, numbered migrations with a test for each. Save a finished transcript in one transaction. Write settings to a temporary file, then rename.

- Only one copy of the app runs. A second start opens the first one's window or passes on its files and commands, through a named pipe on Windows and a socket in the user's own runtime folder elsewhere.
- Delete goes to "Recently deleted" for 30 days.
- Search: title and text, after Unicode NFC, opens at the word.
- "Keep audio after writing" off: delete the sound once the transcript is ready, after saying so once.

### Models

The four files, their sizes and SHA-256 values are in `SHUNO_PLAN.md` section 2 and `scripts/fetch-models.sh`. Use that script; do not copy the list.

- Cargo feature `bundled-models` puts the four `.gz` files into the program with `include_bytes!`. Without it, the program reads them from `SHUNO_MODELS_DIR`. macOS always reads them from `Contents/Resources/models`, where `xtask package` copies them.
- First start: check free space (200 MB), check the SHA-256 of the packed file, unpack to a temporary file, check the size, rename, then store a small "ready" file. This happens during F1. Later starts compare only size and version.
- A damaged file is unpacked again by itself.
- More languages: same rules as `SHUNO_PLAN.md` section 7, except the mobile data question.

---

## 11. Export

| Format | Rules |
|---|---|
| Copy, TXT | `shuno_core::export_txt`; times and names can be turned off. UTF-8 |
| SRT | `shuno_core::export_srt`. With two sides, cues must not overlap |
| DOCX | Written in Rust with `zip`: title, date, names in bold, times in grey. Set `w:cs` fonts and `w:lang w:bidi="bn-BD"` so Word shapes Bangla correctly. Font name "Nirmala UI" with normal fallback |
| FLAC | Both tracks mixed, or two files |

Suggest `<title> <date>` as the file name, without characters Windows forbids.

---

## 12. Command line

The same file also works without a window. Good for scripts, and it lets CI test the real product.

```text
shuno                                 open the app
shuno transcribe FILE... [-o DIR] [--format txt|srt|docx|json] [--lang smart|bn|en]
shuno toggle | start | stop | cancel  control voice typing in the running app
shuno record [--mic] [--computer] [-o FILE]   until Ctrl C
shuno doctor                          checks models, sound, keys, permissions; prints no private data
shuno --install | --uninstall         Linux
shuno --version | --licenses | --help
```

`transcribe` prints text to standard output and progress to standard error. Exit codes: 0 good, 1 failed, 2 wrong use.

---

## 13. One file, signing, release

### Windows

Static C runtime (`-C target-feature=+crt-static`). One `.exe`, no installer. Settings offers "Start menu shortcut" and "Start with the computer"; both point to the program's present place and are repaired if it moved. CI checks with `dumpbin /dependents` that only system DLLs are needed.

Without a paid certificate Windows shows "Windows protected your PC". The README explains **More info → Run anyway** and how to check the SHA-256. After the first public release the owner can apply to SignPath Foundation, which signs open source projects for free but may refuse. Keep a place for this in the release workflow.

### Linux

One file per processor. Build on Ubuntu 22.04. CI lists `ldd` and fails on anything outside an allow-list (glibc family, and libraries every desktop has, such as X11, GL, fontconfig, ALSA). Load optional libraries at run time where the crates allow it. If a library is missing, name the package for Ubuntu, Fedora and Arch.

### macOS

There is no Apple Developer account and no macOS download. Do not publish a `.dmg` or `.app`, not as a release file and not as a CI artifact. Do not ask the owner for Apple secrets.

`cargo run -p xtask --release -- package` on a Mac does everything in one command:

1. Builds for the processor of that Mac only.
2. Makes `desktop/dist/Shuno.app` with `Info.plist`, icon and the models in `Contents/Resources/models`.
3. Signs it on that Mac. Uses the identity in `SHUNO_SIGN_IDENTITY` if set, otherwise ad hoc (`codesign --force --sign -`).
4. Checks the signature, then prints how to move the app to Applications.

An app built on the same Mac is not marked as downloaded, so macOS should not show the "cannot verify" warning **[test]**.

With an ad hoc signature every new build looks like a new app, so macOS forgets the Accessibility permission. The README must say: after building a newer version, open System Settings → Privacy & Security → Accessibility, remove Shuno with the minus button, and add it again. For people who rebuild often, describe in `docs/BUILD_MACOS.md` how to make their own code signing certificate in Keychain Access (Certificate Assistant → Create a Certificate → Code Signing) and set `SHUNO_SIGN_IDENTITY`.

### Workflows

`desktop.yml` runs on pull requests and on `main`, only when `desktop/`, `rust/`, `design/` or `scripts/` change:

1. **check** (Linux): fmt, clippy with warnings as errors, `cargo-deny`, translations complete, brand files current, no network code outside `data/languages.rs` and the update check.
2. **test** (Windows, Linux, macOS at the same time): unit tests, then real-model tests with the audio from `scripts/fetch-test-audio.sh`.
3. **screens**: every page, light and dark, Bangla and English, at 100% and 200%. Upload them, and put a side-by-side with `design/desktop/screens` in the summary.
4. **build**: all files from section 3, and on both macOS runners the exact README commands, ending with a working `Shuno.app` that is thrown away. Then on a clean runner of the same system, without the source folder and with models bundled: `shuno --version`, `shuno doctor`, and `shuno transcribe` of a Bangla, an English and a mixed clip. Keep test builds for 14 days.

Cache Cargo folders and models. Never upload models or test audio as artifacts. Use `permissions: contents: read`.

`desktop-release.yml` runs for tags `desktop-v*`. Phone tags `v*` must not start it, and the reverse. It builds the Windows and Linux files again, writes `SHA256SUMS.txt` and the credits, and creates a **draft** release. Only the owner publishes it.

---

## 14. README: text to add

Keep the phone part. Add the desktop part, and make sure the first lines say that one project serves Android, Windows, Linux and macOS. Add pictures from the real app, not from the design. Before release, run every command below on a clean runner and correct it if needed.

````markdown
## Download

| System | File |
|---|---|
| Android | `Shuno-<version>.apk` |
| Windows 10 and 11 | `Shuno-<version>-windows-x64.exe` |
| Linux | `Shuno-<version>-linux-x64` |
| macOS 13 and newer | No download. [Build it yourself](#build-it-yourself), one command |

Everything is on the [Releases](https://github.com/r0ktlm/shuno/releases) page.
Bangla and English work offline at once. Nothing else to install.

## Build it yourself

One repository holds all four apps. The speech engine in `rust/` is shared.

You need Git, Rust 1.101.0 from https://rustup.rs, and about 10 GB of free space.

| System | Also needed |
|---|---|
| Windows | Visual Studio Build Tools with "Desktop development with C++", CMake, Git Bash |
| Ubuntu, Debian | `sudo apt install build-essential cmake pkg-config libasound2-dev libpulse-dev libfontconfig-dev libxkbcommon-dev libxkbcommon-x11-dev libwayland-dev` |
| macOS | `xcode-select --install`, and CMake |

Get the code and the speech models. On Windows use Git Bash for these:

    git clone https://github.com/r0ktlm/shuno.git
    cd shuno
    bash scripts/fetch-models.sh --cache-dir models/cache --unpack models/unpacked

Build one file with everything inside:

    cd desktop
    cargo build --release --locked -p shuno-desktop --features bundled-models

The app is `desktop/target/release/shuno` (`shuno.exe` on Windows).
For a Windows file that needs no extra DLLs:

    cargo run -p xtask --release -- package

### macOS

There is no ready-made Mac app, because that needs a paid Apple account.
After getting the code and the models, run:

    cd desktop
    cargo run -p xtask --release -- package
    cp -R dist/Shuno.app /Applications/
    open /Applications/Shuno.app

Allow Microphone and Accessibility when asked. After building a newer
version, remove Shuno from the Accessibility list and add it again.

Run the tests:

    cargo test --locked

Android: see "Build for Android".

## Change the logo

See `docs/CHANGE_LOGO.md`.
````

Also describe: first use, keys, permissions with pictures, Linux differences, privacy, known limits, credits. Write README in English with a Bangla section. Update `NOTICE`, `CONTRIBUTING.md`, the issue forms (add "System"), and section 18 of `SHUNO_PLAN.md` (one line that points here).

---

## 15. Automatic tests

- **Merge of two sides:** order, both speaking, echo removal, and cases where echo must **not** be removed.
- **Clock:** gaps, drift, device change, one source starting late.
- **State machine:** hold, short press, double press, Esc in every state, focus change, slow final pass, error in the engine.
- **Insertion:** with a fake platform, prove that every path inserts zero or one time, and that the clipboard returns.
- **Text:** conjuncts such as ক্ষ, স্ত্র, র্য; vowel signs; joiners; mixed Bangla and English; emoji; word at a click position; selection; edit times.
- **Import:** every format in section 9, plus empty, cut off, wrong ending and no audio track.
- **Data:** migrations, two starts at once, full disk, read-only folder, user name with Bangla letters or spaces, damaged model, crash during recording.
- **UI without a screen:** every page in both languages and themes; no text cut off at 760 x 520; keyboard order; names for screen readers.
- **Real programs, as far as runners allow [test]:** Linux with Xvfb and a simple text window: paste and key. Windows: a test window with an edit field. macOS: start, screenshot, command line; permissions cannot be granted there.
- **Speed:** print for each system how long the final pass takes for 60 s of sound, and the memory used. Write real numbers in `docs/DESKTOP_TESTING.md`. Targets on a normal laptop: overlay visible within 100 ms after the key, final text within 2 s for 10 s of speech, idle 0% processor.
- **One hour:** run a one-hour recording made by repeating clips through the full job, and check memory stays steady.

---

## 16. What only a person can test

Write `docs/DESKTOP_OWNER_TESTS.md` in simple Bangla, as a tick list with the exact file to download. One part for each system. The owner has no Mac, so the macOS part is for volunteers: put it in an issue form called "I tried it on a Mac". At least:

- [ ] Download, open past the warning, first start, first sentence
- [ ] Notepad, Word, Chrome, WhatsApp, VS Code and a terminal: text comes once, at the cursor
- [ ] The cursor stays in the other app when the slate's buttons are clicked
- [ ] Undo, Esc, short press and long press
- [ ] Copied picture is still on the clipboard afterwards
- [ ] Password box: nothing is written
- [ ] A real call with and without headphones: both sides in the right order
- [ ] Headphones pulled out during a recording
- [ ] Two screens with different scaling
- [ ] WhatsApp voice note and a phone video
- [ ] Linux: GNOME and KDE, both on Wayland
- [ ] macOS (volunteer): build with the README, first start, permissions, voice typing, computer sound

State clearly which systems nobody has tried on a real computer. Until someone has, call that system "Beta" in the release notes and README. macOS starts as "Beta, not tried on a real Mac".

---

## 17. Build order

Commit and push after every checkpoint. A checkpoint passes when its GitHub run is green.

1. **Folder, branch, skeleton.** Section 0, workspace, `brand.toml`, logo generator, `desktop.yml`.
   *Checkpoint:* an empty window opens in CI on three systems; Android checks still green.

2. **Hard things first.** A tiny test program that shows: Bangla text from our fonts with correct conjuncts; the line joined with the letters; a transparent window on top that does not take focus; a click on it that leaves focus elsewhere; 30 pictures a second at low cost; and `shuno-core` giving text from a file in the same program.
   *Checkpoint:* screenshots from all three systems in `docs/desktop-gate/`. If Slint shows Bangla wrongly on any system, switch to iced 0.14 **now**. If only the overlay fails, keep Slint for the picture (software renderer into memory) and show it in a small native window made in `platform/`. Record the choice.

3. **Engine and command line.** Bundled models, unpacking, `transcribe`, `doctor`.
   *Checkpoint:* the single file turns three test clips into text on a clean runner of every system, without network.

4. **Look.** Colours, line pieces, icons, tray, all pages with test data that exists only in tests.
   *Checkpoint:* screenshots match the design in light, dark, Bangla and English. Compare each one yourself and fix differences.

5. **Data and Notes.** Database, H1 to H4, queue, import by dropping, languages, my words, settings.
   *Checkpoint:* drop a file, get a saved transcript, find it after a restart.

6. **Transcript.** Layout, playback, click on a word, edit, names, bookmarks, export.
   *Checkpoint:* tests of section 15; a 3-hour transcript scrolls without visible delay; DOCX opens in LibreOffice in CI and its picture shows correct Bangla.

7. **Recording.** Microphone, computer sound, one clock, recovery, R1 to R3, P2, two sides, echo.
   *Checkpoint:* generated two-track sound gives the right sides in the right order; killing the program during a recording loses at most 5 s.

8. **Voice typing on Windows.** Then the same on **macOS**, then **Linux X11**, then **Wayland**.
   *Checkpoint for each:* state and insertion tests pass, and the real-program test where the runner allows it.

9. **First start, permissions, install, start with computer, one copy, sleep and wake.**
   *Checkpoint:* clean runner, no network, first start to finished text. Refusing every permission leaves a usable app.

10. **Quality.** Keyboard, screen reader names, less motion, small window, 300% scaling, speed, one-hour run.
    *Checkpoint:* `docs/DESKTOP_TESTING.md` has real numbers.

11. **Release.** Credits, README, `CHANGE_LOGO.md`, owner tests, release workflow.
    *Checkpoint:* tag `desktop-v0.1.0-beta.1` gives a draft release with all files of section 3. Pull request merged with all checks green.

At the end tell the owner, in simple Bangla: where the files are, what to test first, what is not tested, and that macOS is source only.

---

## 18. Final acceptance list

- [ ] One file each for Windows and Linux, and nothing else to install
- [ ] On a clean Mac runner the README commands alone make a working `Shuno.app`; no macOS file is published
- [ ] Works with the network turned off from the first start
- [ ] Same Smart rules and quality as the phone
- [ ] Voice typing never writes twice, never in a password box, never in the wrong app
- [ ] The focus never leaves the user's app
- [ ] Both sides of a call are written and named correctly when headphones are used
- [ ] No sound lost after a crash, sleep or unplugged device, beyond 5 s
- [ ] All 24 designs exist in the app, in Bangla, English, light and dark
- [ ] Changing three SVG files and `brand.toml` changes the logo everywhere on the desktop
- [ ] README build commands work on a clean computer of each system
- [ ] No network use except the three cases in section 1
- [ ] Android checks still green, and nothing in `android/` changed
- [ ] No `TODO`, fake data or dead buttons
- [ ] Untested things are listed honestly

---

## 19. Known risks

| Risk | What to do |
|---|---|
| Slint overlay takes focus on macOS | Step 2 finds it early; native window fallback |
| Wayland gives no cursor position and limits typing | Bottom centre and copy; explain in the README |
| The portals behave differently on each desktop | `shuno toggle` always works |
| Opening warning on Windows | Clear README, SHA-256, later free signing |
| Nobody has tried macOS on a real computer | CI build and tests, "Beta" label, issue form for volunteers |
| Antivirus distrusts a large unsigned program with keyboard functions | No packer such as UPX, no keyboard hook, public build on GitHub |
| Echo without headphones | Hint before recording; careful echo rule |
| Long recordings need much memory if loaded at once | Measure in step 10. If needed, add a file reader that works in pieces to `shuno-core`, without changing the phone's results |
| Switching Bangla and English inside one sentence | Same limit as the phone; say it in the README |
| macOS runner names change | `macos-15` names end in November 2027. Use `macos-26` |
| Android work changes `shuno-core` | Merge `main` before each checkpoint; add only |

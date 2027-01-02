//! Shuno Desktop — Offline voice-to-text for Windows, Linux, and macOS.

#![allow(dead_code)]
#![cfg_attr(
    all(target_os = "windows", not(debug_assertions)),
    windows_subsystem = "windows"
)]

mod audio;
mod brand;
mod cli;
mod data;
mod dictation;
mod engine;
mod i18n;
mod platform;
mod text;

use std::collections::HashMap;
use std::path::PathBuf;
use std::rc::Rc;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use clap::Parser;
use slint::{ComponentHandle, ModelRc, PhysicalPosition, SharedString, Timer, TimerMode, VecModel};

use crate::audio::capture::{
    ActiveRecorder, MicLevelMonitor, clear_recoverable_recordings, default_microphone_name,
    find_recoverable_recordings, list_microphones,
};
use crate::audio::flac_store::encode_wav_to_flac;
use crate::audio::import::decode_to_wav_16k;
use crate::audio::mixer::{Utterance, merge_two_sides};
use crate::audio::playback::AudioPlayer;
use crate::cli::{Cli, run_cli};
use crate::data::db::{Database, StoredParagraph, StoredWord, now_unix_secs};
use crate::data::languages::{
    default_languages, download_and_install_model, ensure_core_models, ensure_models_for_mode,
    models_ready_for_mode, remove_installed_model,
};
use crate::data::models::ensure_bundled_models;
use crate::data::settings::{AppSettings, InsertPreference, ThemeMode};
use crate::data::single_instance::{IpcCommand, start_listener, try_send_to_running};
use crate::data::updates::check_for_updates;
use crate::data::{audio_dir, db_path, models_dir, settings_path, work_dir};
use crate::dictation::{DictationEvent, DictationMachine, DictationState, should_use_fast_path};
use crate::engine::DesktopEngine;
use crate::i18n::{UiLang, localize_digits};
use crate::platform::{HotkeyGuard, HotkeySignal, InsertResult, Permission, Platform, create_platform};
use crate::text::docx::{build_docx, sanitize_filename};
use crate::text::layout::preserve_word_times;
use crate::text::wave::{rms_to_level, smooth_level};

slint::include_modules!();

const WAVE_BARS: usize = 24;

struct RecordingSession {
    recorder: ActiveRecorder,
    title: String,
    source_mode: String,
    live_stop: Arc<AtomicBool>,
    live_draft: Arc<Mutex<String>>,
}

struct DictationSession {
    recorder: ActiveRecorder,
    live_stop: Arc<AtomicBool>,
    live_draft: Arc<Mutex<String>>,
    started_at: Instant,
    last_voice_at: Instant,
}

fn main() -> std::process::ExitCode {
    // On Linux, prefer X11 (also via XWayland) when DISPLAY is set unless SHUNO_WAYLAND=1.
    #[cfg(target_os = "linux")]
    {
        if std::env::var("SHUNO_WAYLAND").ok().as_deref() != Some("1")
            && std::env::var("DISPLAY").is_ok()
        {
            // SAFETY: called at process start before any threads are spawned.
            unsafe {
                std::env::set_var("WINIT_UNIX_BACKEND", "x11");
            }
        }
    }

    tracing_subscriber::fmt()
        .with_env_filter(
            tracing_subscriber::EnvFilter::try_from_default_env()
                .unwrap_or_else(|_| tracing_subscriber::EnvFilter::new("warn")),
        )
        .init();

    let cli = Cli::parse();
    if let Some(code) = run_cli(cli) {
        return code;
    }

    // Single-instance check for GUI mode.
    if try_send_to_running(&IpcCommand::ShowWindow) {
        return std::process::ExitCode::SUCCESS;
    }

    if let Err(e) = run_gui() {
        eprintln!("Shuno UI error: {e}");
        return std::process::ExitCode::FAILURE;
    }
    std::process::ExitCode::SUCCESS
}

fn run_gui() -> Result<(), String> {
    let mdir = models_dir();
    let _ = ensure_bundled_models(&mdir);

    let settings = Arc::new(Mutex::new(AppSettings::load(&settings_path())));
    let db = Arc::new(Mutex::new(Database::open(&db_path())?));
    let engine = Arc::new(
        DesktopEngine::new(&mdir).map_err(|e| format!("engine init failed: {e}"))?,
    );
    let platform: Arc<Box<dyn Platform>> = Arc::new(create_platform());

    sync_engine_preferences(&db, &engine);

    if let Ok(db_g) = db.lock() {
        let _ = db_g.purge_expired_deleted();
    }

    let ui = MainWindow::new().map_err(|e| format!("create MainWindow: {e}"))?;
    let overlay_win = OverlayWindow::new().ok();

    let active_rec: Arc<Mutex<Option<RecordingSession>>> = Arc::new(Mutex::new(None));
    let active_dict: Arc<Mutex<Option<DictationSession>>> = Arc::new(Mutex::new(None));
    let mic_monitor: Arc<Mutex<Option<MicLevelMonitor>>> = Arc::new(Mutex::new(None));
    let dict_machine: Arc<Mutex<DictationMachine>> = Arc::new(Mutex::new(DictationMachine::new(
        settings.lock().unwrap().trigger_mode,
    )));
    let audio_player: Arc<Mutex<Option<AudioPlayer>>> = Arc::new(Mutex::new(None));
    let hotkey_guard: Arc<Mutex<Option<HotkeyGuard>>> = Arc::new(Mutex::new(None));
    let model_setup_busy = Arc::new(AtomicBool::new(false));
    let downloading_langs: Arc<Mutex<HashMap<String, i32>>> = Arc::new(Mutex::new(HashMap::new()));
    let overlay_hide_deadline: Arc<Mutex<Option<Instant>>> = Arc::new(Mutex::new(None));

    // Apply initial settings and populate available microphones.
    {
        let s = settings.lock().unwrap();
        let is_bn = s.ui_lang != "en";
        ui.set_is_bangla(is_bn);
        ui.set_dark_mode(s.theme == ThemeMode::Dark);
        ui.set_speech_mode(SharedString::from(s.speech_mode.as_str()));
        ui.set_audio_source_mode(SharedString::from(s.audio_source_mode.as_str()));
        ui.set_hotkey_setting(SharedString::from(s.hotkey.as_str()));
        ui.set_hotkey_label(SharedString::from(s.hotkey.replace('+', " ")));
        ui.set_silence_stop_secs(s.silence_stop_secs as i32);
        ui.set_keep_dictated(s.keep_dictated);
        ui.set_keep_audio(s.keep_audio);
        ui.set_autostart(s.autostart);
        ui.set_app_version(SharedString::from(env!("CARGO_PKG_VERSION")));
        ui.set_models_ready(models_ready_for_mode(&mdir, &s.speech_mode));
        ui.set_recording_timer(SharedString::from(format_mmss(
            if is_bn { UiLang::Bn } else { UiLang::En },
            0,
        )));

        if let Some(ref ow) = overlay_win {
            ow.set_is_bangla(is_bn);
        }

        if !s.onboarding_done {
            ui.set_active_tab(SharedString::from("onboarding"));
        }
    }

    refresh_microphones_ui(&ui, &settings);

    // Automatically remove tiny leftover WAV files (< 1 s); only notify for real unfinished recordings.
    let recoverable = find_recoverable_recordings(&work_dir());
    if !recoverable.is_empty() {
        let is_bn = ui.get_is_bangla();
        set_banner(
            &ui,
            if is_bn {
                "আগের অসম্পূর্ণ রেকর্ড work ফোল্ডারে আছে (× চাপলে পরিষ্কার হবে)।"
            } else {
                "Unfinished recording found in work folder (click × to clear)."
            },
            false,
        );
    }

    // Populate initial UI models.
    refresh_transcripts(&ui, &db, "");
    refresh_languages(&ui, &mdir, "", &downloading_langs);
    refresh_my_words(&ui, &db);
    refresh_replacements(&ui, &db);

    // Helper closure for global voice typing (hotkey, Notes card, CLI toggle).
    let overlay_weak_for_dict = overlay_win.as_ref().map(|w| w.as_weak());

    let trigger_dictation_toggle = {
        let ui_w = ui.as_weak();
        let ov_w = overlay_weak_for_dict.clone();
        let active_dict = Arc::clone(&active_dict);
        let mic_monitor = Arc::clone(&mic_monitor);
        let dict_machine = Arc::clone(&dict_machine);
        let engine = Arc::clone(&engine);
        let db = Arc::clone(&db);
        let settings = Arc::clone(&settings);
        let platform = Arc::clone(&platform);
        let mdir_c = mdir.clone();
        let hide_dl = Arc::clone(&overlay_hide_deadline);
        let setup_busy = Arc::clone(&model_setup_busy);
        let dl_langs = Arc::clone(&downloading_langs);

        Arc::new(move |signal: Option<HotkeySignal>| {
            let now = Instant::now();
            let focus = platform.focus_info();
            let action = {
                let mut m = dict_machine.lock().unwrap();
                match signal {
                    Some(HotkeySignal::Down) => {
                        let was_listening = matches!(m.state, DictationState::Listening { .. });
                        m.handle(DictationEvent::HotkeyDown, now, Some(focus.clone()));
                        if was_listening { "finish" } else { "start" }
                    }
                    Some(HotkeySignal::Up) => {
                        let was_listening = matches!(m.state, DictationState::Listening { .. });
                        m.handle(DictationEvent::HotkeyUp, now, Some(focus.clone()));
                        if was_listening && m.state == DictationState::Writing {
                            "finish"
                        } else {
                            "noop"
                        }
                    }
                    None => {
                        if matches!(m.state, DictationState::Listening { .. }) {
                            m.state = DictationState::Writing;
                            m.state_entered_at = now;
                            "finish"
                        } else {
                            m.state = DictationState::Listening {
                                latched_press_mode: true,
                            };
                            m.pressed_at = Some(now);
                            m.state_entered_at = now;
                            m.captured_focus = Some(focus.clone());
                            m.live_draft.clear();
                            m.undo_available = false;
                            m.inserted_this_session = false;
                            "start"
                        }
                    }
                }
            };

            match action {
                "start" => {
                    let (speech_mode, is_bn, preferred_mic) = {
                        let s = settings.lock().unwrap();
                        (
                            s.speech_mode.clone(),
                            s.ui_lang != "en",
                            s.selected_mic.clone(),
                        )
                    };
                    if !models_ready_for_mode(&mdir_c, &speech_mode) {
                        dict_machine.lock().unwrap().state = DictationState::Resting;
                        spawn_model_setup(
                            ui_w.clone(),
                            mdir_c.clone(),
                            speech_mode,
                            is_bn,
                            Arc::clone(&engine),
                            Arc::clone(&setup_busy),
                            Arc::clone(&dl_langs),
                        );
                        let ui_c = ui_w.clone();
                        let _ = slint::invoke_from_event_loop(move || {
                            if let Some(w) = ui_c.upgrade() {
                                let _ = w.show();
                                let msg = if w.get_is_bangla() {
                                    "প্রথম ব্যবহারের জন্য অফলাইন মডেল নামানো হচ্ছে..."
                                } else {
                                    "Downloading offline speech model for first use..."
                                };
                                set_banner(&w, msg, false);
                            }
                        });
                        return;
                    }

                    // Release preview mic monitor while dictating.
                    *mic_monitor.lock().unwrap() = None;

                    let caret = platform.caret_rect();
                    let screen = platform.primary_screen_size();
                    let plat_c = Arc::clone(&platform);
                    let ov_c = ov_w.clone();
                    *hide_dl.lock().unwrap() = None;

                    let _ = slint::invoke_from_event_loop(move || {
                        if let Some(ref ov_weak) = ov_c
                            && let Some(ow) = ov_weak.upgrade()
                        {
                            ow.set_is_bangla(is_bn);
                            ow.set_state_kind(SharedString::from("listening"));
                            ow.set_draft_text(SharedString::from(""));
                            ow.set_banner_text(SharedString::from(""));
                            ow.set_timer_label(SharedString::from(format_mmss(
                                if is_bn { UiLang::Bn } else { UiLang::En },
                                0,
                            )));
                            let (ox, oy) = compute_slate_position(caret, screen, 480, 82);
                            ow.window().set_position(PhysicalPosition::new(ox, oy));
                            let _ = ow.show();
                            plat_c.prepare_overlay_by_title("Shuno Slate");
                        }
                    });

                    let wav_path = work_dir().join(format!("dict_{}.wav", now_unix_secs()));
                    let (live_tx, live_rx) = std::sync::mpsc::sync_channel::<Vec<i16>>(32);
                    let live_stop = Arc::new(AtomicBool::new(false));
                    let live_draft = Arc::new(Mutex::new(String::new()));
                    let pref_opt = (!preferred_mic.is_empty()).then_some(preferred_mic.as_str());

                    match ActiveRecorder::start_configured(
                        Some(wav_path),
                        pref_opt,
                        None,
                        Some(live_tx),
                    ) {
                        Ok(recorder) => {
                            let phrases = db
                                .lock()
                                .ok()
                                .and_then(|g| g.list_my_words().ok())
                                .unwrap_or_default();
                            spawn_live_worker(
                                Arc::clone(&engine),
                                speech_mode,
                                phrases,
                                live_rx,
                                Arc::clone(&live_stop),
                                Arc::clone(&live_draft),
                                None,
                                ov_w.clone(),
                            );
                            *active_dict.lock().unwrap() = Some(DictationSession {
                                recorder,
                                live_stop,
                                live_draft,
                                started_at: Instant::now(),
                                last_voice_at: Instant::now(),
                            });
                        }
                        Err(e) => {
                            dict_machine.lock().unwrap().state = DictationState::Problem;
                            *hide_dl.lock().unwrap() =
                                Some(Instant::now() + Duration::from_secs(3));
                            let ov_c2 = ov_w.clone();
                            let _ = slint::invoke_from_event_loop(move || {
                                if let Some(ref ov_weak) = ov_c2
                                    && let Some(ow) = ov_weak.upgrade()
                                {
                                    ow.set_state_kind(SharedString::from("problem"));
                                    ow.set_banner_text(SharedString::from(e));
                                }
                            });
                        }
                    }
                }
                "finish" => {
                    finish_dictation_session(
                        Arc::clone(&active_dict),
                        Arc::clone(&dict_machine),
                        Arc::clone(&engine),
                        Arc::clone(&db),
                        Arc::clone(&settings),
                        Arc::clone(&platform),
                        ui_w.clone(),
                        ov_w.clone(),
                        Arc::clone(&hide_dl),
                    );
                }
                _ => {}
            }
        })
    };

    // Wire Overlay Slate callbacks (Stop, Cancel, Undo)
    if let Some(ref ow) = overlay_win {
        {
            let toggle_cb = Arc::clone(&trigger_dictation_toggle);
            ow.on_stop_clicked(move || {
                toggle_cb(None);
            });
        }
        {
            let active_dict = Arc::clone(&active_dict);
            let dict_machine = Arc::clone(&dict_machine);
            let ov_w = overlay_weak_for_dict.clone();
            let hide_dl = Arc::clone(&overlay_hide_deadline);
            ow.on_cancel_clicked(move || {
                if let Some(sess) = active_dict.lock().unwrap().take() {
                    sess.live_stop.store(true, Ordering::Relaxed);
                    let wav = sess.recorder.stop();
                    let _ = std::fs::remove_file(wav);
                }
                dict_machine.lock().unwrap().state = DictationState::Resting;
                *hide_dl.lock().unwrap() = None;
                if let Some(ref ov_weak) = ov_w
                    && let Some(ow) = ov_weak.upgrade()
                {
                    let _ = ow.hide();
                }
            });
        }
        {
            let dict_machine = Arc::clone(&dict_machine);
            let platform = Arc::clone(&platform);
            let ov_w = overlay_weak_for_dict.clone();
            let hide_dl = Arc::clone(&overlay_hide_deadline);
            ow.on_undo_clicked(move || {
                let _ = dict_machine
                    .lock()
                    .unwrap()
                    .trigger_undo(platform.as_ref().as_ref());
                *hide_dl.lock().unwrap() = None;
                if let Some(ref ov_weak) = ov_w
                    && let Some(ow) = ov_weak.upgrade()
                {
                    let _ = ow.hide();
                }
            });
        }
    }

    // Register initial global hotkey (Windows RegisterHotKey)
    {
        let initial_hotkey = settings.lock().unwrap().hotkey.clone();
        let cb = Arc::clone(&trigger_dictation_toggle);
        match platform.register_global_hotkey(
            &initial_hotkey,
            Box::new(move |sig| {
                cb(Some(sig));
            }),
        ) {
            Ok(guard) => {
                *hotkey_guard.lock().unwrap() = Some(guard);
            }
            Err(e) => {
                ui.set_hotkey_status(SharedString::from(e));
            }
        }
    }

    // Start single-instance IPC listener.
    {
        let ui_weak_ipc = ui.as_weak();
        let toggle_cb = Arc::clone(&trigger_dictation_toggle);
        let _ = start_listener(move |cmd| {
            let weak = ui_weak_ipc.clone();
            let toggle = Arc::clone(&toggle_cb);
            let _ = slint::invoke_from_event_loop(move || {
                if let Some(w) = weak.upgrade() {
                    match cmd {
                        IpcCommand::ShowWindow => {
                            let _ = w.show();
                        }
                        IpcCommand::ToggleDictation | IpcCommand::StartDictation => {
                            toggle(None);
                        }
                        IpcCommand::StopDictation | IpcCommand::CancelDictation => {
                            if w.get_recording_active() {
                                w.invoke_stop_recording();
                            } else {
                                toggle(None);
                            }
                        }
                        IpcCommand::OpenFiles(_) => {
                            let _ = w.show();
                        }
                    }
                }
            });
        });
    }

    // ==================== 20 FPS LIVE UI TIMER ====================
    // Drives: recording clock + waveform, live mic test meter, playback scrubber, dictation timer.
    let ui_timer = Timer::default();
    {
        let ui_w = ui.as_weak();
        let ov_w = overlay_weak_for_dict.clone();
        let active_rec = Arc::clone(&active_rec);
        let active_dict = Arc::clone(&active_dict);
        let mic_monitor = Arc::clone(&mic_monitor);
        let dict_machine = Arc::clone(&dict_machine);
        let audio_player = Arc::clone(&audio_player);
        let engine = Arc::clone(&engine);
        let db = Arc::clone(&db);
        let settings = Arc::clone(&settings);
        let platform = Arc::clone(&platform);
        let hide_dl = Arc::clone(&overlay_hide_deadline);

        let mut mic_bars = vec![0.06f32; WAVE_BARS];
        let mut comp_bars = vec![0.0f32; WAVE_BARS];
        let mut smooth_mic = 0.0f32;
        let mut smooth_comp = 0.0f32;
        let mut smooth_preview = 0.0f32;
        let mut tick_count: u64 = 0;

        ui_timer.start(TimerMode::Repeated, Duration::from_millis(50), move || {
            tick_count = tick_count.wrapping_add(1);

            // 1. Live recording timer & waveform
            if let Ok(rec_g) = active_rec.lock()
                && let Some(ref sess) = *rec_g
                && let Some(w) = ui_w.upgrade()
            {
                let lang = if w.get_is_bangla() {
                    UiLang::Bn
                } else {
                    UiLang::En
                };
                let elapsed = sess.recorder.elapsed_ms();
                w.set_recording_timer(SharedString::from(format_mmss(lang, elapsed)));

                let raw_mic = rms_to_level(sess.recorder.current_rms());
                let raw_comp = rms_to_level(sess.recorder.computer_rms());
                smooth_mic = smooth_level(smooth_mic, raw_mic, 50.0);
                smooth_comp = smooth_level(smooth_comp, raw_comp, 50.0);

                if !sess.recorder.is_paused() {
                    let primary = if sess.source_mode == "computer" {
                        smooth_comp
                    } else {
                        smooth_mic
                    };
                    mic_bars.remove(0);
                    mic_bars.push(primary.max(0.06));
                    comp_bars.remove(0);
                    comp_bars.push(smooth_comp);
                }
                w.set_wave_mic_levels(ModelRc::from(Rc::new(VecModel::from(mic_bars.clone()))));
                w.set_wave_comp_levels(ModelRc::from(Rc::new(VecModel::from(comp_bars.clone()))));
            } else if let Ok(mon_g) = mic_monitor.lock()
                && let Some(ref mon) = *mon_g
                && let Some(w) = ui_w.upgrade()
            {
                // Live mic test meter while on Record / Settings page
                let raw = rms_to_level(mon.current_rms());
                smooth_preview = smooth_level(smooth_preview, raw, 50.0);
                w.set_mic_test_level((smooth_preview * 100.0).round() as i32);
            }

            // 2. Audio playback progress in transcript view
            if tick_count.is_multiple_of(3)
                && let Ok(pl_g) = audio_player.lock()
                && let Some(ref player) = *pl_g
                && let Some(w) = ui_w.upgrade()
            {
                let playing = player.is_playing();
                let pos = player.position_ms();
                let dur = player.duration_ms().max(1);
                let lang = if w.get_is_bangla() {
                    UiLang::Bn
                } else {
                    UiLang::En
                };
                w.set_playback_playing(playing);
                w.set_playback_pos_label(SharedString::from(format_mmss(lang, pos)));
                w.set_playback_dur_label(SharedString::from(format_mmss(lang, dur)));
                w.set_playback_percent(((pos as u64 * 100) / dur as u64).min(100) as i32);
            }

            // 3. Dictation overlay timer + silence auto-stop
            let mut should_auto_stop = false;
            if let Ok(mut dict_g) = active_dict.lock()
                && let Some(ref mut sess) = *dict_g
            {
                let rms = sess.recorder.current_rms();
                if rms > 0.015 {
                    sess.last_voice_at = Instant::now();
                }
                let silence_secs = settings.lock().unwrap().silence_stop_secs;
                let latched = matches!(
                    dict_machine.lock().unwrap().state,
                    DictationState::Listening {
                        latched_press_mode: true
                    }
                );
                if latched
                    && silence_secs > 0
                    && sess.started_at.elapsed() >= Duration::from_secs(2)
                    && sess.last_voice_at.elapsed() >= Duration::from_secs(silence_secs as u64)
                {
                    should_auto_stop = true;
                }
                if tick_count.is_multiple_of(4)
                    && let Some(ref ov_weak) = ov_w
                    && let Some(ow) = ov_weak.upgrade()
                {
                    let lang = if ow.get_is_bangla() {
                        UiLang::Bn
                    } else {
                        UiLang::En
                    };
                    ow.set_timer_label(SharedString::from(format_mmss(
                        lang,
                        sess.recorder.elapsed_ms(),
                    )));
                }
            }
            if should_auto_stop {
                dict_machine.lock().unwrap().state = DictationState::Writing;
                finish_dictation_session(
                    Arc::clone(&active_dict),
                    Arc::clone(&dict_machine),
                    Arc::clone(&engine),
                    Arc::clone(&db),
                    Arc::clone(&settings),
                    Arc::clone(&platform),
                    ui_w.clone(),
                    ov_w.clone(),
                    Arc::clone(&hide_dl),
                );
            }

            // 4. Auto-hide Done / Problem overlay slate after deadline
            let hide_now = hide_dl
                .lock()
                .unwrap()
                .map(|d| Instant::now() >= d)
                .unwrap_or(false);
            if hide_now {
                *hide_dl.lock().unwrap() = None;
                dict_machine.lock().unwrap().state = DictationState::Resting;
                if let Some(ref ov_weak) = ov_w
                    && let Some(ow) = ov_weak.upgrade()
                {
                    let _ = ow.hide();
                }
            }
        });
    }

    // ==================== WIRE UI CALLBACKS ====================

    {
        let ui_w = ui.as_weak();
        ui.on_dismiss_banner(move || {
            clear_recoverable_recordings(&work_dir());
            if let Some(w) = ui_w.upgrade() {
                w.set_status_banner(SharedString::from(""));
                w.set_status_is_error(false);
            }
        });
    }

    {
        let audio_player = Arc::clone(&audio_player);
        let mic_monitor = Arc::clone(&mic_monitor);
        let active_rec = Arc::clone(&active_rec);
        let settings = Arc::clone(&settings);
        let ui_w = ui.as_weak();
        ui.on_switch_tab(move |tab| {
            if tab != "transcript" {
                *audio_player.lock().unwrap() = None;
            }
            if let Some(w) = ui_w.upgrade() {
                w.set_capturing_hotkey(false);
                let wants_preview = (tab == "record" || tab == "settings")
                    && active_rec.lock().unwrap().is_none();
                if wants_preview {
                    refresh_microphones_ui(&w, &settings);
                    restart_mic_monitor(&mic_monitor, &settings);
                } else {
                    *mic_monitor.lock().unwrap() = None;
                    w.set_mic_test_level(0);
                }
            }
        });
    }

    {
        let settings = Arc::clone(&settings);
        let mic_monitor = Arc::clone(&mic_monitor);
        let ui_w = ui.as_weak();
        ui.on_refresh_mics(move || {
            if let Some(w) = ui_w.upgrade() {
                refresh_microphones_ui(&w, &settings);
                restart_mic_monitor(&mic_monitor, &settings);
            }
        });
    }

    {
        let settings = Arc::clone(&settings);
        let mic_monitor = Arc::clone(&mic_monitor);
        let ui_w = ui.as_weak();
        ui.on_select_mic(move |name| {
            {
                let mut s = settings.lock().unwrap();
                s.selected_mic = name.to_string();
                let _ = s.save(&settings_path());
            }
            if let Some(w) = ui_w.upgrade() {
                w.set_active_mic_name(name);
                w.set_mic_available(true);
                w.set_mic_test_level(0);
            }
            restart_mic_monitor(&mic_monitor, &settings);
        });
    }

    {
        let settings = Arc::clone(&settings);
        ui.on_set_audio_source_mode(move |mode| {
            let mut s = settings.lock().unwrap();
            s.audio_source_mode = mode.to_string();
            let _ = s.save(&settings_path());
        });
    }

    {
        let settings = Arc::clone(&settings);
        let ui_w = ui.as_weak();
        let ov_w = overlay_weak_for_dict.clone();
        let mdir_c = mdir.clone();
        let db_c = Arc::clone(&db);
        let dl_langs = Arc::clone(&downloading_langs);
        ui.on_set_ui_lang(move |lang| {
            let mut s = settings.lock().unwrap();
            s.ui_lang = lang.to_string();
            let _ = s.save(&settings_path());
            let is_bn = lang != "en";
            if let Some(ref ov_weak) = ov_w
                && let Some(ow) = ov_weak.upgrade()
            {
                ow.set_is_bangla(is_bn);
            }
            if let Some(w) = ui_w.upgrade() {
                w.set_is_bangla(is_bn);
                let lq = w.get_lang_search_query().to_string();
                refresh_languages(&w, &mdir_c, &lq, &dl_langs);
                let sq = w.get_search_query().to_string();
                refresh_transcripts(&w, &db_c, &sq);
            }
        });
    }

    {
        let settings = Arc::clone(&settings);
        let ui_w = ui.as_weak();
        let mdir_c = mdir.clone();
        ui.on_set_speech_mode(move |mode| {
            {
                let mut s = settings.lock().unwrap();
                s.speech_mode = mode.to_string();
                let _ = s.save(&settings_path());
            }
            if let Some(w) = ui_w.upgrade() {
                w.set_models_ready(models_ready_for_mode(&mdir_c, mode.as_str()));
            }
        });
    }

    {
        let settings = Arc::clone(&settings);
        ui.on_set_theme_dark(move |dark| {
            let mut s = settings.lock().unwrap();
            s.theme = if dark {
                ThemeMode::Dark
            } else {
                ThemeMode::Light
            };
            let _ = s.save(&settings_path());
        });
    }

    // Finish onboarding -> save language choice, enter Notes, & auto-download first-use models!
    {
        let settings = Arc::clone(&settings);
        let ui_w = ui.as_weak();
        let mdir_c = mdir.clone();
        let engine = Arc::clone(&engine);
        let setup_busy = Arc::clone(&model_setup_busy);
        let dl_langs = Arc::clone(&downloading_langs);
        ui.on_finish_onboarding(move || {
            let speech_mode = {
                let mut s = settings.lock().unwrap();
                s.onboarding_done = true;
                let _ = s.save(&settings_path());
                s.speech_mode.clone()
            };
            if let Some(w) = ui_w.upgrade() {
                w.set_active_tab(SharedString::from("notes"));
                let ready = models_ready_for_mode(&mdir_c, &speech_mode);
                w.set_models_ready(ready);
                if !ready {
                    let is_bn = w.get_is_bangla();
                    spawn_model_setup(
                        ui_w.clone(),
                        mdir_c.clone(),
                        speech_mode,
                        is_bn,
                        Arc::clone(&engine),
                        Arc::clone(&setup_busy),
                        Arc::clone(&dl_langs),
                    );
                }
            }
        });
    }

    {
        let settings = Arc::clone(&settings);
        let ui_w = ui.as_weak();
        let mdir_c = mdir.clone();
        let engine = Arc::clone(&engine);
        let setup_busy = Arc::clone(&model_setup_busy);
        let dl_langs = Arc::clone(&downloading_langs);
        ui.on_ensure_models_clicked(move || {
            let (speech_mode, is_bn) = {
                let s = settings.lock().unwrap();
                (s.speech_mode.clone(), s.ui_lang != "en")
            };
            spawn_model_setup(
                ui_w.clone(),
                mdir_c.clone(),
                speech_mode,
                is_bn,
                Arc::clone(&engine),
                Arc::clone(&setup_busy),
                Arc::clone(&dl_langs),
            );
        });
    }

    {
        let toggle_cb = Arc::clone(&trigger_dictation_toggle);
        ui.on_trigger_voice_typing(move || {
            toggle_cb(None);
        });
    }

    {
        let db = Arc::clone(&db);
        let ui_w = ui.as_weak();
        ui.on_search_changed(move |query| {
            if let Some(w) = ui_w.upgrade() {
                refresh_transcripts(&w, &db, query.as_str());
            }
        });
    }

    {
        let mdir_c = mdir.clone();
        let dl_langs = Arc::clone(&downloading_langs);
        let ui_w = ui.as_weak();
        ui.on_lang_search_changed(move |query| {
            if let Some(w) = ui_w.upgrade() {
                refresh_languages(&w, &mdir_c, query.as_str(), &dl_langs);
            }
        });
    }

    // Open / Delete / Rename / Edit Transcript & Playback
    {
        let db = Arc::clone(&db);
        let audio_player = Arc::clone(&audio_player);
        let ui_w = ui.as_weak();
        ui.on_open_transcript(move |id| {
            let Some(w) = ui_w.upgrade() else { return };
            load_transcript_into_ui(&w, &db, &audio_player, id as i64);
        });
    }

    {
        let db = Arc::clone(&db);
        let audio_player = Arc::clone(&audio_player);
        let ui_w = ui.as_weak();
        ui.on_delete_transcript(move |id| {
            if id < 0 {
                return;
            }
            if let Ok(db_g) = db.lock() {
                let _ = db_g.soft_delete_transcript(id as i64);
            }
            if let Some(w) = ui_w.upgrade() {
                if w.get_open_transcript_id() == id {
                    *audio_player.lock().unwrap() = None;
                    w.set_has_audio(false);
                    w.set_open_transcript_id(-1);
                    w.set_active_tab(SharedString::from("notes"));
                }
                let q = w.get_search_query().to_string();
                refresh_transcripts(&w, &db, &q);
                set_banner(
                    &w,
                    if w.get_is_bangla() {
                        "লেখাটি মুছে ফেলা হয়েছে।"
                    } else {
                        "Note moved to trash."
                    },
                    false,
                );
            }
        });
    }

    {
        let db = Arc::clone(&db);
        let ui_w = ui.as_weak();
        ui.on_rename_transcript(move |id, new_title| {
            let trimmed = new_title.trim().to_string();
            if trimmed.is_empty() || id < 0 {
                return;
            }
            if let Ok(db_g) = db.lock() {
                let _ = db_g.rename_transcript(id as i64, &trimmed);
            }
            if let Some(w) = ui_w.upgrade() {
                w.set_open_transcript_title(SharedString::from(trimmed));
                let q = w.get_search_query().to_string();
                refresh_transcripts(&w, &db, &q);
            }
        });
    }

    {
        let db = Arc::clone(&db);
        let audio_player = Arc::clone(&audio_player);
        let ui_w = ui.as_weak();
        ui.on_save_paragraph_edit(move |para_id, new_text| {
            let Some(w) = ui_w.upgrade() else { return };
            let tx_id = w.get_open_transcript_id() as i64;
            if tx_id < 0 {
                return;
            }
            if let Ok(db_g) = db.lock()
                && let Ok(paras) = db_g.get_paragraphs(tx_id)
                && let Some(old_p) = paras.into_iter().find(|p| p.id == para_id as i64)
            {
                let updated_words = preserve_word_times(&old_p.words, new_text.as_str());
                let _ =
                    db_g.update_paragraph_text(para_id as i64, new_text.as_str(), &updated_words);
            }
            load_transcript_into_ui(&w, &db, &audio_player, tx_id);
            let q = w.get_search_query().to_string();
            refresh_transcripts(&w, &db, &q);
        });
    }

    {
        let audio_player = Arc::clone(&audio_player);
        let ui_w = ui.as_weak();
        ui.on_playback_toggle(move || {
            if let Ok(g) = audio_player.lock()
                && let Some(ref p) = *g
            {
                let next = !p.is_playing();
                p.set_playing(next);
                if let Some(w) = ui_w.upgrade() {
                    w.set_playback_playing(next);
                }
            }
        });
    }
    {
        let audio_player = Arc::clone(&audio_player);
        ui.on_playback_skip(move |delta| {
            if let Ok(g) = audio_player.lock()
                && let Some(ref p) = *g
            {
                p.skip_by_secs(delta);
            }
        });
    }
    {
        let audio_player = Arc::clone(&audio_player);
        let ui_w = ui.as_weak();
        ui.on_playback_cycle_speed(move || {
            if let Ok(g) = audio_player.lock()
                && let Some(ref p) = *g
            {
                let cur = p.speed();
                let next = if (cur - 1.0).abs() < 0.05 {
                    1.25
                } else if (cur - 1.25).abs() < 0.05 {
                    1.5
                } else if (cur - 1.5).abs() < 0.05 {
                    2.0
                } else if (cur - 2.0).abs() < 0.05 {
                    0.75
                } else {
                    1.0
                };
                p.set_speed(next);
                if let Some(w) = ui_w.upgrade() {
                    let lbl = if (next - next.round()).abs() < 0.01 {
                        format!("{}×", next.round() as i32)
                    } else {
                        format!("{next}×")
                    };
                    w.set_playback_speed_label(SharedString::from(lbl));
                }
            }
        });
    }

    // Export transcript
    {
        let db = Arc::clone(&db);
        let ui_w = ui.as_weak();
        ui.on_export_transcript(move |fmt| {
            let Some(w) = ui_w.upgrade() else { return };
            let tx_id = w.get_open_transcript_id() as i64;
            let title = w.get_open_transcript_title().to_string();
            let is_bn = w.get_is_bangla();

            let stored_paras = db
                .lock()
                .ok()
                .and_then(|g| g.get_paragraphs(tx_id).ok())
                .unwrap_or_default();

            let core_paras: Vec<shuno_core::Paragraph> = stored_paras
                .iter()
                .map(|p| shuno_core::Paragraph {
                    start_ms: p.start_ms,
                    end_ms: p.end_ms,
                    speaker: p.speaker.clone().filter(|s| !s.is_empty()),
                    text: p.text.clone(),
                })
                .collect();

            match fmt.as_str() {
                "copy" => {
                    let txt = shuno_core::export_txt(&core_paras, false, true);
                    if let Ok(mut cb) = arboard::Clipboard::new() {
                        let _ = cb.set_text(txt);
                        set_banner(
                            &w,
                            if is_bn {
                                "লেখা কপি হয়েছে।"
                            } else {
                                "Transcript copied to clipboard."
                            },
                            false,
                        );
                    }
                }
                "txt" => {
                    if let Some(path) = rfd::FileDialog::new()
                        .set_file_name(format!("{}.txt", sanitize_filename(&title)))
                        .save_file()
                    {
                        let txt = shuno_core::export_txt(&core_paras, true, true);
                        if std::fs::write(&path, txt).is_ok() {
                            set_banner(
                                &w,
                                if is_bn { "TXT ফাইল সেভ হয়েছে।" } else { "Saved TXT file." },
                                false,
                            );
                        }
                    }
                }
                "docx" => {
                    if let Some(path) = rfd::FileDialog::new()
                        .set_file_name(format!("{}.docx", sanitize_filename(&title)))
                        .save_file()
                        && let Ok(bytes) = build_docx(&title, "", &core_paras, true, true)
                        && std::fs::write(&path, bytes).is_ok()
                    {
                        set_banner(
                            &w,
                            if is_bn { "DOCX ফাইল সেভ হয়েছে।" } else { "Saved DOCX file." },
                            false,
                        );
                    }
                }
                "srt" => {
                    if let Some(path) = rfd::FileDialog::new()
                        .set_file_name(format!("{}.srt", sanitize_filename(&title)))
                        .save_file()
                    {
                        let srt = build_srt_from_stored(&stored_paras);
                        if std::fs::write(&path, srt).is_ok() {
                            set_banner(
                                &w,
                                if is_bn {
                                    "SRT সাবটাইটেল সেভ হয়েছে।"
                                } else {
                                    "Saved SRT subtitles."
                                },
                                false,
                            );
                        }
                    }
                }
                _ => {}
            }
        });
    }

    // File import callback with live progress
    {
        let db = Arc::clone(&db);
        let engine = Arc::clone(&engine);
        let settings = Arc::clone(&settings);
        let mdir_c = mdir.clone();
        let dl_langs = Arc::clone(&downloading_langs);
        let ui_w = ui.as_weak();
        ui.on_import_file_clicked(move || {
            let Some(files) = rfd::FileDialog::new()
                .add_filter("Audio/Video", crate::audio::import::SUPPORTED_EXTENSIONS)
                .pick_files()
            else {
                return;
            };
            if files.is_empty() {
                return;
            }
            let (speech_mode, keep_audio, is_bn) = {
                let s = settings.lock().unwrap();
                (s.speech_mode.clone(), s.keep_audio, s.ui_lang != "en")
            };
            let db_c = Arc::clone(&db);
            let engine_c = Arc::clone(&engine);
            let mdir_bg = mdir_c.clone();
            let dl_bg = Arc::clone(&dl_langs);
            let weak = ui_w.clone();

            std::thread::spawn(move || {
                let total_files = files.len();
                for (file_idx, file) in files.into_iter().enumerate() {
                    let filename = file
                        .file_name()
                        .and_then(|s| s.to_str())
                        .unwrap_or("Import")
                        .to_string();
                    let stem = file
                        .file_stem()
                        .and_then(|s| s.to_str())
                        .unwrap_or("Import")
                        .to_string();
                    let display_name = if total_files > 1 {
                        format!("{filename} ({}/{})", file_idx + 1, total_files)
                    } else {
                        filename
                    };

                    if !models_ready_for_mode(&mdir_bg, &speech_mode) {
                        let w_m = weak.clone();
                        let name_m = display_name.clone();
                        let res = ensure_models_for_mode(&mdir_bg, &speech_mode, |code, pct| {
                            let w2 = w_m.clone();
                            let n2 = name_m.clone();
                            let stage = model_stage_label(is_bn, code);
                            let _ = slint::invoke_from_event_loop(move || {
                                if let Some(w) = w2.upgrade() {
                                    w.set_import_active(true);
                                    w.set_import_filename(SharedString::from(n2));
                                    w.set_import_stage(SharedString::from(stage));
                                    w.set_import_percent(pct as i32);
                                }
                            });
                        });
                        if let Err(e) = res {
                            let w_err = weak.clone();
                            let _ = slint::invoke_from_event_loop(move || {
                                if let Some(w) = w_err.upgrade() {
                                    w.set_import_active(false);
                                    set_banner(&w, &e, true);
                                }
                            });
                            return;
                        }
                        engine_c.refresh_models();
                        let w_r = weak.clone();
                        let m_r = mdir_bg.clone();
                        let d_r = Arc::clone(&dl_bg);
                        let sm_r = speech_mode.clone();
                        let _ = slint::invoke_from_event_loop(move || {
                            if let Some(w) = w_r.upgrade() {
                                w.set_models_ready(models_ready_for_mode(&m_r, &sm_r));
                                let q = w.get_lang_search_query().to_string();
                                refresh_languages(&w, &m_r, &q, &d_r);
                            }
                        });
                    }

                    {
                        let w2 = weak.clone();
                        let n2 = display_name.clone();
                        let _ = slint::invoke_from_event_loop(move || {
                            if let Some(w) = w2.upgrade() {
                                w.set_import_active(true);
                                w.set_import_filename(SharedString::from(n2));
                                w.set_import_stage(SharedString::from(if is_bn {
                                    "অডিও পড়া হচ্ছে..."
                                } else {
                                    "Decoding audio..."
                                }));
                                w.set_import_percent(8);
                            }
                        });
                    }

                    let tmp_wav = work_dir().join(format!("import_{}.wav", now_unix_secs()));
                    let dur_ms = match decode_to_wav_16k(&file, &tmp_wav) {
                        Ok(d) => d,
                        Err(e) => {
                            let w_err = weak.clone();
                            let _ = slint::invoke_from_event_loop(move || {
                                if let Some(w) = w_err.upgrade() {
                                    w.set_import_active(false);
                                    set_banner(&w, &e, true);
                                }
                            });
                            continue;
                        }
                    };

                    let phrases = db_c
                        .lock()
                        .ok()
                        .and_then(|g| g.list_my_words().ok())
                        .unwrap_or_default();
                    let w_prog = weak.clone();
                    let mut last_pct: i32 = -1;
                    let words = match engine_c.transcribe_wav(
                        &tmp_wav,
                        &speech_mode,
                        phrases,
                        |p| {
                            let pct = (12.0 + p.clamp(0.0, 1.0) * 84.0).round() as i32;
                            if pct != last_pct {
                                last_pct = pct;
                                let w2 = w_prog.clone();
                                let _ = slint::invoke_from_event_loop(move || {
                                    if let Some(w) = w2.upgrade() {
                                        w.set_import_stage(SharedString::from(if is_bn {
                                            "কথা থেকে লেখা হচ্ছে..."
                                        } else {
                                            "Transcribing speech..."
                                        }));
                                        w.set_import_percent(pct);
                                    }
                                });
                            }
                        },
                    ) {
                        Ok(w) => w,
                        Err(e) => {
                            let _ = std::fs::remove_file(&tmp_wav);
                            let msg = format!("{e}");
                            let w_err = weak.clone();
                            let _ = slint::invoke_from_event_loop(move || {
                                if let Some(w) = w_err.upgrade() {
                                    w.set_import_active(false);
                                    set_banner(&w, &msg, true);
                                }
                            });
                            continue;
                        }
                    };

                    let flac_opt = if keep_audio {
                        let flac_path = audio_dir().join(format!(
                            "{}_{}.flac",
                            sanitize_filename(&stem),
                            now_unix_secs()
                        ));
                        encode_wav_to_flac(&tmp_wav, &flac_path)
                            .ok()
                            .map(|_| flac_path.to_string_lossy().into_owned())
                    } else {
                        None
                    };
                    let _ = std::fs::remove_file(&tmp_wav);

                    let paragraphs = words_to_stored_paragraphs(&words, dur_ms, "none", None);
                    if let Ok(mut db_g) = db_c.lock() {
                        let _ = db_g.save_transcript(
                            &stem,
                            dur_ms,
                            "file",
                            flac_opt.as_deref(),
                            None,
                            &paragraphs,
                        );
                    }

                    let db_ui = Arc::clone(&db_c);
                    let w_done = weak.clone();
                    let _ = slint::invoke_from_event_loop(move || {
                        if let Some(w) = w_done.upgrade() {
                            let q = w.get_search_query().to_string();
                            refresh_transcripts(&w, &db_ui, &q);
                        }
                    });
                }

                let w_end = weak.clone();
                let _ = slint::invoke_from_event_loop(move || {
                    if let Some(w) = w_end.upgrade() {
                        w.set_import_active(false);
                        set_banner(
                            &w,
                            if is_bn {
                                "ফাইল থেকে লেখা সম্পন্ন হয়েছে!"
                            } else {
                                "File transcription complete!"
                            },
                            false,
                        );
                    }
                });
            });
        });
    }

    // Start / Pause / Discard / Stop Recording callbacks (with selectable mic + 3-way audio source)
    {
        let rec_arc = Arc::clone(&active_rec);
        let mic_monitor = Arc::clone(&mic_monitor);
        let engine = Arc::clone(&engine);
        let db = Arc::clone(&db);
        let settings = Arc::clone(&settings);
        let mdir_c = mdir.clone();
        let setup_busy = Arc::clone(&model_setup_busy);
        let dl_langs = Arc::clone(&downloading_langs);
        let ui_w = ui.as_weak();

        ui.on_start_recording(move |title_arg, source_mode_arg| {
            let (speech_mode, is_bn, preferred_mic) = {
                let s = settings.lock().unwrap();
                (
                    s.speech_mode.clone(),
                    s.ui_lang != "en",
                    s.selected_mic.clone(),
                )
            };
            if !models_ready_for_mode(&mdir_c, &speech_mode) {
                spawn_model_setup(
                    ui_w.clone(),
                    mdir_c.clone(),
                    speech_mode,
                    is_bn,
                    Arc::clone(&engine),
                    Arc::clone(&setup_busy),
                    Arc::clone(&dl_langs),
                );
                if let Some(w) = ui_w.upgrade() {
                    w.set_active_tab(SharedString::from("notes"));
                    set_banner(
                        &w,
                        if is_bn {
                            "প্রথমে অফলাইন ভয়েস মডেল ডাউনলোড হচ্ছে — শেষ হলেই রেকর্ড শুরু করতে পারবে।"
                        } else {
                            "Downloading offline speech model first — once finished you can record offline."
                        },
                        false,
                    );
                }
                return;
            }

            // Pause live test meter while recording takes exclusive/active audio focus.
            *mic_monitor.lock().unwrap() = None;

            let mode = source_mode_arg.to_string();
            let ts = now_unix_secs();
            let mic_wav = if mode == "computer" {
                None
            } else {
                Some(work_dir().join(format!("rec_{ts}.wav")))
            };
            let comp_wav = if mode == "both" || mode == "computer" {
                Some(work_dir().join(format!("rec_comp_{ts}.wav")))
            } else {
                None
            };
            let pref_opt = (!preferred_mic.is_empty()).then_some(preferred_mic.as_str());

            let (live_tx, live_rx) = std::sync::mpsc::sync_channel::<Vec<i16>>(32);
            let live_stop = Arc::new(AtomicBool::new(false));
            let live_draft = Arc::new(Mutex::new(String::new()));

            match ActiveRecorder::start_configured(mic_wav, pref_opt, comp_wav, Some(live_tx)) {
                Ok(rec) => {
                    let phrases = db
                        .lock()
                        .ok()
                        .and_then(|g| g.list_my_words().ok())
                        .unwrap_or_default();
                    spawn_live_worker(
                        Arc::clone(&engine),
                        speech_mode,
                        phrases,
                        live_rx,
                        Arc::clone(&live_stop),
                        Arc::clone(&live_draft),
                        Some(ui_w.clone()),
                        None,
                    );
                    *rec_arc.lock().unwrap() = Some(RecordingSession {
                        recorder: rec,
                        title: title_arg.trim().to_string(),
                        source_mode: mode,
                        live_stop,
                        live_draft,
                    });
                    if let Some(w) = ui_w.upgrade() {
                        let lang = if w.get_is_bangla() {
                            UiLang::Bn
                        } else {
                            UiLang::En
                        };
                        w.set_recording_active(true);
                        w.set_recording_paused(false);
                        w.set_recording_finalizing(false);
                        w.set_recording_timer(SharedString::from(format_mmss(lang, 0)));
                        w.set_live_draft_text(SharedString::from(""));
                        w.set_status_banner(SharedString::from(""));
                    }
                }
                Err(e) => {
                    if let Some(w) = ui_w.upgrade() {
                        set_banner(&w, &e, true);
                    }
                    restart_mic_monitor(&mic_monitor, &settings);
                }
            }
        });
    }

    {
        let rec_arc = Arc::clone(&active_rec);
        let ui_w = ui.as_weak();
        ui.on_toggle_pause_recording(move || {
            if let Ok(mut g) = rec_arc.lock()
                && let Some(ref mut sess) = *g
            {
                let next = !sess.recorder.is_paused();
                sess.recorder.set_paused(next);
                if let Some(w) = ui_w.upgrade() {
                    w.set_recording_paused(next);
                }
            }
        });
    }

    {
        let rec_arc = Arc::clone(&active_rec);
        let mic_monitor = Arc::clone(&mic_monitor);
        let settings = Arc::clone(&settings);
        let ui_w = ui.as_weak();
        ui.on_discard_recording(move || {
            if let Some(sess) = rec_arc.lock().unwrap().take() {
                sess.live_stop.store(true, Ordering::Relaxed);
                let (mic_wav, comp_wav) = sess.recorder.stop_tracks();
                if let Some(mp) = mic_wav {
                    let _ = std::fs::remove_file(mp);
                }
                if let Some(cp) = comp_wav {
                    let _ = std::fs::remove_file(cp);
                }
            }
            if let Some(w) = ui_w.upgrade() {
                let lang = if w.get_is_bangla() {
                    UiLang::Bn
                } else {
                    UiLang::En
                };
                w.set_recording_active(false);
                w.set_recording_paused(false);
                w.set_recording_timer(SharedString::from(format_mmss(lang, 0)));
                w.set_live_draft_text(SharedString::from(""));
                w.set_wave_mic_levels(ModelRc::from(Rc::new(VecModel::from(vec![
                    0.06f32;
                    WAVE_BARS
                ]))));
            }
            restart_mic_monitor(&mic_monitor, &settings);
        });
    }

    {
        let rec_arc = Arc::clone(&active_rec);
        let mic_monitor = Arc::clone(&mic_monitor);
        let engine = Arc::clone(&engine);
        let db = Arc::clone(&db);
        let audio_player = Arc::clone(&audio_player);
        let settings = Arc::clone(&settings);
        let ui_w = ui.as_weak();

        ui.on_stop_recording(move || {
            let Some(sess) = rec_arc.lock().unwrap().take() else {
                return;
            };
            sess.live_stop.store(true, Ordering::Relaxed);
            let dur_ms = sess
                .recorder
                .recorded_duration_ms()
                .max(sess.recorder.elapsed_ms());
            let (mic_wav, comp_wav) = sess.recorder.stop_tracks();
            let custom_title = sess.title;
            let live_fallback = sess.live_draft.lock().unwrap().clone();

            let (speech_mode, keep_audio, is_bn) = {
                let s = settings.lock().unwrap();
                (s.speech_mode.clone(), s.keep_audio, s.ui_lang != "en")
            };

            if let Some(w) = ui_w.upgrade() {
                w.set_recording_active(false);
                w.set_recording_paused(false);
                w.set_recording_finalizing(true);
                w.set_recording_finalize_percent(5);
                w.set_recording_title_input(SharedString::from(""));
                w.set_wave_mic_levels(ModelRc::from(Rc::new(VecModel::from(vec![
                    0.06f32;
                    WAVE_BARS
                ]))));
            }

            let engine_c = Arc::clone(&engine);
            let db_c = Arc::clone(&db);
            let player_c = Arc::clone(&audio_player);
            let mon_c = Arc::clone(&mic_monitor);
            let set_c = Arc::clone(&settings);
            let weak = ui_w.clone();

            std::thread::spawn(move || {
                let phrases = db_c
                    .lock()
                    .ok()
                    .and_then(|g| g.list_my_words().ok())
                    .unwrap_or_default();

                let you_lbl = if is_bn { "তুমি" } else { "You" };
                let other_lbl = if is_bn { "ওপাশ" } else { "Other side" };

                let mic_words = if let Some(ref mwav) = mic_wav {
                    let w_p = weak.clone();
                    let span = if comp_wav.is_some() { 45.0 } else { 85.0 };
                    let mut last_pct = -1i32;
                    engine_c
                        .transcribe_wav(mwav, &speech_mode, phrases.clone(), |p| {
                            let pct = (5.0 + p.clamp(0.0, 1.0) * span).round() as i32;
                            if pct != last_pct {
                                last_pct = pct;
                                let w2 = w_p.clone();
                                let _ = slint::invoke_from_event_loop(move || {
                                    if let Some(w) = w2.upgrade() {
                                        w.set_recording_finalize_percent(pct);
                                    }
                                });
                            }
                        })
                        .unwrap_or_default()
                } else {
                    Vec::new()
                };

                let paragraphs = if let Some(ref cwav) = comp_wav {
                    let w_p2 = weak.clone();
                    let base = if mic_wav.is_some() { 50.0 } else { 5.0 };
                    let span = if mic_wav.is_some() { 42.0 } else { 85.0 };
                    let comp_words = engine_c
                        .transcribe_wav(cwav, &speech_mode, phrases, |p| {
                            let pct = (base + p.clamp(0.0, 1.0) * span).round() as i32;
                            let w2 = w_p2.clone();
                            let _ = slint::invoke_from_event_loop(move || {
                                if let Some(w) = w2.upgrade() {
                                    w.set_recording_finalize_percent(pct);
                                }
                            });
                        })
                        .unwrap_or_default();

                    if mic_wav.is_some() {
                        let mic_utts = words_to_utterances(&mic_words, "me", 0.16);
                        let comp_utts = words_to_utterances(&comp_words, "other", 0.16);
                        merge_two_sides(&mic_utts, &comp_utts, 0.12, you_lbl, other_lbl)
                    } else {
                        words_to_stored_paragraphs(
                            &comp_words,
                            dur_ms,
                            "other",
                            Some(other_lbl.to_string()),
                        )
                    }
                } else {
                    words_to_stored_paragraphs(&mic_words, dur_ms, "me", Some(you_lbl.to_string()))
                };

                let paragraphs = if paragraphs.is_empty() && !live_fallback.trim().is_empty() {
                    vec![StoredParagraph {
                        id: 0,
                        transcript_id: 0,
                        idx: 0,
                        start_ms: 0,
                        end_ms: dur_ms,
                        side: "me".into(),
                        speaker: Some(you_lbl.into()),
                        text: live_fallback.trim().to_string(),
                        words: vec![],
                    }]
                } else {
                    paragraphs
                };

                let title = if !custom_title.is_empty() {
                    custom_title
                } else if is_bn {
                    "নতুন রেকর্ড".to_string()
                } else {
                    "New recording".to_string()
                };

                let primary_flac = if keep_audio && !paragraphs.is_empty() {
                    mic_wav
                        .as_ref()
                        .or(comp_wav.as_ref())
                        .and_then(|src| {
                            let flac_p = audio_dir().join(format!(
                                "{}_{}.flac",
                                sanitize_filename(&title),
                                now_unix_secs()
                            ));
                            encode_wav_to_flac(src, &flac_p)
                                .ok()
                                .map(|_| flac_p.to_string_lossy().into_owned())
                        })
                } else {
                    None
                };

                let comp_flac = if keep_audio && !paragraphs.is_empty() && mic_wav.is_some() {
                    comp_wav.as_ref().and_then(|cp| {
                        let flac_p = audio_dir().join(format!(
                            "{}_other_{}.flac",
                            sanitize_filename(&title),
                            now_unix_secs()
                        ));
                        encode_wav_to_flac(cp, &flac_p)
                            .ok()
                            .map(|_| flac_p.to_string_lossy().into_owned())
                    })
                } else {
                    None
                };

                if let Some(mp) = mic_wav {
                    let _ = std::fs::remove_file(mp);
                }
                if let Some(cp) = comp_wav {
                    let _ = std::fs::remove_file(cp);
                }

                if paragraphs.is_empty() {
                    let w_empty = weak.clone();
                    let _ = slint::invoke_from_event_loop(move || {
                        if let Some(w) = w_empty.upgrade() {
                            w.set_recording_finalizing(false);
                            set_banner(
                                &w,
                                if is_bn {
                                    "কোনো কথা শোনা যায়নি — উপর থেকে সঠিক মাইক্রোফোন বেছে আবার চেষ্টা করো।"
                                } else {
                                    "No speech detected — pick your working microphone above and try again."
                                },
                                true,
                            );
                        }
                        restart_mic_monitor(&mon_c, &set_c);
                    });
                    return;
                }

                let saved_id = db_c.lock().ok().and_then(|mut g| {
                    g.save_transcript(
                        &title,
                        dur_ms,
                        "recording",
                        primary_flac.as_deref(),
                        comp_flac.as_deref(),
                        &paragraphs,
                    )
                    .ok()
                });

                let db_ui = Arc::clone(&db_c);
                let _ = slint::invoke_from_event_loop(move || {
                    if let Some(w) = weak.upgrade() {
                        w.set_recording_finalizing(false);
                        w.set_recording_finalize_percent(100);
                        w.set_live_draft_text(SharedString::from(""));
                        let q = w.get_search_query().to_string();
                        refresh_transcripts(&w, &db_ui, &q);
                        if let Some(id) = saved_id {
                            load_transcript_into_ui(&w, &db_ui, &player_c, id);
                        } else {
                            w.set_active_tab(SharedString::from("notes"));
                        }
                    }
                });
            });
        });
    }

    {
        let platform = Arc::clone(&platform);
        ui.on_open_mic_settings(move || {
            platform.open_permission(Permission::Microphone);
        });
    }

    // On-demand language download callback with INLINE row progress
    {
        let mdir_c = mdir.clone();
        let engine_c = Arc::clone(&engine);
        let settings_c = Arc::clone(&settings);
        let dl_langs = Arc::clone(&downloading_langs);
        let ui_w = ui.as_weak();

        ui.on_download_language(move |code| {
            let code_s = code.to_string();
            {
                let mut map = dl_langs.lock().unwrap();
                if map.contains_key(&code_s) {
                    return;
                }
                map.insert(code_s.clone(), 1);
            }
            if let Some(w) = ui_w.upgrade() {
                let q = w.get_lang_search_query().to_string();
                refresh_languages(&w, &mdir_c, &q, &dl_langs);
            }

            let dir = mdir_c.clone();
            let eng = Arc::clone(&engine_c);
            let set_c = Arc::clone(&settings_c);
            let dl_c = Arc::clone(&dl_langs);
            let weak = ui_w.clone();

            std::thread::spawn(move || {
                let _ = ensure_core_models(&dir, |_, _| {});
                let items = default_languages(&dir);
                if let Some(item) = items.into_iter().find(|i| i.code == code_s) {
                    let dest = dir.join(&item.file_name);
                    let dl_prog = Arc::clone(&dl_c);
                    let code_prog = code_s.clone();
                    let w_prog = weak.clone();
                    let dir_prog = dir.clone();

                    let res = download_and_install_model(
                        &item.url,
                        &dest,
                        item.expected_sha256.as_deref(),
                        item.expected_unpacked_bytes,
                        move |p| {
                            let pct = p.percent as i32;
                            dl_prog.lock().unwrap().insert(code_prog.clone(), pct);
                            let w2 = w_prog.clone();
                            let d2 = dir_prog.clone();
                            let dl2 = Arc::clone(&dl_prog);
                            let _ = slint::invoke_from_event_loop(move || {
                                if let Some(w) = w2.upgrade() {
                                    let q = w.get_lang_search_query().to_string();
                                    refresh_languages(&w, &d2, &q, &dl2);
                                }
                            });
                        },
                    );

                    dl_c.lock().unwrap().remove(&code_s);
                    eng.refresh_models();
                    let mode_now = set_c.lock().unwrap().speech_mode.clone();
                    let dir_ui = dir.clone();
                    let dl_ui = Arc::clone(&dl_c);
                    let _ = slint::invoke_from_event_loop(move || {
                        if let Some(w) = weak.upgrade() {
                            w.set_models_ready(models_ready_for_mode(&dir_ui, &mode_now));
                            let q = w.get_lang_search_query().to_string();
                            refresh_languages(&w, &dir_ui, &q, &dl_ui);
                            if let Err(e) = res {
                                set_banner(&w, &e, true);
                            }
                        }
                    });
                } else {
                    dl_c.lock().unwrap().remove(&code_s);
                }
            });
        });
    }

    {
        let mdir_c = mdir.clone();
        let engine_c = Arc::clone(&engine);
        let settings_c = Arc::clone(&settings);
        let dl_langs = Arc::clone(&downloading_langs);
        let ui_w = ui.as_weak();
        ui.on_remove_language(move |code| {
            let items = default_languages(&mdir_c);
            if let Some(item) = items.into_iter().find(|i| i.code == code.as_str()) {
                let _ = remove_installed_model(&mdir_c, &item.file_name);
                engine_c.refresh_models();
                if let Some(w) = ui_w.upgrade() {
                    let mode = settings_c.lock().unwrap().speech_mode.clone();
                    w.set_models_ready(models_ready_for_mode(&mdir_c, &mode));
                    let q = w.get_lang_search_query().to_string();
                    refresh_languages(&w, &mdir_c, &q, &dl_langs);
                }
            }
        });
    }

    // My Words & Replacements callbacks
    {
        let db = Arc::clone(&db);
        let ui_w = ui.as_weak();
        ui.on_add_my_word(move |word| {
            let trimmed = word.trim();
            if trimmed.is_empty() {
                return;
            }
            if let Ok(db_g) = db.lock() {
                let _ = db_g.add_my_word(trimmed);
            }
            if let Some(w) = ui_w.upgrade() {
                refresh_my_words(&w, &db);
            }
        });
    }
    {
        let db = Arc::clone(&db);
        let ui_w = ui.as_weak();
        ui.on_remove_my_word(move |word| {
            if let Ok(db_g) = db.lock() {
                let _ = db_g.remove_my_word(word.as_str());
            }
            if let Some(w) = ui_w.upgrade() {
                refresh_my_words(&w, &db);
            }
        });
    }
    {
        let db = Arc::clone(&db);
        let engine = Arc::clone(&engine);
        let ui_w = ui.as_weak();
        ui.on_add_replacement(move |heard, write_as| {
            let h = heard.trim();
            let wa = write_as.trim();
            if h.is_empty() || wa.is_empty() {
                return;
            }
            if let Ok(db_g) = db.lock() {
                let _ = db_g.add_replacement(h, wa);
            }
            sync_engine_preferences(&db, &engine);
            if let Some(w) = ui_w.upgrade() {
                refresh_replacements(&w, &db);
            }
        });
    }
    {
        let db = Arc::clone(&db);
        let engine = Arc::clone(&engine);
        let ui_w = ui.as_weak();
        ui.on_remove_replacement(move |id| {
            if let Ok(db_g) = db.lock() {
                let _ = db_g.remove_replacement(id as i64);
            }
            sync_engine_preferences(&db, &engine);
            if let Some(w) = ui_w.upgrade() {
                refresh_replacements(&w, &db);
            }
        });
    }

    // Custom Hotkey Set & Interactive Key Capture
    let apply_hotkey = {
        let settings = Arc::clone(&settings);
        let platform = Arc::clone(&platform);
        let hotkey_guard = Arc::clone(&hotkey_guard);
        let toggle_cb = Arc::clone(&trigger_dictation_toggle);
        let ui_w = ui.as_weak();

        Arc::new(move |hk: String| {
            *hotkey_guard.lock().unwrap() = None;
            let cb = Arc::clone(&toggle_cb);
            let reg_res = platform.register_global_hotkey(
                &hk,
                Box::new(move |sig| {
                    cb(Some(sig));
                }),
            );
            {
                let mut s = settings.lock().unwrap();
                s.hotkey = hk.clone();
                let _ = s.save(&settings_path());
            }
            if let Some(w) = ui_w.upgrade() {
                w.set_capturing_hotkey(false);
                w.set_hotkey_setting(SharedString::from(hk.as_str()));
                w.set_hotkey_label(SharedString::from(hk.replace('+', " ")));
                match reg_res {
                    Ok(guard) => {
                        *hotkey_guard.lock().unwrap() = Some(guard);
                        w.set_hotkey_status(SharedString::from(if w.get_is_bangla() {
                            "নতুন শর্টকাট চালু হয়েছে ✓"
                        } else {
                            "Shortcut active ✓"
                        }));
                    }
                    Err(e) => {
                        w.set_hotkey_status(SharedString::from(e));
                    }
                }
            }
        })
    };

    {
        let apply = Arc::clone(&apply_hotkey);
        ui.on_set_hotkey(move |hotkey| {
            apply(hotkey.to_string());
        });
    }

    {
        let apply = Arc::clone(&apply_hotkey);
        let ui_w = ui.as_weak();
        ui.on_capture_hotkey_pressed(move |ctrl, alt, shift, key_text| {
            let Some(key_name) = normalize_captured_key(key_text.as_str()) else {
                return;
            };
            let is_fn = key_name.starts_with('F') && key_name.len() >= 2;
            if !is_fn && !ctrl && !alt && !shift {
                if let Some(w) = ui_w.upgrade() {
                    w.set_hotkey_status(SharedString::from(if w.get_is_bangla() {
                        "Ctrl, Alt বা Shift এর সাথে একটা কী চাপো (অথবা F1–F12)।"
                    } else {
                        "Include Ctrl, Alt, or Shift with your key (or press F1–F12)."
                    }));
                }
                return;
            }
            let mut parts: Vec<&str> = Vec::new();
            if ctrl {
                parts.push("Ctrl");
            }
            if alt {
                parts.push("Alt");
            }
            if shift {
                parts.push("Shift");
            }
            parts.push(&key_name);
            apply(parts.join("+"));
        });
    }

    {
        let settings = Arc::clone(&settings);
        ui.on_set_silence_secs(move |secs| {
            let mut s = settings.lock().unwrap();
            s.silence_stop_secs = secs.max(0) as u32;
            let _ = s.save(&settings_path());
        });
    }

    {
        let settings = Arc::clone(&settings);
        ui.on_toggle_keep_audio(move |on| {
            let mut s = settings.lock().unwrap();
            s.keep_audio = on;
            let _ = s.save(&settings_path());
        });
    }

    {
        let settings = Arc::clone(&settings);
        ui.on_toggle_keep_dictated(move |on| {
            let mut s = settings.lock().unwrap();
            s.keep_dictated = on;
            let _ = s.save(&settings_path());
        });
    }

    {
        let settings = Arc::clone(&settings);
        let plat = Arc::clone(&platform);
        let ui_w = ui.as_weak();
        ui.on_toggle_autostart(move |on| {
            let res = plat.set_start_with_system(on);
            let mut s = settings.lock().unwrap();
            s.autostart = on;
            let _ = s.save(&settings_path());
            if let Err(e) = res
                && let Some(w) = ui_w.upgrade()
            {
                set_banner(&w, &e, true);
            }
        });
    }

    {
        let ui_w = ui.as_weak();
        ui.on_check_updates_clicked(move || {
            let is_bn = if let Some(w) = ui_w.upgrade() {
                w.set_update_checking(true);
                w.set_update_status(SharedString::from(""));
                w.get_is_bangla()
            } else {
                true
            };
            let weak = ui_w.clone();
            std::thread::spawn(move || {
                let msg = match check_for_updates() {
                    Ok(info) if info.is_newer => {
                        if is_bn {
                            format!(
                                "নতুন সংস্করণ পাওয়া গেছে: {} — GitHub বাটনে ক্লিক করে নামাও।",
                                info.latest_tag
                            )
                        } else {
                            format!(
                                "Update available: {} — click GitHub to download.",
                                info.latest_tag
                            )
                        }
                    }
                    Ok(info) => {
                        if is_bn {
                            format!("তুমি সর্বশেষ সংস্করণেই আছো ({}) ✓", info.latest_tag)
                        } else {
                            format!("You are up to date ({}) ✓", info.latest_tag)
                        }
                    }
                    Err(_) => {
                        if is_bn {
                            "আপডেট যাচাই করা যায়নি — ইন্টারনেট সংযোগ পরীক্ষা করো।".to_string()
                        } else {
                            "Could not check updates — check your internet connection.".to_string()
                        }
                    }
                };
                let _ = slint::invoke_from_event_loop(move || {
                    if let Some(w) = weak.upgrade() {
                        w.set_update_checking(false);
                        w.set_update_status(SharedString::from(msg));
                    }
                });
            });
        });
    }

    {
        let platform = Arc::clone(&platform);
        ui.on_open_releases_clicked(move || {
            platform.open_url(brand::RELEASES_PAGE);
        });
    }

    ui.run().map_err(|e| format!("Slint event loop error: {e}"))
}

// ==================== HELPER FUNCTIONS ====================

fn normalize_captured_key(raw: &str) -> Option<String> {
    let ch = raw.chars().next()?;
    match ch {
        ' ' => Some("Space".to_string()),
        '\t' => Some("Tab".to_string()),
        // Slint special Function keys (Unicode Private Use Area F704..F70F)
        '\u{f704}' => Some("F1".to_string()),
        '\u{f705}' => Some("F2".to_string()),
        '\u{f706}' => Some("F3".to_string()),
        '\u{f707}' => Some("F4".to_string()),
        '\u{f708}' => Some("F5".to_string()),
        '\u{f709}' => Some("F6".to_string()),
        '\u{f70a}' => Some("F7".to_string()),
        '\u{f70b}' => Some("F8".to_string()),
        '\u{f70c}' => Some("F9".to_string()),
        '\u{f70d}' => Some("F10".to_string()),
        '\u{f70e}' => Some("F11".to_string()),
        '\u{f70f}' => Some("F12".to_string()),
        c if c.is_ascii_alphanumeric() => Some(c.to_ascii_uppercase().to_string()),
        _ => None,
    }
}

fn refresh_microphones_ui(ui: &MainWindow, settings: &Arc<Mutex<AppSettings>>) {
    let mics = list_microphones();
    let names: Vec<SharedString> = mics.iter().map(|m| SharedString::from(m.name.as_str())).collect();
    let saved = settings.lock().unwrap().selected_mic.clone();

    let active_name = if !saved.is_empty() && mics.iter().any(|m| m.name == saved) {
        Some(saved)
    } else {
        default_microphone_name().or_else(|| mics.first().map(|m| m.name.clone()))
    };

    ui.set_mic_devices(ModelRc::from(Rc::new(VecModel::from(names))));
    if let Some(name) = active_name {
        ui.set_mic_available(true);
        ui.set_active_mic_name(SharedString::from(name));
    } else {
        ui.set_mic_available(false);
        ui.set_active_mic_name(SharedString::from(""));
    }
}

fn restart_mic_monitor(
    mic_monitor: &Arc<Mutex<Option<MicLevelMonitor>>>,
    settings: &Arc<Mutex<AppSettings>>,
) {
    *mic_monitor.lock().unwrap() = None;
    let pref = settings.lock().unwrap().selected_mic.clone();
    let pref_opt = (!pref.is_empty()).then_some(pref.as_str());
    if let Ok(mon) = MicLevelMonitor::start(pref_opt) {
        *mic_monitor.lock().unwrap() = Some(mon);
    }
}

fn set_banner(ui: &MainWindow, msg: &str, is_error: bool) {
    ui.set_status_banner(SharedString::from(msg));
    ui.set_status_is_error(is_error);
}

fn format_mmss(lang: UiLang, ms: u32) -> String {
    let secs = ms / 1000;
    let m = secs / 60;
    let s = secs % 60;
    localize_digits(lang, &format!("{m:02}:{s:02}"))
}

fn format_day_group(lang: UiLang, created_at: i64) -> String {
    let now = now_unix_secs();
    let diff = now.saturating_sub(created_at);
    if diff < 86_400 {
        if lang == UiLang::Bn {
            "আজ".to_string()
        } else {
            "Today".to_string()
        }
    } else if diff < 2 * 86_400 {
        if lang == UiLang::Bn {
            "গতকাল".to_string()
        } else {
            "Yesterday".to_string()
        }
    } else {
        let days = diff / 86_400;
        if lang == UiLang::Bn {
            localize_digits(lang, &format!("{days} দিন আগে"))
        } else {
            format!("{days}d ago")
        }
    }
}

fn model_stage_label(is_bn: bool, code: &str) -> String {
    match code {
        "silero-vad" | "tinylid" => {
            if is_bn {
                "ভয়েস ইঞ্জিন নামছে...".to_string()
            } else {
                "Downloading voice engine...".to_string()
            }
        }
        "bn" => {
            if is_bn {
                "বাংলা স্পিচ মডেল নামছে...".to_string()
            } else {
                "Downloading Bangla speech model...".to_string()
            }
        }
        "en" => {
            if is_bn {
                "ইংরেজি স্পিচ মডেল নামছে...".to_string()
            } else {
                "Downloading English speech model...".to_string()
            }
        }
        _ => {
            if is_bn {
                "মডেল প্রস্তুত হচ্ছে...".to_string()
            } else {
                "Preparing speech model...".to_string()
            }
        }
    }
}

fn compute_slate_position(
    caret: Option<crate::platform::ScreenRect>,
    screen: crate::platform::ScreenRect,
    slate_w: i32,
    slate_h: i32,
) -> (i32, i32) {
    if let Some(c) = caret {
        let mut x = c.x;
        let mut y = c.y + c.height + 8;
        if y + slate_h + 24 > screen.y + screen.height {
            y = (c.y - slate_h - 8).max(screen.y + 12);
        }
        x = x.clamp(
            screen.x + 12,
            (screen.x + screen.width - slate_w - 12).max(screen.x + 12),
        );
        (x, y)
    } else {
        let x = screen.x + ((screen.width - slate_w) / 2).max(12);
        let y = (screen.y + screen.height - slate_h - 72).max(screen.y + 12);
        (x, y)
    }
}

fn spawn_model_setup(
    ui_w: slint::Weak<MainWindow>,
    mdir: PathBuf,
    speech_mode: String,
    is_bn: bool,
    engine: Arc<DesktopEngine>,
    busy: Arc<AtomicBool>,
    dl_langs: Arc<Mutex<HashMap<String, i32>>>,
) {
    if busy.swap(true, Ordering::SeqCst) {
        return;
    }
    std::thread::spawn(move || {
        let w_prog = ui_w.clone();
        let res = ensure_models_for_mode(&mdir, &speech_mode, |code, pct| {
            let w2 = w_prog.clone();
            let lbl = model_stage_label(is_bn, code);
            let _ = slint::invoke_from_event_loop(move || {
                if let Some(w) = w2.upgrade() {
                    w.set_model_setup_active(true);
                    w.set_model_setup_label(SharedString::from(lbl));
                    w.set_model_setup_percent(pct as i32);
                }
            });
        });
        engine.refresh_models();
        busy.store(false, Ordering::SeqCst);

        let _ = slint::invoke_from_event_loop(move || {
            if let Some(w) = ui_w.upgrade() {
                w.set_model_setup_active(false);
                w.set_models_ready(models_ready_for_mode(&mdir, &speech_mode));
                let q = w.get_lang_search_query().to_string();
                refresh_languages(&w, &mdir, &q, &dl_langs);
                match res {
                    Ok(()) => set_banner(
                        &w,
                        if w.get_is_bangla() {
                            "অফলাইন মডেল প্রস্তুত! এখন ইন্টারনেট ছাড়াই রেকর্ড ও ভয়েস টাইপিং করতে পারবে।"
                        } else {
                            "Offline model ready! You can now record and dictate without internet."
                        },
                        false,
                    ),
                    Err(e) => set_banner(&w, &e, true),
                }
            }
        });
    });
}

#[allow(clippy::too_many_arguments)]
fn spawn_live_worker(
    engine: Arc<DesktopEngine>,
    speech_mode: String,
    phrases: Vec<String>,
    live_rx: std::sync::mpsc::Receiver<Vec<i16>>,
    stop_flag: Arc<AtomicBool>,
    draft_out: Arc<Mutex<String>>,
    main_ui: Option<slint::Weak<MainWindow>>,
    overlay_ui: Option<slint::Weak<OverlayWindow>>,
) {
    std::thread::Builder::new()
        .name("shuno-live-consumer".into())
        .spawn(move || {
            let Ok(session) = engine.start_live(&speech_mode, phrases) else {
                return;
            };
            let mut committed = String::new();
            while let Ok(chunk) = live_rx.recv() {
                if stop_flag.load(Ordering::Relaxed) {
                    break;
                }
                if let Ok(upd) = session.push(chunk) {
                    for w in &upd.committed {
                        if !committed.is_empty() && !w.no_space_before {
                            committed.push(' ');
                        }
                        committed.push_str(&w.text);
                    }
                    let combined = if upd.partial.is_empty() {
                        committed.clone()
                    } else if committed.is_empty() {
                        upd.partial.clone()
                    } else {
                        format!("{committed} {}", upd.partial)
                    };
                    *draft_out.lock().unwrap() = combined.clone();

                    let mui = main_ui.clone();
                    let oui = overlay_ui.clone();
                    let _ = slint::invoke_from_event_loop(move || {
                        if let Some(ref mw) = mui
                            && let Some(w) = mw.upgrade()
                        {
                            w.set_live_draft_text(SharedString::from(combined.as_str()));
                        }
                        if let Some(ref ow) = oui
                            && let Some(w) = ow.upgrade()
                        {
                            w.set_draft_text(SharedString::from(combined.as_str()));
                        }
                    });
                }
            }
            if let Ok(upd) = session.finish() {
                for w in &upd.committed {
                    if !committed.is_empty() && !w.no_space_before {
                        committed.push(' ');
                    }
                    committed.push_str(&w.text);
                }
                if !committed.is_empty() {
                    *draft_out.lock().unwrap() = committed;
                }
            }
        })
        .ok();
}

#[allow(clippy::too_many_arguments)]
fn finish_dictation_session(
    active_dict: Arc<Mutex<Option<DictationSession>>>,
    dict_machine: Arc<Mutex<DictationMachine>>,
    engine: Arc<DesktopEngine>,
    db: Arc<Mutex<Database>>,
    settings: Arc<Mutex<AppSettings>>,
    platform: Arc<Box<dyn Platform>>,
    ui_w: slint::Weak<MainWindow>,
    ov_w: Option<slint::Weak<OverlayWindow>>,
    hide_dl: Arc<Mutex<Option<Instant>>>,
) {
    let Some(sess) = active_dict.lock().unwrap().take() else {
        return;
    };
    sess.live_stop.store(true, Ordering::Relaxed);
    let dur_ms = sess.recorder.elapsed_ms();
    let wav_path = sess.recorder.stop();
    let live_draft = sess.live_draft.lock().unwrap().clone();

    let (speech_mode, keep_dictated, is_bn) = {
        let s = settings.lock().unwrap();
        (s.speech_mode.clone(), s.keep_dictated, s.ui_lang != "en")
    };

    let ov_writing = ov_w.clone();
    let _ = slint::invoke_from_event_loop(move || {
        if let Some(ref ov_weak) = ov_writing
            && let Some(ow) = ov_weak.upgrade()
        {
            ow.set_state_kind(SharedString::from("writing"));
        }
    });

    std::thread::spawn(move || {
        let phrases = db
            .lock()
            .ok()
            .and_then(|g| g.list_my_words().ok())
            .unwrap_or_default();

        let final_text = if should_use_fast_path(&speech_mode) && !live_draft.trim().is_empty() {
            live_draft.trim().to_string()
        } else {
            engine
                .transcribe_wav(&wav_path, &speech_mode, phrases, |_| {})
                .map(|words| join_word_outs(&words))
                .unwrap_or_else(|_| live_draft.trim().to_string())
        };
        let _ = std::fs::remove_file(&wav_path);

        if final_text.trim().is_empty() {
            dict_machine.lock().unwrap().state = DictationState::Problem;
            *hide_dl.lock().unwrap() = Some(Instant::now() + Duration::from_secs(3));
            let ov_c = ov_w.clone();
            let _ = slint::invoke_from_event_loop(move || {
                if let Some(ref ov_weak) = ov_c
                    && let Some(ow) = ov_weak.upgrade()
                {
                    ow.set_state_kind(SharedString::from("problem"));
                    ow.set_banner_text(SharedString::from(if is_bn {
                        "কথা শোনা যায়নি — Settings থেকে সঠিক মাইক বেছে নাও"
                    } else {
                        "No speech heard — pick your mic in Settings"
                    }));
                }
            });
            return;
        }

        let res = dict_machine.lock().unwrap().finish_and_insert(
            platform.as_ref().as_ref(),
            &final_text,
            InsertPreference::Paste,
        );

        if keep_dictated {
            let para = StoredParagraph {
                id: 0,
                transcript_id: 0,
                idx: 0,
                start_ms: 0,
                end_ms: dur_ms,
                side: "me".into(),
                speaker: None,
                text: final_text.clone(),
                words: vec![],
            };
            let title = if is_bn { "বলে লেখা" } else { "Voice typing" };
            if let Ok(mut db_g) = db.lock() {
                let _ = db_g.save_transcript(title, dur_ms, "dictation", None, None, &[para]);
            }
            let db_ui = Arc::clone(&db);
            let ui_c = ui_w.clone();
            let _ = slint::invoke_from_event_loop(move || {
                if let Some(w) = ui_c.upgrade() {
                    let q = w.get_search_query().to_string();
                    refresh_transcripts(&w, &db_ui, &q);
                }
            });
        }

        let (state_kind, banner, timeout) = match res {
            InsertResult::Inserted => ("done", String::new(), Duration::from_secs(4)),
            InsertResult::CopiedOnly => (
                "problem",
                if is_bn {
                    "কপি হয়েছে, পেস্ট করো (Ctrl+V)".to_string()
                } else {
                    "Copied. Paste it (Ctrl+V)".to_string()
                },
                Duration::from_secs(3),
            ),
            InsertResult::BlockedPassword => (
                "problem",
                if is_bn {
                    "পাসওয়ার্ডের ঘরে লিখি না".to_string()
                } else {
                    "I do not write in password boxes".to_string()
                },
                Duration::from_secs(3),
            ),
            InsertResult::BlockedElevated => (
                "problem",
                if is_bn {
                    "অ্যাডমিন অ্যাপে লেখা যায় না — কপি হয়েছে, পেস্ট করো".to_string()
                } else {
                    "Admin app — copied to clipboard, paste it".to_string()
                },
                Duration::from_secs(3),
            ),
        };

        *hide_dl.lock().unwrap() = Some(Instant::now() + timeout);
        let _ = slint::invoke_from_event_loop(move || {
            if let Some(ref ov_weak) = ov_w
                && let Some(ow) = ov_weak.upgrade()
            {
                ow.set_state_kind(SharedString::from(state_kind));
                ow.set_banner_text(SharedString::from(banner));
            }
        });
    });
}

fn sync_engine_preferences(db: &Arc<Mutex<Database>>, engine: &Arc<DesktopEngine>) {
    let reps: Vec<(String, String)> = db
        .lock()
        .ok()
        .and_then(|g| g.list_replacements().ok())
        .unwrap_or_default()
        .into_iter()
        .map(|r| (r.heard, r.write_as))
        .collect();
    engine.set_preferences(shuno_core::NumberStyle::AsHeard, reps);
}

fn join_word_outs(words: &[shuno_core::WordOut]) -> String {
    let mut out = String::new();
    for (i, w) in words.iter().enumerate() {
        if i > 0 && !w.no_space_before {
            out.push(' ');
        }
        out.push_str(&w.text);
    }
    out
}

fn words_to_stored_paragraphs(
    words: &[shuno_core::WordOut],
    fallback_dur_ms: u32,
    side: &str,
    speaker: Option<String>,
) -> Vec<StoredParagraph> {
    if words.is_empty() {
        return Vec::new();
    }
    let mut paragraphs = Vec::new();
    let mut cur_words: Vec<StoredWord> = Vec::new();
    let mut cur_text = String::new();

    for w in words {
        if w.paragraph_before && !cur_words.is_empty() {
            let start_ms = cur_words.first().map(|x| x.start_ms).unwrap_or(0);
            let end_ms = cur_words.last().map(|x| x.end_ms).unwrap_or(start_ms);
            paragraphs.push(StoredParagraph {
                id: 0,
                transcript_id: 0,
                idx: paragraphs.len() as i64,
                start_ms,
                end_ms,
                side: side.to_string(),
                speaker: speaker.clone(),
                text: std::mem::take(&mut cur_text),
                words: std::mem::take(&mut cur_words),
            });
        }
        if !cur_text.is_empty() && !w.no_space_before {
            cur_text.push(' ');
        }
        cur_text.push_str(&w.text);
        cur_words.push(StoredWord {
            text: w.text.clone(),
            start_ms: w.start_ms,
            end_ms: w.end_ms,
            lang: w.lang.clone(),
            side: side.to_string(),
            no_space_before: w.no_space_before,
        });
    }

    if !cur_words.is_empty() {
        let start_ms = cur_words.first().map(|x| x.start_ms).unwrap_or(0);
        let end_ms = cur_words
            .last()
            .map(|x| x.end_ms)
            .unwrap_or(fallback_dur_ms);
        paragraphs.push(StoredParagraph {
            id: 0,
            transcript_id: 0,
            idx: paragraphs.len() as i64,
            start_ms,
            end_ms,
            side: side.to_string(),
            speaker,
            text: cur_text,
            words: cur_words,
        });
    }
    paragraphs
}

fn words_to_utterances(words: &[shuno_core::WordOut], side: &str, rms: f32) -> Vec<Utterance> {
    let stored = words_to_stored_paragraphs(words, 0, side, None);
    stored
        .into_iter()
        .map(|p| Utterance {
            side: side.to_string(),
            start_ms: p.start_ms,
            end_ms: p.end_ms,
            rms,
            text: p.text,
            words: p.words,
        })
        .collect()
}

fn build_srt_from_stored(paras: &[StoredParagraph]) -> String {
    let mut all_words: Vec<shuno_core::WordOut> = Vec::new();
    for p in paras {
        if !p.words.is_empty() {
            for (i, w) in p.words.iter().enumerate() {
                all_words.push(shuno_core::WordOut {
                    text: w.text.clone(),
                    start_ms: w.start_ms,
                    end_ms: w.end_ms,
                    lang: w.lang.clone(),
                    no_space_before: w.no_space_before,
                    paragraph_before: i == 0 && !all_words.is_empty(),
                });
            }
        } else if !p.text.trim().is_empty() {
            let tokens: Vec<&str> = p.text.split_whitespace().collect();
            let count = tokens.len().max(1) as u32;
            let span = p.end_ms.saturating_sub(p.start_ms).max(1000);
            for (i, tok) in tokens.into_iter().enumerate() {
                let ws = p.start_ms + (span * i as u32) / count;
                let we = p.start_ms + (span * (i as u32 + 1)) / count;
                all_words.push(shuno_core::WordOut {
                    text: tok.to_string(),
                    start_ms: ws,
                    end_ms: we.max(ws + 100),
                    lang: "bn".into(),
                    no_space_before: false,
                    paragraph_before: i == 0 && !all_words.is_empty(),
                });
            }
        }
    }
    shuno_core::export_srt(&all_words)
}

fn load_transcript_into_ui(
    ui: &MainWindow,
    db: &Arc<Mutex<Database>>,
    audio_player: &Arc<Mutex<Option<AudioPlayer>>>,
    id: i64,
) {
    let Ok(db_g) = db.lock() else { return };
    let Ok(list) = db_g.list_transcripts(false) else {
        return;
    };
    let Some(tx) = list.into_iter().find(|t| t.id == id) else {
        return;
    };
    let Ok(paras) = db_g.get_paragraphs(id) else {
        return;
    };

    let lang = if ui.get_is_bangla() {
        UiLang::Bn
    } else {
        UiLang::En
    };
    ui.set_open_transcript_id(id as i32);
    ui.set_open_transcript_title(SharedString::from(tx.title));
    ui.set_editing_title(false);
    ui.set_editing_para_id(-1);

    let mins = (tx.duration_ms / 60_000).max(1);
    let kind_lbl = match (tx.source_kind.as_str(), lang) {
        ("file", UiLang::Bn) => " · ফাইল",
        ("file", UiLang::En) => " · File",
        ("dictation", UiLang::Bn) => " · বলে লেখা",
        ("dictation", UiLang::En) => " · Dictation",
        _ => "",
    };
    let meta = localize_digits(
        lang,
        &format!(
            "{mins} {}{kind_lbl}",
            if lang == UiLang::Bn { "মিনিট" } else { "min" }
        ),
    );
    ui.set_open_transcript_meta(SharedString::from(meta));

    let ui_paras: Vec<UiParagraphItem> = paras
        .into_iter()
        .map(|p| UiParagraphItem {
            id: p.id as i32,
            side: SharedString::from(p.side),
            speaker: SharedString::from(p.speaker.unwrap_or_default()),
            time_label: SharedString::from(format_mmss(lang, p.start_ms)),
            text: SharedString::from(p.text),
        })
        .collect();
    ui.set_open_paragraphs(ModelRc::from(Rc::new(VecModel::from(ui_paras))));

    *audio_player.lock().unwrap() = None;
    let mut loaded_audio = false;
    if let Some(ref path_str) = tx.mic_path {
        let p = PathBuf::from(path_str);
        if p.is_file()
            && let Ok(player) = AudioPlayer::load(&p)
        {
            let dur = player.duration_ms();
            ui.set_playback_playing(false);
            ui.set_playback_pos_label(SharedString::from(format_mmss(lang, 0)));
            ui.set_playback_dur_label(SharedString::from(format_mmss(lang, dur)));
            ui.set_playback_percent(0);
            ui.set_playback_speed_label(SharedString::from("1×"));
            *audio_player.lock().unwrap() = Some(player);
            loaded_audio = true;
        }
    }
    ui.set_has_audio(loaded_audio);
    ui.set_active_tab(SharedString::from("transcript"));
}

fn refresh_transcripts(ui: &MainWindow, db: &Arc<Mutex<Database>>, query: &str) {
    let lang = if ui.get_is_bangla() {
        UiLang::Bn
    } else {
        UiLang::En
    };
    let db_g = db.lock().unwrap();
    let items: Vec<UiTranscriptItem> = if query.trim().is_empty() {
        db_g.list_transcripts(false)
            .unwrap_or_default()
            .into_iter()
            .map(|t| {
                let mins = (t.duration_ms / 60_000).max(1);
                let src = match (t.source_kind.as_str(), lang) {
                    ("file", UiLang::Bn) => " · ফাইল",
                    ("file", UiLang::En) => " · File",
                    _ => "",
                };
                let meta = localize_digits(
                    lang,
                    &format!(
                        "{mins} {}{src}",
                        if lang == UiLang::Bn { "মিনিট" } else { "min" }
                    ),
                );
                UiTranscriptItem {
                    id: t.id as i32,
                    title: SharedString::from(t.title),
                    preview: SharedString::from(t.preview),
                    meta: SharedString::from(meta),
                    day_group: SharedString::from(format_day_group(lang, t.created_at)),
                }
            })
            .collect()
    } else {
        db_g.search(query)
            .unwrap_or_default()
            .into_iter()
            .map(|h| UiTranscriptItem {
                id: h.transcript_id as i32,
                title: SharedString::from(h.title),
                preview: SharedString::from(h.snippet),
                meta: SharedString::from(format_mmss(lang, h.start_ms)),
                day_group: SharedString::from(format_day_group(lang, h.created_at)),
            })
            .collect()
    };
    ui.set_transcripts(ModelRc::from(Rc::new(VecModel::from(items))));
}

fn refresh_languages(
    ui: &MainWindow,
    mdir: &std::path::Path,
    query: &str,
    downloading: &Arc<Mutex<HashMap<String, i32>>>,
) {
    let is_bn = ui.get_is_bangla();
    let q = query.trim().to_lowercase();
    let dl_map = downloading.lock().unwrap().clone();

    let list: Vec<UiLanguageItem> = default_languages(mdir)
        .into_iter()
        .filter(|l| {
            q.is_empty()
                || l.code.to_lowercase().contains(&q)
                || l.native_name.to_lowercase().contains(&q)
                || l.display_name_bn.to_lowercase().contains(&q)
                || l.display_name_en.to_lowercase().contains(&q)
        })
        .map(|l| {
            let dl_pct = dl_map.get(&l.code).copied();
            UiLanguageItem {
                code: SharedString::from(l.code),
                native_name: SharedString::from(l.native_name),
                subtitle: SharedString::from(if is_bn {
                    l.display_name_bn
                } else {
                    l.display_name_en
                }),
                size_label: SharedString::from(l.size_label),
                installed: l.installed,
                downloading: dl_pct.is_some(),
                progress_percent: dl_pct.unwrap_or(0),
            }
        })
        .collect();
    ui.set_languages(ModelRc::from(Rc::new(VecModel::from(list))));
}

fn refresh_my_words(ui: &MainWindow, db: &Arc<Mutex<Database>>) {
    let words: Vec<SharedString> = db
        .lock()
        .unwrap()
        .list_my_words()
        .unwrap_or_default()
        .into_iter()
        .map(SharedString::from)
        .collect();
    ui.set_my_words(ModelRc::from(Rc::new(VecModel::from(words))));
}

fn refresh_replacements(ui: &MainWindow, db: &Arc<Mutex<Database>>) {
    let reps: Vec<UiReplacementItem> = db
        .lock()
        .unwrap()
        .list_replacements()
        .unwrap_or_default()
        .into_iter()
        .map(|r| UiReplacementItem {
            id: r.id as i32,
            heard: SharedString::from(r.heard),
            write_as: SharedString::from(r.write_as),
        })
        .collect();
    ui.set_replacements(ModelRc::from(Rc::new(VecModel::from(reps))));
}

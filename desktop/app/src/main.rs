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

use std::rc::Rc;
use std::sync::{Arc, Mutex};

use clap::Parser;
use slint::{ComponentHandle, ModelRc, SharedString, VecModel};

use crate::audio::capture::{ActiveRecorder, find_recoverable_recordings};
use crate::audio::flac_store::encode_wav_to_flac;
use crate::audio::import::decode_to_wav_16k;
use crate::cli::{Cli, run_cli};
use crate::data::db::{Database, StoredParagraph, StoredWord};
use crate::data::languages::{
    default_languages, download_and_install_model, ensure_core_models, remove_installed_model,
};
use crate::data::models::ensure_bundled_models;
use crate::data::settings::{AppSettings, ThemeMode};
use crate::data::single_instance::{IpcCommand, start_listener, try_send_to_running};
use crate::data::updates::check_for_updates;
use crate::data::{audio_dir, db_path, models_dir, settings_path, work_dir};
use crate::engine::DesktopEngine;
use crate::i18n::{UiLang, localize_digits};
use crate::platform::create_platform;
use crate::text::docx::{build_docx, sanitize_filename};

slint::include_modules!();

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
    let platform = Arc::new(create_platform());
    let active_recorder: Arc<Mutex<Option<ActiveRecorder>>> = Arc::new(Mutex::new(None));

    // Purge expired soft-deleted transcripts (> 30 days).
    if let Ok(db_g) = db.lock() {
        let _ = db_g.purge_expired_deleted();
    }

    let ui = MainWindow::new().map_err(|e| format!("create MainWindow: {e}"))?;

    // Apply initial settings.
    {
        let s = settings.lock().unwrap();
        let is_bn = s.ui_lang != "en";
        ui.set_is_bangla(is_bn);
        ui.set_dark_mode(s.theme == ThemeMode::Dark);
        ui.set_speech_mode(SharedString::from(s.speech_mode.as_str()));
        ui.set_hotkey_label(SharedString::from(s.hotkey.replace('+', " ")));
        ui.set_show_thread(s.show_thread);
        ui.set_silence_stop_secs(s.silence_stop_secs as i32);
        ui.set_keep_dictated(s.keep_dictated);
        ui.set_keep_audio(s.keep_audio);
        ui.set_autostart(s.autostart);
        ui.set_app_version(SharedString::from(env!("CARGO_PKG_VERSION")));
        if !s.onboarding_done {
            ui.set_active_tab(SharedString::from("onboarding"));
        }
    }

    // Check for unfinished recordings from a prior crash.
    let recoverable = find_recoverable_recordings(&work_dir());
    if !recoverable.is_empty() {
        let is_bn = ui.get_is_bangla();
        ui.set_status_banner(SharedString::from(if is_bn {
            "আগের অসম্পূর্ণ রেকর্ড পাওয়া গেছে — খাতা থেকে ফেরত আনা যাবে।"
        } else {
            "Unfinished recording found — available for recovery."
        }));
    }

    // Populate initial UI models.
    refresh_transcripts(&ui, &db, "");
    refresh_languages(&ui, &mdir);
    refresh_my_words(&ui, &db);

    // Start single-instance IPC listener.
    let ui_weak_ipc = ui.as_weak();
    let _ = start_listener(move |cmd| {
        let weak = ui_weak_ipc.clone();
        let _ = slint::invoke_from_event_loop(move || {
            if let Some(w) = weak.upgrade() {
                match cmd {
                    IpcCommand::ShowWindow => {
                        let _ = w.show();
                    }
                    IpcCommand::ToggleDictation | IpcCommand::StartDictation => {
                        w.set_active_tab(SharedString::from("record"));
                    }
                    IpcCommand::StopDictation | IpcCommand::CancelDictation => {
                        w.invoke_stop_recording();
                    }
                    IpcCommand::OpenFiles(_) => {
                        let _ = w.show();
                    }
                }
            }
        });
    });

    // Wire UI callbacks.
    {
        let settings = Arc::clone(&settings);
        let ui_w = ui.as_weak();
        let mdir_c = mdir.clone();
        ui.on_set_ui_lang(move |lang| {
            let mut s = settings.lock().unwrap();
            s.ui_lang = lang.to_string();
            let _ = s.save(&settings_path());
            if let Some(w) = ui_w.upgrade() {
                w.set_is_bangla(lang != "en");
                refresh_languages(&w, &mdir_c);
            }
        });
    }

    {
        let settings = Arc::clone(&settings);
        ui.on_set_speech_mode(move |mode| {
            let mut s = settings.lock().unwrap();
            s.speech_mode = mode.to_string();
            let _ = s.save(&settings_path());
        });
    }

    {
        let settings = Arc::clone(&settings);
        ui.on_set_theme_dark(move |dark| {
            let mut s = settings.lock().unwrap();
            s.theme = if dark { ThemeMode::Dark } else { ThemeMode::Light };
            let _ = s.save(&settings_path());
        });
    }

    {
        let settings = Arc::clone(&settings);
        let ui_w = ui.as_weak();
        ui.on_finish_onboarding(move || {
            {
                let mut s = settings.lock().unwrap();
                s.onboarding_done = true;
                let _ = s.save(&settings_path());
            }
            if let Some(w) = ui_w.upgrade() {
                w.set_active_tab(SharedString::from("notes"));
            }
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
        let db = Arc::clone(&db);
        let ui_w = ui.as_weak();
        ui.on_open_transcript(move |id| {
            if let Some(w) = ui_w.upgrade() {
                let db_g = db.lock().unwrap();
                if let Ok(list) = db_g.list_transcripts(false)
                    && let Some(tx) = list.into_iter().find(|t| t.id == id as i64)
                    && let Ok(paras) = db_g.get_paragraphs(id as i64)
                {
                    let lang = if w.get_is_bangla() { UiLang::Bn } else { UiLang::En };
                    w.set_open_transcript_title(SharedString::from(tx.title));
                    let mins = (tx.duration_ms / 60_000).max(1);
                    let meta = localize_digits(
                        lang,
                        &format!(
                            "{mins} {}",
                            if lang == UiLang::Bn { "মিনিট" } else { "min" }
                        ),
                    );
                    w.set_open_transcript_meta(SharedString::from(meta));

                    let ui_paras: Vec<UiParagraphItem> = paras
                        .into_iter()
                        .map(|p| {
                            let s = p.start_ms / 1000;
                            let tm = localize_digits(lang, &format!("{:02}:{:02}", s / 60, s % 60));
                            UiParagraphItem {
                                id: p.id as i32,
                                side: SharedString::from(p.side),
                                speaker: SharedString::from(p.speaker.unwrap_or_default()),
                                time_label: SharedString::from(tm),
                                text: SharedString::from(p.text),
                            }
                        })
                        .collect();
                    w.set_open_paragraphs(ModelRc::from(Rc::new(VecModel::from(ui_paras))));
                    w.set_active_tab(SharedString::from("transcript"));
                }
            }
        });
    }

    {
        let db = Arc::clone(&db);
        let ui_w = ui.as_weak();
        ui.on_export_transcript(move |fmt| {
            let Some(w) = ui_w.upgrade() else { return };
            let title = w.get_open_transcript_title().to_string();
            let paras_model = w.get_open_paragraphs();
            let mut core_paras = Vec::new();
            for i in 0..slint::Model::row_count(&paras_model) {
                if let Some(p) = slint::Model::row_data(&paras_model, i) {
                    core_paras.push(shuno_core::Paragraph {
                        start_ms: 0,
                        end_ms: 0,
                        speaker: (!p.speaker.is_empty()).then(|| p.speaker.to_string()),
                        text: p.text.to_string(),
                    });
                }
            }
            let _ = &db;
            match fmt.as_str() {
                "copy" => {
                    let txt = shuno_core::export_txt(&core_paras, false, true);
                    if let Ok(mut cb) = arboard::Clipboard::new() {
                        let _ = cb.set_text(txt);
                        w.set_status_banner(SharedString::from(if w.get_is_bangla() {
                            "লেখা কপি হয়েছে।"
                        } else {
                            "Transcript copied to clipboard."
                        }));
                    }
                }
                "txt" => {
                    if let Some(path) = rfd::FileDialog::new()
                        .set_file_name(format!("{}.txt", sanitize_filename(&title)))
                        .save_file()
                    {
                        let txt = shuno_core::export_txt(&core_paras, true, true);
                        let _ = std::fs::write(path, txt);
                    }
                }
                "docx" => {
                    if let Some(path) = rfd::FileDialog::new()
                        .set_file_name(format!("{}.docx", sanitize_filename(&title)))
                        .save_file()
                        && let Ok(bytes) = build_docx(&title, "", &core_paras, true, true)
                    {
                        let _ = std::fs::write(path, bytes);
                    }
                }
                "srt" => {
                    if let Some(path) = rfd::FileDialog::new()
                        .set_file_name(format!("{}.srt", sanitize_filename(&title)))
                        .save_file()
                    {
                        let txt = shuno_core::export_txt(&core_paras, true, true);
                        let _ = std::fs::write(path, txt);
                    }
                }
                _ => {}
            }
        });
    }

    // File import callback
    {
        let db = Arc::clone(&db);
        let engine = Arc::clone(&engine);
        let settings = Arc::clone(&settings);
        let ui_w = ui.as_weak();
        ui.on_import_file_clicked(move || {
            let Some(file) = rfd::FileDialog::new()
                .add_filter("Audio/Video", crate::audio::import::SUPPORTED_EXTENSIONS)
                .pick_file()
            else {
                return;
            };
            let speech_mode = settings.lock().unwrap().speech_mode.clone();
            let keep_audio = settings.lock().unwrap().keep_audio;
            let db_c = Arc::clone(&db);
            let engine_c = Arc::clone(&engine);
            let weak = ui_w.clone();

            std::thread::spawn(move || {
                let stem = file
                    .file_stem()
                    .and_then(|s| s.to_str())
                    .unwrap_or("Import")
                    .to_string();
                let tmp_wav = work_dir().join(format!("import_{}.wav", crate::data::db::now_unix_secs()));
                let dur_ms = match decode_to_wav_16k(&file, &tmp_wav) {
                    Ok(d) => d,
                    Err(e) => {
                        let _ = slint::invoke_from_event_loop(move || {
                            if let Some(w) = weak.upgrade() {
                                w.set_status_banner(SharedString::from(e));
                            }
                        });
                        return;
                    }
                };
                let words = match engine_c.transcribe_wav(&tmp_wav, &speech_mode, vec![], |_| {}) {
                    Ok(w) => w,
                    Err(e) => {
                        let _ = std::fs::remove_file(&tmp_wav);
                        let msg = format!("{e}");
                        let _ = slint::invoke_from_event_loop(move || {
                            if let Some(w) = weak.upgrade() {
                                w.set_status_banner(SharedString::from(msg));
                            }
                        });
                        return;
                    }
                };

                let flac_opt = if keep_audio {
                    let flac_path = audio_dir().join(format!("{}_{}.flac", sanitize_filename(&stem), crate::data::db::now_unix_secs()));
                    encode_wav_to_flac(&tmp_wav, &flac_path)
                        .ok()
                        .map(|_| flac_path.to_string_lossy().into_owned())
                } else {
                    None
                };
                let _ = std::fs::remove_file(&tmp_wav);

                let text: String = words
                    .iter()
                    .enumerate()
                    .map(|(i, w)| {
                        if i == 0 || w.no_space_before {
                            w.text.clone()
                        } else {
                            format!(" {}", w.text)
                        }
                    })
                    .collect();
                let stored_words: Vec<StoredWord> = words
                    .iter()
                    .map(|w| StoredWord {
                        text: w.text.clone(),
                        start_ms: w.start_ms,
                        end_ms: w.end_ms,
                        lang: w.lang.clone(),
                        side: "none".into(),
                        no_space_before: w.no_space_before,
                    })
                    .collect();
                let para = StoredParagraph {
                    id: 0,
                    transcript_id: 0,
                    idx: 0,
                    start_ms: 0,
                    end_ms: dur_ms,
                    side: "none".into(),
                    speaker: None,
                    text,
                    words: stored_words,
                };
                if let Ok(mut db_g) = db_c.lock() {
                    let _ = db_g.save_transcript(&stem, dur_ms, "file", flac_opt.as_deref(), None, &[para]);
                }
                let db_ui = Arc::clone(&db_c);
                let _ = slint::invoke_from_event_loop(move || {
                    if let Some(w) = weak.upgrade() {
                        refresh_transcripts(&w, &db_ui, "");
                    }
                });
            });
        });
    }

    // Start / Stop recording callbacks
    {
        let rec_arc = Arc::clone(&active_recorder);
        let ui_w = ui.as_weak();
        ui.on_start_recording(move |_title, _comp| {
            let wav_path = work_dir().join(format!("rec_{}.wav", crate::data::db::now_unix_secs()));
            match ActiveRecorder::start_mic(wav_path) {
                Ok(rec) => {
                    *rec_arc.lock().unwrap() = Some(rec);
                    if let Some(w) = ui_w.upgrade() {
                        w.set_recording_active(true);
                    }
                }
                Err(e) => {
                    if let Some(w) = ui_w.upgrade() {
                        w.set_status_banner(SharedString::from(e));
                    }
                }
            }
        });
    }

    {
        let rec_arc = Arc::clone(&active_recorder);
        let engine = Arc::clone(&engine);
        let db = Arc::clone(&db);
        let settings = Arc::clone(&settings);
        let ui_w = ui.as_weak();
        ui.on_stop_recording(move || {
            let Some(rec) = rec_arc.lock().unwrap().take() else {
                return;
            };
            let wav_path = rec.stop();
            if let Some(w) = ui_w.upgrade() {
                w.set_recording_active(false);
            }
            let speech_mode = settings.lock().unwrap().speech_mode.clone();
            let engine_c = Arc::clone(&engine);
            let db_c = Arc::clone(&db);
            let weak = ui_w.clone();
            std::thread::spawn(move || {
                if let Ok(words) = engine_c.transcribe_wav(&wav_path, &speech_mode, vec![], |_| {}) {
                    let text: String = words
                        .iter()
                        .enumerate()
                        .map(|(i, w)| {
                            if i == 0 || w.no_space_before {
                                w.text.clone()
                            } else {
                                format!(" {}", w.text)
                            }
                        })
                        .collect();
                    let end_ms = words.last().map(|w| w.end_ms).unwrap_or(0);
                    let para = StoredParagraph {
                        id: 0,
                        transcript_id: 0,
                        idx: 0,
                        start_ms: 0,
                        end_ms,
                        side: "me".into(),
                        speaker: Some("তুমি".into()),
                        text,
                        words: vec![],
                    };
                    if let Ok(mut db_g) = db_c.lock() {
                        let _ = db_g.save_transcript("নতুন রেকর্ড", end_ms, "recording", None, None, &[para]);
                    }
                }
                let _ = std::fs::remove_file(&wav_path);
                let db_ui = Arc::clone(&db_c);
                let _ = slint::invoke_from_event_loop(move || {
                    if let Some(w) = weak.upgrade() {
                        refresh_transcripts(&w, &db_ui, "");
                        w.set_active_tab(SharedString::from("notes"));
                    }
                });
            });
        });
    }

    // On-demand language download callback (slim binary model manager!)
    {
        let mdir_c = mdir.clone();
        let engine_c = Arc::clone(&engine);
        let ui_w = ui.as_weak();
        ui.on_download_language(move |code| {
            let code_s = code.to_string();
            let dir = mdir_c.clone();
            let eng = Arc::clone(&engine_c);
            let weak = ui_w.clone();

            std::thread::spawn(move || {
                // Ensure VAD & LID exist too if not bundled.
                let _ = ensure_core_models(&dir, |_, _| {});
                let items = default_languages(&dir);
                if let Some(item) = items.into_iter().find(|i| i.code == code_s) {
                    let dest = dir.join(&item.file_name);
                    let res = download_and_install_model(
                        &item.url,
                        &dest,
                        item.expected_sha256.as_deref(),
                        item.expected_unpacked_bytes,
                        |p| {
                            let w2 = weak.clone();
                            let code_p = code_s.clone();
                            let pct = p.percent as i32;
                            let _ = slint::invoke_from_event_loop(move || {
                                if let Some(w) = w2.upgrade() {
                                    w.set_status_banner(SharedString::from(format!(
                                        "{code_p}: {pct}%"
                                    )));
                                }
                            });
                        },
                    );
                    eng.refresh_models();
                    let dir_ui = dir.clone();
                    let _ = slint::invoke_from_event_loop(move || {
                        if let Some(w) = weak.upgrade() {
                            match res {
                                Ok(()) => {
                                    w.set_status_banner(SharedString::from(""));
                                    refresh_languages(&w, &dir_ui);
                                }
                                Err(e) => w.set_status_banner(SharedString::from(e)),
                            }
                        }
                    });
                }
            });
        });
    }

    {
        let mdir_c = mdir.clone();
        let engine_c = Arc::clone(&engine);
        let ui_w = ui.as_weak();
        ui.on_remove_language(move |code| {
            let items = default_languages(&mdir_c);
            if let Some(item) = items.into_iter().find(|i| i.code == code.as_str()) {
                let _ = remove_installed_model(&mdir_c, &item.file_name);
                engine_c.refresh_models();
                if let Some(w) = ui_w.upgrade() {
                    refresh_languages(&w, &mdir_c);
                }
            }
        });
    }

    // My Words callbacks
    {
        let db = Arc::clone(&db);
        let ui_w = ui.as_weak();
        ui.on_add_my_word(move |word| {
            if let Ok(db_g) = db.lock() {
                let _ = db_g.add_my_word(word.as_str());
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

    // Settings toggles
    {
        let settings = Arc::clone(&settings);
        ui.on_toggle_thread(move |on| {
            let mut s = settings.lock().unwrap();
            s.show_thread = on;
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
        ui.on_toggle_autostart(move |on| {
            let _ = plat.set_start_with_system(on);
            let mut s = settings.lock().unwrap();
            s.autostart = on;
            let _ = s.save(&settings_path());
        });
    }
    {
        let ui_w = ui.as_weak();
        ui.on_check_updates_clicked(move || {
            let weak = ui_w.clone();
            std::thread::spawn(move || {
                let msg = match check_for_updates() {
                    Ok(info) if info.is_newer => format!("New version: {} ({})", info.latest_tag, info.html_url),
                    Ok(info) => format!("Up to date ({})", info.latest_tag),
                    Err(e) => e,
                };
                let _ = slint::invoke_from_event_loop(move || {
                    if let Some(w) = weak.upgrade() {
                        w.set_update_status(SharedString::from(msg));
                    }
                });
            });
        });
    }

    ui.run().map_err(|e| format!("Slint event loop error: {e}"))
}

fn refresh_transcripts(ui: &MainWindow, db: &Arc<Mutex<Database>>, query: &str) {
    let lang = if ui.get_is_bangla() { UiLang::Bn } else { UiLang::En };
    let db_g = db.lock().unwrap();
    let items: Vec<UiTranscriptItem> = if query.trim().is_empty() {
        db_g.list_transcripts(false)
            .unwrap_or_default()
            .into_iter()
            .map(|t| {
                let mins = (t.duration_ms / 60_000).max(1);
                let meta = localize_digits(
                    lang,
                    &format!("{mins} {}", if lang == UiLang::Bn { "মিনিট" } else { "min" }),
                );
                UiTranscriptItem {
                    id: t.id as i32,
                    title: SharedString::from(t.title),
                    preview: SharedString::from(t.preview),
                    meta: SharedString::from(meta),
                    day_group: SharedString::from(if lang == UiLang::Bn { "আজ" } else { "Today" }),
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
                meta: SharedString::from(localize_digits(
                    lang,
                    &format!("{:02}:{:02}", (h.start_ms / 1000) / 60, (h.start_ms / 1000) % 60),
                )),
                day_group: SharedString::from(""),
            })
            .collect()
    };
    ui.set_transcripts(ModelRc::from(Rc::new(VecModel::from(items))));
}

fn refresh_languages(ui: &MainWindow, mdir: &std::path::Path) {
    let is_bn = ui.get_is_bangla();
    let list: Vec<UiLanguageItem> = default_languages(mdir)
        .into_iter()
        .map(|l| UiLanguageItem {
            code: SharedString::from(l.code),
            native_name: SharedString::from(l.native_name),
            subtitle: SharedString::from(if is_bn { l.display_name_bn } else { l.display_name_en }),
            installed: l.installed,
            downloading: false,
            progress_percent: 0,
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

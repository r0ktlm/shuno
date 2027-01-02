//! Command-line interface for Shuno Desktop (`DESKTOP_PLAN.md` §12).

use std::fs;
use std::path::{Path, PathBuf};
use std::process::ExitCode;

use clap::{Parser, Subcommand, ValueEnum};
use shuno_core::{Paragraph, WordOut, export_srt, export_txt};

use crate::audio::capture::list_microphones;
use crate::audio::import::decode_to_wav_16k;
use crate::brand;
use crate::data::models::{ensure_bundled_models, model_status_summary};
use crate::data::single_instance::{IpcCommand, try_send_to_running};
use crate::data::{app_data_dir, models_dir, work_dir};
use crate::engine::DesktopEngine;
use crate::platform::create_platform;
use crate::text::docx::{build_docx, sanitize_filename};

#[derive(Parser, Debug)]
#[command(
    name = "shuno",
    version = env!("CARGO_PKG_VERSION"),
    about = "Shuno (শুনো) — Offline voice-to-text for Bangla and English"
)]
pub struct Cli {
    /// Install desktop entry and icons for current user (Linux)
    #[arg(long)]
    pub install: bool,

    /// Uninstall desktop entry and icons for current user (Linux)
    #[arg(long)]
    pub uninstall: bool,

    /// Print open-source license information
    #[arg(long)]
    pub licenses: bool,

    #[command(subcommand)]
    pub command: Option<Commands>,
}

#[derive(Copy, Clone, Debug, ValueEnum)]
pub enum OutputFormat {
    Txt,
    Srt,
    Docx,
    Json,
}

#[derive(Subcommand, Debug)]
pub enum Commands {
    /// Transcribe one or more audio/video files offline
    Transcribe {
        /// Audio or video files to transcribe
        #[arg(required = true)]
        files: Vec<PathBuf>,

        /// Optional directory to write output files (default: stdout for txt/srt/json)
        #[arg(short = 'o', long = "out")]
        out_dir: Option<PathBuf>,

        /// Output format
        #[arg(long, value_enum, default_value_t = OutputFormat::Txt)]
        format: OutputFormat,

        /// Language mode: bn, en, or smart
        #[arg(long, default_value = "bn")]
        lang: String,
    },

    /// Toggle voice typing in the running Shuno instance
    Toggle,
    /// Start voice typing in the running Shuno instance
    Start,
    /// Stop voice typing in the running Shuno instance
    Stop,
    /// Cancel voice typing in the running Shuno instance
    Cancel,

    /// Record audio from microphone until Ctrl+C
    Record {
        #[arg(long, default_value_t = true)]
        mic: bool,
        #[arg(long, default_value_t = false)]
        computer: bool,
        #[arg(short = 'o', long = "out")]
        out_file: Option<PathBuf>,
    },

    /// Check models, audio devices, and platform permissions (no private data printed)
    Doctor,
}

pub fn run_cli(cli: Cli) -> Option<ExitCode> {
    if cli.licenses {
        print_licenses();
        return Some(ExitCode::SUCCESS);
    }

    if cli.install {
        #[cfg(target_os = "linux")]
        {
            return match crate::platform::linux::install_user_desktop() {
                Ok(()) => Some(ExitCode::SUCCESS),
                Err(e) => {
                    eprintln!("install error: {e}");
                    Some(ExitCode::FAILURE)
                }
            };
        }
        #[cfg(not(target_os = "linux"))]
        {
            eprintln!("--install is only used on Linux.");
            return Some(ExitCode::from(2));
        }
    }

    if cli.uninstall {
        #[cfg(target_os = "linux")]
        {
            return match crate::platform::linux::uninstall_user_desktop() {
                Ok(()) => Some(ExitCode::SUCCESS),
                Err(e) => {
                    eprintln!("uninstall error: {e}");
                    Some(ExitCode::FAILURE)
                }
            };
        }
        #[cfg(not(target_os = "linux"))]
        {
            eprintln!("--uninstall is only used on Linux.");
            return Some(ExitCode::from(2));
        }
    }

    let cmd = cli.command?;
    match cmd {
        Commands::Toggle => Some(forward_ipc(IpcCommand::ToggleDictation)),
        Commands::Start => Some(forward_ipc(IpcCommand::StartDictation)),
        Commands::Stop => Some(forward_ipc(IpcCommand::StopDictation)),
        Commands::Cancel => Some(forward_ipc(IpcCommand::CancelDictation)),
        Commands::Doctor => Some(cmd_doctor()),
        Commands::Transcribe {
            files,
            out_dir,
            format,
            lang,
        } => Some(cmd_transcribe(&files, out_dir.as_deref(), format, &lang)),
        Commands::Record {
            mic: _,
            computer: _,
            out_file,
        } => Some(cmd_record(out_file)),
    }
}

fn forward_ipc(cmd: IpcCommand) -> ExitCode {
    if try_send_to_running(&cmd) {
        ExitCode::SUCCESS
    } else {
        eprintln!("{} is not running. Start it first with `shuno`.", brand::NAME_EN);
        ExitCode::FAILURE
    }
}

fn print_licenses() {
    println!(
        "{} ({}) v{}\n\
         License: {} (distributed binary under GPL-3.0-only with Slint GPLv3)\n\
         Repository: {}\n\n\
         Includes:\n\
         - TinyASR (Apache-2.0)\n\
         - Slint (GPL-3.0-only)\n\
         - SQLite (Public Domain, via rusqlite MIT)\n\
         - Symphonia (MPL-2.0)\n\
         - Anek Bangla & Noto Sans Bengali (SIL OFL 1.1)\n",
        brand::NAME_EN,
        brand::NAME_BN,
        env!("CARGO_PKG_VERSION"),
        brand::LICENSE,
        brand::REPOSITORY
    );
}

fn cmd_doctor() -> ExitCode {
    let mdir = models_dir();
    let _ = ensure_bundled_models(&mdir);
    let platform = create_platform();
    let mics = list_microphones();

    println!("{} Desktop Doctor", brand::NAME_EN);
    println!("  Version:       {}", env!("CARGO_PKG_VERSION"));
    println!("  Engine API:    TinyASR v{}", shuno_core::engine_version());
    println!("  OS:            {}", platform.os_name());
    println!("  Threads:       {}", crate::engine::desktop_thread_count());
    println!("  Data dir:      {}", app_data_dir().display());
    println!("  Models dir:    {}", mdir.display());
    println!("  Models:");
    for (label, _path, ok) in model_status_summary(&mdir) {
        println!("    - {:<28} {}", label, if ok { "OK" } else { "MISSING" });
    }
    println!("  Microphones:   {} detected", mics.len());
    println!("  Permissions:");
    for p in platform.permissions() {
        println!(
            "    - {:?}: {}",
            p.kind,
            if p.granted { "granted" } else { "not granted" }
        );
    }
    ExitCode::SUCCESS
}

fn words_to_paragraphs(words: &[WordOut]) -> Vec<Paragraph> {
    let mut paragraphs = Vec::new();
    let mut cur_text = String::new();
    let mut start_ms = 0u32;
    let mut end_ms = 0u32;

    for w in words {
        if w.paragraph_before && !cur_text.is_empty() {
            paragraphs.push(Paragraph {
                start_ms,
                end_ms,
                speaker: None,
                text: std::mem::take(&mut cur_text),
            });
            start_ms = w.start_ms;
        }
        if cur_text.is_empty() {
            start_ms = w.start_ms;
        } else if !w.no_space_before {
            cur_text.push(' ');
        }
        cur_text.push_str(&w.text);
        end_ms = w.end_ms;
    }
    if !cur_text.is_empty() {
        paragraphs.push(Paragraph {
            start_ms,
            end_ms,
            speaker: None,
            text: cur_text,
        });
    }
    paragraphs
}

fn cmd_transcribe(
    files: &[PathBuf],
    out_dir: Option<&Path>,
    format: OutputFormat,
    lang: &str,
) -> ExitCode {
    let mdir = models_dir();
    if let Err(e) = ensure_bundled_models(&mdir) {
        eprintln!("Failed to prepare bundled models: {e}");
        return ExitCode::FAILURE;
    }
    let engine = match DesktopEngine::new(&mdir) {
        Ok(e) => e,
        Err(e) => {
            eprintln!("Engine initialization failed: {e}");
            return ExitCode::FAILURE;
        }
    };

    let wdir = work_dir();
    let _ = fs::create_dir_all(&wdir);

    for (idx, file) in files.iter().enumerate() {
        if !file.is_file() {
            eprintln!("File not found: {}", file.display());
            return ExitCode::FAILURE;
        }
        let stem = file
            .file_stem()
            .and_then(|s| s.to_str())
            .unwrap_or("audio");
        let tmp_wav = wdir.join(format!("cli_{}_{}.wav", std::process::id(), idx));

        eprintln!("[shuno] Decoding {}...", file.display());
        if let Err(e) = decode_to_wav_16k(file, &tmp_wav) {
            eprintln!("Decode error: {e}");
            return ExitCode::FAILURE;
        }

        let words = match engine.transcribe_wav(&tmp_wav, lang, vec![], |p| {
            eprint!("\r[shuno] Transcribing {}... {:3.0}%", stem, p * 100.0);
        }) {
            Ok(w) => {
                eprintln!("\r[shuno] Transcribing {}... 100%", stem);
                w
            }
            Err(e) => {
                let _ = fs::remove_file(&tmp_wav);
                eprintln!("\nTranscription failed: {e}");
                return ExitCode::FAILURE;
            }
        };
        let _ = fs::remove_file(&tmp_wav);

        let paragraphs = words_to_paragraphs(&words);
        let safe_stem = sanitize_filename(stem);

        match format {
            OutputFormat::Txt => {
                let txt = export_txt(&paragraphs, false, false);
                if let Some(dir) = out_dir {
                    let _ = fs::create_dir_all(dir);
                    if let Err(e) = fs::write(dir.join(format!("{safe_stem}.txt")), &txt) {
                        eprintln!("Write error: {e}");
                        return ExitCode::FAILURE;
                    }
                } else {
                    println!("{txt}");
                }
            }
            OutputFormat::Srt => {
                let srt = export_srt(&words);
                if let Some(dir) = out_dir {
                    let _ = fs::create_dir_all(dir);
                    if let Err(e) = fs::write(dir.join(format!("{safe_stem}.srt")), &srt) {
                        eprintln!("Write error: {e}");
                        return ExitCode::FAILURE;
                    }
                } else {
                    println!("{srt}");
                }
            }
            OutputFormat::Json => {
                #[derive(serde::Serialize)]
                struct JsonPara<'a> {
                    start_ms: u32,
                    end_ms: u32,
                    speaker: Option<&'a str>,
                    text: &'a str,
                }
                let dto: Vec<JsonPara<'_>> = paragraphs
                    .iter()
                    .map(|p| JsonPara {
                        start_ms: p.start_ms,
                        end_ms: p.end_ms,
                        speaker: p.speaker.as_deref(),
                        text: &p.text,
                    })
                    .collect();
                let json = serde_json::to_string_pretty(&dto).unwrap_or_default();
                if let Some(dir) = out_dir {
                    let _ = fs::create_dir_all(dir);
                    if let Err(e) = fs::write(dir.join(format!("{safe_stem}.json")), &json) {
                        eprintln!("Write error: {e}");
                        return ExitCode::FAILURE;
                    }
                } else {
                    println!("{json}");
                }
            }
            OutputFormat::Docx => {
                let target_dir = out_dir.unwrap_or_else(|| Path::new("."));
                let _ = fs::create_dir_all(target_dir);
                match build_docx(stem, "", &paragraphs, true, false) {
                    Ok(bytes) => {
                        let out_path = target_dir.join(format!("{safe_stem}.docx"));
                        if let Err(e) = fs::write(&out_path, bytes) {
                            eprintln!("Write error: {e}");
                            return ExitCode::FAILURE;
                        }
                        eprintln!("[shuno] Wrote {}", out_path.display());
                    }
                    Err(e) => {
                        eprintln!("DOCX error: {e}");
                        return ExitCode::FAILURE;
                    }
                }
            }
        }
    }
    ExitCode::SUCCESS
}

fn cmd_record(out_file: Option<PathBuf>) -> ExitCode {
    let dest = out_file.unwrap_or_else(|| {
        PathBuf::from(format!("shuno-recording-{}.wav", crate::data::db::now_unix_secs()))
    });
    match crate::audio::capture::ActiveRecorder::start_mic(dest.clone()) {
        Ok(rec) => {
            eprintln!("Recording to {} — press Enter to stop.", dest.display());
            let mut line = String::new();
            let _ = std::io::stdin().read_line(&mut line);
            let saved = rec.stop();
            eprintln!("Saved {}", saved.display());
            ExitCode::SUCCESS
        }
        Err(e) => {
            eprintln!("Failed to start recording: {e}");
            ExitCode::FAILURE
        }
    }
}

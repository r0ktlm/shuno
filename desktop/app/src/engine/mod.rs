//! Desktop speech engine coordinator wrapping `shuno_core::Engine`.
//!
//! - Uses `(cores / 2).clamp(2, 8)` threads on desktop without changing Android defaults.
//! - Keeps two models loaded when system RAM >= 8 GB.
//! - Unloads models after 3 minutes of inactivity.

use std::path::Path;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use shuno_core::{Engine, LanguageMode, ModelPaths, NumberStyle, ShunoError, WordOut};

use crate::data::models::resolve_model_paths;

pub const IDLE_UNLOAD_AFTER: Duration = Duration::from_secs(180);

pub struct DesktopEngine {
    engine: Arc<Engine>,
    models_dir: std::path::PathBuf,
    last_used: Mutex<Instant>,
}

impl DesktopEngine {
    pub fn new(models_dir: &Path) -> Result<Self, ShunoError> {
        let paths = resolve_model_paths(models_dir);
        let keep_two = detect_keep_two_models();
        let engine = Engine::new(paths, keep_two)?;
        engine.set_threads(desktop_thread_count());
        Ok(Self {
            engine: Arc::new(engine),
            models_dir: models_dir.to_path_buf(),
            last_used: Mutex::new(Instant::now()),
        })
    }

    pub fn refresh_models(&self) {
        let paths = resolve_model_paths(&self.models_dir);
        self.engine.update_model_paths(paths);
    }

    pub fn set_preferences(&self, number_style: NumberStyle, replacements: Vec<(String, String)>) {
        self.engine.set_number_style(number_style);
        self.engine.set_replacements(replacements);
    }

    pub fn resolve_mode(&self, mode_str: &str) -> Result<LanguageMode, ShunoError> {
        let paths = resolve_model_paths(&self.models_dir);
        match mode_str.to_lowercase().as_str() {
            "smart" => Ok(LanguageMode::Smart),
            "bn" => {
                let p = paths.bn.ok_or(ShunoError::ModelMissing)?;
                Ok(LanguageMode::Fixed {
                    code: "bn".into(),
                    model_path: p,
                })
            }
            "en" => {
                let p = paths.en.ok_or(ShunoError::ModelMissing)?;
                Ok(LanguageMode::Fixed {
                    code: "en".into(),
                    model_path: p,
                })
            }
            other => {
                // Resolve exact packed filename from the full TinyASR catalog (e.g. hi -> hi-mr-ur.tzf).
                if let Some(item) = crate::data::languages::default_languages(&self.models_dir)
                    .into_iter()
                    .find(|l| l.code.eq_ignore_ascii_case(other))
                {
                    let candidate = self.models_dir.join(&item.file_name);
                    if candidate.is_file() {
                        return Ok(LanguageMode::Fixed {
                            code: item.code,
                            model_path: candidate.to_string_lossy().into_owned(),
                        });
                    }
                }
                let candidate = self.models_dir.join(format!("{other}.tzf"));
                if candidate.is_file() {
                    Ok(LanguageMode::Fixed {
                        code: other.to_string(),
                        model_path: candidate.to_string_lossy().into_owned(),
                    })
                } else {
                    Err(ShunoError::ModelMissing)
                }
            }
        }
    }

    pub fn start_live(
        &self,
        mode_str: &str,
        phrases: Vec<String>,
    ) -> Result<shuno_core::LiveSession, ShunoError> {
        self.touch();
        let mode = self.resolve_mode(mode_str)?;
        self.engine.start_live(mode, phrases)
    }

    pub fn transcribe_wav<F>(
        &self,
        wav_path: &Path,
        mode_str: &str,
        phrases: Vec<String>,
        mut on_progress: F,
    ) -> Result<Vec<WordOut>, ShunoError>
    where
        F: FnMut(f32),
    {
        self.touch();
        let mode = self.resolve_mode(mode_str)?;
        let job = self.engine.start_job(
            wav_path.to_string_lossy().into_owned(),
            mode,
            phrases,
        )?;
        let mut all_words = Vec::new();
        loop {
            let upd = job.run_step()?;
            on_progress(upd.progress);
            all_words.extend(upd.new_words);
            if upd.done {
                break;
            }
        }
        self.touch();
        Ok(all_words)
    }

    pub fn maybe_unload_idle(&self) {
        if let Ok(last) = self.last_used.lock()
            && last.elapsed() >= IDLE_UNLOAD_AFTER
        {
            self.engine.unload_models();
        }
    }

    pub fn model_paths(&self) -> ModelPaths {
        resolve_model_paths(&self.models_dir)
    }

    fn touch(&self) {
        if let Ok(mut g) = self.last_used.lock() {
            *g = Instant::now();
        }
    }
}

pub fn desktop_thread_count() -> usize {
    let cores = std::thread::available_parallelism()
        .map(|n| n.get())
        .unwrap_or(4);
    (cores / 2).clamp(2, 8)
}

fn detect_keep_two_models() -> bool {
    // On Linux read /proc/meminfo; default true on modern desktop systems (>= 8 GB).
    #[cfg(target_os = "linux")]
    {
        if let Ok(raw) = std::fs::read_to_string("/proc/meminfo") {
            for line in raw.lines() {
                if let Some(rest) = line.strip_prefix("MemTotal:")
                    && let Some(kb_str) = rest.split_whitespace().next()
                    && let Ok(kb) = kb_str.parse::<u64>()
                {
                    return kb >= 8 * 1024 * 1024;
                }
            }
        }
    }
    true
}

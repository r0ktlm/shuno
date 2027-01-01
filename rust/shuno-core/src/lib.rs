//! Shuno speech recognition core (platform-independent Rust library).

pub mod audio;
pub mod clean;
pub mod cpu;
pub mod export;
pub mod job;
pub mod live;
pub mod models;
pub mod routing;

use std::sync::{Arc, Mutex};

use thiserror::Error;

pub use crate::job::FileJob;
pub use crate::live::LiveSession;
use crate::models::ModelCache;

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ModelPaths {
    pub bn: Option<String>,
    pub en: Option<String>,
    pub lid: String,
    pub vad: String,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum LanguageMode {
    Smart,
    Fixed { code: String, model_path: String },
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Default)]
pub enum NumberStyle {
    #[default]
    AsHeard,
    BanglaDigits,
    EnglishDigits,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct WordOut {
    pub text: String,
    pub start_ms: u32,
    pub end_ms: u32,
    pub lang: String,
    pub no_space_before: bool,
    pub paragraph_before: bool,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct LiveUpdate {
    pub committed: Vec<WordOut>,
    pub partial: String,
}

#[derive(Clone, Debug, PartialEq)]
pub struct JobUpdate {
    pub progress: f32,
    pub new_words: Vec<WordOut>,
    pub done: bool,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Paragraph {
    pub start_ms: u32,
    pub end_ms: u32,
    pub speaker: Option<String>,
    pub text: String,
}

#[derive(Debug, Error, Clone, PartialEq, Eq)]
pub enum ShunoError {
    #[error("required model file is missing")]
    ModelMissing,
    #[error("model file is damaged or incompatible: {reason}")]
    ModelBroken { reason: String },
    #[error("audio file could not be read: {reason}")]
    BadAudio { reason: String },
    #[error("engine is busy")]
    Busy,
    #[error("operation cancelled")]
    Cancelled,
    #[error("internal error: {reason}")]
    Internal { reason: String },
}

pub struct Engine {
    cache: Arc<Mutex<ModelCache>>,
    number_style: Mutex<NumberStyle>,
    replacements: Mutex<Vec<(String, String)>>,
}

impl Engine {
    pub fn new(paths: ModelPaths, keep_two_models: bool) -> Result<Self, ShunoError> {
        let cache = ModelCache::new(paths, keep_two_models);
        Ok(Self {
            cache: Arc::new(Mutex::new(cache)),
            number_style: Mutex::new(NumberStyle::AsHeard),
            replacements: Mutex::new(Vec::new()),
        })
    }

    pub fn set_number_style(&self, style: NumberStyle) {
        if let Ok(mut g) = self.number_style.lock() {
            *g = style;
        }
    }

    pub fn set_replacements(&self, replacements: Vec<(String, String)>) {
        if let Ok(mut g) = self.replacements.lock() {
            *g = replacements;
        }
    }

    /// Start a live streaming session.
    /// In `Smart` mode, live text uses the Bangla model as a fast preview (Section 4).
    pub fn start_live(
        &self,
        mode: LanguageMode,
        phrases: Vec<String>,
    ) -> Result<LiveSession, ShunoError> {
        let (models, lang, low_cpu) = {
            let mut cache = self.cache.lock().map_err(|_| ShunoError::Internal {
                reason: "model cache mutex poisoned".into(),
            })?;
            let low_cpu = cache.low_cpu();
            match mode {
                LanguageMode::Smart => (cache.get_bn()?, "bn".to_string(), low_cpu),
                LanguageMode::Fixed { code, model_path } => {
                    let m = cache.get_fixed(&code, &model_path)?;
                    (m, code, low_cpu)
                }
            }
        };

        let style = self
            .number_style
            .lock()
            .map(|g| *g)
            .unwrap_or(NumberStyle::AsHeard);
        let reps = self
            .replacements
            .lock()
            .map(|g| g.clone())
            .unwrap_or_default();

        LiveSession::spawn(models, lang, low_cpu, phrases, style, reps)
    }

    /// Start a step-based file transcription job.
    pub fn start_job(
        &self,
        wav_path: String,
        mode: LanguageMode,
        phrases: Vec<String>,
    ) -> Result<FileJob, ShunoError> {
        let style = self
            .number_style
            .lock()
            .map(|g| *g)
            .unwrap_or(NumberStyle::AsHeard);
        let reps = self
            .replacements
            .lock()
            .map(|g| g.clone())
            .unwrap_or_default();

        Ok(FileJob::new(
            Arc::clone(&self.cache),
            wav_path,
            mode,
            phrases,
            style,
            reps,
        ))
    }

    /// Unload all cached speech and LID models to free RAM.
    pub fn unload_models(&self) {
        if let Ok(mut cache) = self.cache.lock() {
            cache.unload_models();
        }
    }

    /// Override the TinyASR thread count (desktop helper; phone default unchanged).
    pub fn set_threads(&self, threads: usize) {
        if let Ok(mut cache) = self.cache.lock() {
            cache.set_threads(threads);
        }
    }

    /// Refresh model paths after an on-demand download completes.
    pub fn update_model_paths(&self, paths: ModelPaths) {
        if let Ok(mut cache) = self.cache.lock() {
            cache.update_paths(paths);
        }
    }
}

/// TinyASR library version (`10`).
pub fn engine_version() -> u32 {
    tinyasr::version()
}

pub fn clean_text(
    text: &str,
    lang: &str,
    style: NumberStyle,
    replacements: &[(String, String)],
) -> String {
    clean::clean_text(text, lang, style, replacements)
}

pub fn export_txt(
    paragraphs: &[Paragraph],
    include_times: bool,
    include_speakers: bool,
) -> String {
    export::export_txt(paragraphs, include_times, include_speakers)
}

pub fn export_srt(words: &[WordOut]) -> String {
    export::export_srt(words)
}

pub fn resample_file(input_path: &str, output_path: &str) -> Result<u32, ShunoError> {
    audio::resample_file(input_path, output_path)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::path::PathBuf;

    fn temp_path(name: &str) -> PathBuf {
        let mut p = std::env::temp_dir();
        p.push(format!("shuno_test_{}_{name}", std::process::id()));
        p
    }

    #[test]
    fn engine_version_is_10() {
        assert_eq!(engine_version(), 10);
    }

    #[test]
    fn damaged_model_file_returns_model_broken() {
        let bad_asr = temp_path("bad.tzf");
        let bad_vad = temp_path("bad.onnx");
        std::fs::write(&bad_asr, b"not a valid tzf model").unwrap();
        std::fs::write(&bad_vad, b"not a valid onnx model").unwrap();

        let engine = Engine::new(
            ModelPaths {
                bn: Some(bad_asr.to_string_lossy().into_owned()),
                en: None,
                lid: bad_asr.to_string_lossy().into_owned(),
                vad: bad_vad.to_string_lossy().into_owned(),
            },
            false,
        )
        .unwrap();

        let err = engine.start_live(LanguageMode::Smart, vec![]).err();
        assert!(matches!(err, Some(ShunoError::ModelBroken { .. })));

        let _ = std::fs::remove_file(bad_asr);
        let _ = std::fs::remove_file(bad_vad);
    }

    #[test]
    fn empty_silence_and_one_second_audio_with_real_models() {
        let Ok(dir) = std::env::var("SHUNO_TEST_MODELS_DIR") else {
            return;
        };
        let d = PathBuf::from(dir);
        let engine = Engine::new(
            ModelPaths {
                bn: Some(d.join("bn.tzf").to_string_lossy().into_owned()),
                en: Some(d.join("en-ru-uk.tzf").to_string_lossy().into_owned()),
                lid: d.join("tinylid.bin").to_string_lossy().into_owned(),
                vad: d.join("silero_vad.onnx").to_string_lossy().into_owned(),
            },
            true,
        )
        .unwrap();

        // 1. Empty WAV
        let empty_wav = temp_path("empty.wav");
        audio::write_wav_f32(&empty_wav, &[], 16_000).unwrap();
        let job = engine
            .start_job(
                empty_wav.to_string_lossy().into_owned(),
                LanguageMode::Smart,
                vec![],
            )
            .unwrap();
        let upd = job.run_step().unwrap();
        assert!(upd.done);
        assert!(upd.new_words.is_empty());
        let _ = std::fs::remove_file(empty_wav);

        // 2. 2 seconds of silence
        let silent_wav = temp_path("silence.wav");
        audio::write_wav_f32(&silent_wav, &vec![0.0f32; 32_000], 16_000).unwrap();
        let job = engine
            .start_job(
                silent_wav.to_string_lossy().into_owned(),
                LanguageMode::Smart,
                vec![],
            )
            .unwrap();
        let mut last = job.run_step().unwrap();
        while !last.done {
            last = job.run_step().unwrap();
        }
        assert!(last.new_words.is_empty());
        let _ = std::fs::remove_file(silent_wav);

        // 3. 1 second of quiet tone (must not crash)
        let one_sec_wav = temp_path("one_sec.wav");
        let tone: Vec<f32> = (0..16_000)
            .map(|i| 0.05 * (2.0 * std::f32::consts::PI * 300.0 * i as f32 / 16_000.0).sin())
            .collect();
        audio::write_wav_f32(&one_sec_wav, &tone, 16_000).unwrap();
        let job = engine
            .start_job(
                one_sec_wav.to_string_lossy().into_owned(),
                LanguageMode::Smart,
                vec![],
            )
            .unwrap();
        let mut last = job.run_step().unwrap();
        while !last.done {
            last = job.run_step().unwrap();
        }
        let _ = std::fs::remove_file(one_sec_wav);
    }
}

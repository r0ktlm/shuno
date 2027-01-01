//! Thin UniFFI layer exposing `shuno-core` to Kotlin (`app.shuno.voice.ffi`).
//! No callbacks from Rust to Kotlin; every call is synchronous and returns a value or `ShunoError`.

use std::sync::Arc;

uniffi::setup_scaffolding!();

#[derive(Clone, Debug, uniffi::Record)]
pub struct ModelPaths {
    pub bn: Option<String>,
    pub en: Option<String>,
    pub lid: String,
    pub vad: String,
}

impl From<ModelPaths> for shuno_core::ModelPaths {
    fn from(p: ModelPaths) -> Self {
        Self {
            bn: p.bn,
            en: p.en,
            lid: p.lid,
            vad: p.vad,
        }
    }
}

#[derive(Clone, Debug, uniffi::Enum)]
pub enum LanguageMode {
    Smart,
    Fixed { code: String, model_path: String },
}

impl From<LanguageMode> for shuno_core::LanguageMode {
    fn from(m: LanguageMode) -> Self {
        match m {
            LanguageMode::Smart => Self::Smart,
            LanguageMode::Fixed { code, model_path } => Self::Fixed { code, model_path },
        }
    }
}

#[derive(Clone, Copy, Debug, uniffi::Enum)]
pub enum NumberStyle {
    AsHeard,
    BanglaDigits,
    EnglishDigits,
}

impl From<NumberStyle> for shuno_core::NumberStyle {
    fn from(s: NumberStyle) -> Self {
        match s {
            NumberStyle::AsHeard => Self::AsHeard,
            NumberStyle::BanglaDigits => Self::BanglaDigits,
            NumberStyle::EnglishDigits => Self::EnglishDigits,
        }
    }
}

#[derive(Clone, Debug, uniffi::Record)]
pub struct ReplacementRule {
    pub from_text: String,
    pub to_text: String,
}

#[derive(Clone, Debug, uniffi::Record)]
pub struct WordOut {
    pub text: String,
    pub start_ms: u32,
    pub end_ms: u32,
    pub lang: String,
    pub no_space_before: bool,
    pub paragraph_before: bool,
}

impl From<shuno_core::WordOut> for WordOut {
    fn from(w: shuno_core::WordOut) -> Self {
        Self {
            text: w.text,
            start_ms: w.start_ms,
            end_ms: w.end_ms,
            lang: w.lang,
            no_space_before: w.no_space_before,
            paragraph_before: w.paragraph_before,
        }
    }
}

impl From<WordOut> for shuno_core::WordOut {
    fn from(w: WordOut) -> Self {
        Self {
            text: w.text,
            start_ms: w.start_ms,
            end_ms: w.end_ms,
            lang: w.lang,
            no_space_before: w.no_space_before,
            paragraph_before: w.paragraph_before,
        }
    }
}

#[derive(Clone, Debug, uniffi::Record)]
pub struct LiveUpdate {
    pub committed: Vec<WordOut>,
    pub partial: String,
}

impl From<shuno_core::LiveUpdate> for LiveUpdate {
    fn from(u: shuno_core::LiveUpdate) -> Self {
        Self {
            committed: u.committed.into_iter().map(Into::into).collect(),
            partial: u.partial,
        }
    }
}

#[derive(Clone, Debug, uniffi::Record)]
pub struct JobUpdate {
    pub progress: f32,
    pub new_words: Vec<WordOut>,
    pub done: bool,
}

impl From<shuno_core::JobUpdate> for JobUpdate {
    fn from(u: shuno_core::JobUpdate) -> Self {
        Self {
            progress: u.progress,
            new_words: u.new_words.into_iter().map(Into::into).collect(),
            done: u.done,
        }
    }
}

#[derive(Clone, Debug, uniffi::Record)]
pub struct Paragraph {
    pub start_ms: u32,
    pub end_ms: u32,
    pub speaker: Option<String>,
    pub text: String,
}

impl From<Paragraph> for shuno_core::Paragraph {
    fn from(p: Paragraph) -> Self {
        Self {
            start_ms: p.start_ms,
            end_ms: p.end_ms,
            speaker: p.speaker,
            text: p.text,
        }
    }
}

#[derive(Debug, thiserror::Error, uniffi::Error)]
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

impl From<shuno_core::ShunoError> for ShunoError {
    fn from(e: shuno_core::ShunoError) -> Self {
        match e {
            shuno_core::ShunoError::ModelMissing => Self::ModelMissing,
            shuno_core::ShunoError::ModelBroken { reason } => Self::ModelBroken { reason },
            shuno_core::ShunoError::BadAudio { reason } => Self::BadAudio { reason },
            shuno_core::ShunoError::Busy => Self::Busy,
            shuno_core::ShunoError::Cancelled => Self::Cancelled,
            shuno_core::ShunoError::Internal { reason } => Self::Internal { reason },
        }
    }
}

#[derive(uniffi::Object)]
pub struct Engine {
    inner: shuno_core::Engine,
}

#[uniffi::export]
impl Engine {
    #[uniffi::constructor]
    pub fn new(paths: ModelPaths, keep_two_models: bool) -> Result<Arc<Self>, ShunoError> {
        let inner = shuno_core::Engine::new(paths.into(), keep_two_models)?;
        Ok(Arc::new(Self { inner }))
    }

    pub fn set_number_style(&self, style: NumberStyle) {
        self.inner.set_number_style(style.into());
    }

    pub fn set_replacements(&self, rules: Vec<ReplacementRule>) {
        let pairs = rules
            .into_iter()
            .map(|r| (r.from_text, r.to_text))
            .collect();
        self.inner.set_replacements(pairs);
    }

    pub fn start_live(
        &self,
        mode: LanguageMode,
        phrases: Vec<String>,
    ) -> Result<Arc<LiveSession>, ShunoError> {
        let inner = self.inner.start_live(mode.into(), phrases)?;
        Ok(Arc::new(LiveSession { inner }))
    }

    pub fn start_job(
        &self,
        wav_path: String,
        mode: LanguageMode,
        phrases: Vec<String>,
    ) -> Result<Arc<FileJob>, ShunoError> {
        let inner = self.inner.start_job(wav_path, mode.into(), phrases)?;
        Ok(Arc::new(FileJob { inner }))
    }

    pub fn unload_models(&self) {
        self.inner.unload_models();
    }
}

#[derive(uniffi::Object)]
pub struct LiveSession {
    inner: shuno_core::LiveSession,
}

#[uniffi::export]
impl LiveSession {
    pub fn push(&self, pcm16: Vec<i16>) -> Result<LiveUpdate, ShunoError> {
        Ok(self.inner.push(pcm16)?.into())
    }

    pub fn finish(&self) -> Result<LiveUpdate, ShunoError> {
        Ok(self.inner.finish()?.into())
    }
}

#[derive(uniffi::Object)]
pub struct FileJob {
    inner: shuno_core::FileJob,
}

#[uniffi::export]
impl FileJob {
    pub fn run_step(&self) -> Result<JobUpdate, ShunoError> {
        Ok(self.inner.run_step()?.into())
    }

    pub fn cancel(&self) {
        self.inner.cancel();
    }
}

#[uniffi::export]
pub fn clean_text(
    text: String,
    lang: String,
    style: NumberStyle,
    rules: Vec<ReplacementRule>,
) -> String {
    let pairs: Vec<(String, String)> = rules
        .into_iter()
        .map(|r| (r.from_text, r.to_text))
        .collect();
    shuno_core::clean_text(&text, &lang, style.into(), &pairs)
}

#[uniffi::export]
pub fn export_txt(
    paragraphs: Vec<Paragraph>,
    include_times: bool,
    include_speakers: bool,
) -> String {
    let core_p: Vec<shuno_core::Paragraph> = paragraphs.into_iter().map(Into::into).collect();
    shuno_core::export_txt(&core_p, include_times, include_speakers)
}

#[uniffi::export]
pub fn export_srt(words: Vec<WordOut>) -> String {
    let core_w: Vec<shuno_core::WordOut> = words.into_iter().map(Into::into).collect();
    shuno_core::export_srt(&core_w)
}

#[uniffi::export]
pub fn resample_file(input_path: String, output_path: String) -> Result<u32, ShunoError> {
    Ok(shuno_core::resample_file(&input_path, &output_path)?)
}

#[uniffi::export]
pub fn engine_version() -> u32 {
    shuno_core::engine_version()
}

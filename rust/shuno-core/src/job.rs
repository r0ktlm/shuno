//! Step-based file transcription job supporting both Fixed and Smart (bn+en) modes.

use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};

use crate::audio::{TARGET_SAMPLE_RATE, read_wav_mono_16k};
use crate::clean::clean_words;
use crate::models::ModelCache;
use crate::routing::{
    SpeechRun, build_run_audio, decide_languages, find_speech_ranges, make_utterances, merge_runs,
    normalize_utterance,
};
use crate::{JobUpdate, LanguageMode, NumberStyle, ShunoError, WordOut, cpu};

enum JobState {
    Init,
    SmartRuns {
        audio: Vec<f32>,
        runs: Vec<SpeechRun>,
        next_run: usize,
        collected: Vec<WordOut>,
    },
    FixedChunks {
        audio: Vec<f32>,
        code: String,
        model_path: String,
        ranges: Vec<(usize, usize)>,
        next_range: usize,
        collected: Vec<WordOut>,
    },
    Done,
}

pub struct FileJob {
    cache: Arc<Mutex<ModelCache>>,
    wav_path: String,
    mode: LanguageMode,
    phrases: Vec<String>,
    number_style: NumberStyle,
    replacements: Vec<(String, String)>,
    cancelled: Arc<AtomicBool>,
    state: Mutex<JobState>,
}

impl FileJob {
    pub(crate) fn new(
        cache: Arc<Mutex<ModelCache>>,
        wav_path: String,
        mode: LanguageMode,
        phrases: Vec<String>,
        number_style: NumberStyle,
        replacements: Vec<(String, String)>,
    ) -> Self {
        Self {
            cache,
            wav_path,
            mode,
            phrases,
            number_style,
            replacements,
            cancelled: Arc::new(AtomicBool::new(false)),
            state: Mutex::new(JobState::Init),
        }
    }

    pub fn cancel(&self) {
        self.cancelled.store(true, Ordering::SeqCst);
    }

    fn check_cancelled(&self) -> Result<(), ShunoError> {
        if self.cancelled.load(Ordering::SeqCst) {
            Err(ShunoError::Cancelled)
        } else {
            Ok(())
        }
    }

    /// Execute one bounded step of work. Returns `done: true` with the full
    /// time-sorted and cleaned word list in the final `JobUpdate`.
    pub fn run_step(&self) -> Result<JobUpdate, ShunoError> {
        self.check_cancelled()?;
        let _ = cpu::pin_to_big_cores();

        let mut guard = self.state.lock().map_err(|_| ShunoError::Internal {
            reason: "file job mutex poisoned".into(),
        })?;

        match std::mem::replace(&mut *guard, JobState::Done) {
            JobState::Init => {
                let audio = read_wav_mono_16k(&self.wav_path)?;
                self.check_cancelled()?;
                if audio.is_empty() {
                    return Ok(JobUpdate {
                        progress: 1.0,
                        new_words: Vec::new(),
                        done: true,
                    });
                }

                match &self.mode {
                    LanguageMode::Smart => {
                        let lid = {
                            let mut cache = self.cache.lock().map_err(|_| ShunoError::Internal {
                                reason: "model cache mutex poisoned".into(),
                            })?;
                            cache.get_lid()?
                        };

                        let ranges = find_speech_ranges(&lid, &audio);
                        self.check_cancelled()?;
                        if ranges.is_empty() {
                            return Ok(JobUpdate {
                                progress: 1.0,
                                new_words: Vec::new(),
                                done: true,
                            });
                        }

                        let utterances = make_utterances(&ranges);
                        let mut detections = Vec::with_capacity(utterances.len());
                        for u in &utterances {
                            self.check_cancelled()?;
                            let slice = &audio[u.start.min(audio.len())..u.end.min(audio.len())];
                            let norm = normalize_utterance(slice);
                            detections.push(lid.detect(&norm, &["bn", "en"]));
                        }

                        let labeled = decide_languages(&utterances, &detections);
                        let runs = merge_runs(&labeled, audio.len());

                        if runs.is_empty() {
                            return Ok(JobUpdate {
                                progress: 1.0,
                                new_words: Vec::new(),
                                done: true,
                            });
                        }

                        *guard = JobState::SmartRuns {
                            audio,
                            runs,
                            next_run: 0,
                            collected: Vec::new(),
                        };

                        Ok(JobUpdate {
                            progress: 0.10,
                            new_words: Vec::new(),
                            done: false,
                        })
                    }
                    LanguageMode::Fixed { code, model_path } => {
                        // Split into <= 120 s chunks so long files report steady progress and remain cancellable
                        let chunk_len = 120 * TARGET_SAMPLE_RATE as usize;
                        let mut ranges = Vec::new();
                        let mut off = 0usize;
                        while off < audio.len() {
                            let end = (off + chunk_len).min(audio.len());
                            ranges.push((off, end));
                            off = end;
                        }

                        *guard = JobState::FixedChunks {
                            audio,
                            code: code.clone(),
                            model_path: model_path.clone(),
                            ranges,
                            next_range: 0,
                            collected: Vec::new(),
                        };

                        Ok(JobUpdate {
                            progress: 0.05,
                            new_words: Vec::new(),
                            done: false,
                        })
                    }
                }
            }

            JobState::SmartRuns {
                audio,
                runs,
                next_run,
                mut collected,
            } => {
                if next_run < runs.len() {
                    let run = &runs[next_run];
                    let models = {
                        let mut cache = self.cache.lock().map_err(|_| ShunoError::Internal {
                            reason: "model cache mutex poisoned".into(),
                        })?;
                        if run.lang.eq_ignore_ascii_case("en") {
                            cache.get_en()?
                        } else {
                            cache.get_bn()?
                        }
                    };
                    self.check_cancelled()?;

                    let run_audio = build_run_audio(&audio, run);
                    let offset_ms =
                        ((run.pad_start as f64) * 1000.0 / (TARGET_SAMPLE_RATE as f64)).round()
                            as u32;
                    let audio_len_ms =
                        ((audio.len() as f64) * 1000.0 / (TARGET_SAMPLE_RATE as f64)).round()
                            as u32;

                    let mut words = transcribe_buffer(
                        &models,
                        &run.lang,
                        &run_audio,
                        offset_ms,
                        audio_len_ms,
                        &self.phrases,
                    )?;
                    collected.append(&mut words);

                    let done_runs = next_run + 1;
                    if done_runs < runs.len() {
                        let progress = 0.10 + 0.85 * (done_runs as f32 / runs.len() as f32);
                        *guard = JobState::SmartRuns {
                            audio,
                            runs,
                            next_run: done_runs,
                            collected,
                        };
                        return Ok(JobUpdate {
                            progress,
                            new_words: Vec::new(),
                            done: false,
                        });
                    }

                    // Final step: sort by time, clean, and return complete sorted list
                    collected.sort_by_key(|w| (w.start_ms, w.end_ms));
                    let final_words =
                        clean_words(collected, self.number_style, &self.replacements);
                    return Ok(JobUpdate {
                        progress: 1.0,
                        new_words: final_words,
                        done: true,
                    });
                }

                Ok(JobUpdate {
                    progress: 1.0,
                    new_words: Vec::new(),
                    done: true,
                })
            }

            JobState::FixedChunks {
                audio,
                code,
                model_path,
                ranges,
                next_range,
                mut collected,
            } => {
                if next_range < ranges.len() {
                    let (start, end) = ranges[next_range];
                    let models = {
                        let mut cache = self.cache.lock().map_err(|_| ShunoError::Internal {
                            reason: "model cache mutex poisoned".into(),
                        })?;
                        cache.get_fixed(&code, &model_path)?
                    };
                    self.check_cancelled()?;

                    let slice = normalize_utterance(&audio[start..end]);
                    let offset_ms =
                        ((start as f64) * 1000.0 / (TARGET_SAMPLE_RATE as f64)).round() as u32;
                    let audio_len_ms =
                        ((audio.len() as f64) * 1000.0 / (TARGET_SAMPLE_RATE as f64)).round()
                            as u32;

                    let mut words = transcribe_buffer(
                        &models,
                        &code,
                        &slice,
                        offset_ms,
                        audio_len_ms,
                        &self.phrases,
                    )?;
                    collected.append(&mut words);

                    let done_chunks = next_range + 1;
                    if done_chunks < ranges.len() {
                        let progress = 0.05 + 0.90 * (done_chunks as f32 / ranges.len() as f32);
                        *guard = JobState::FixedChunks {
                            audio,
                            code,
                            model_path,
                            ranges,
                            next_range: done_chunks,
                            collected,
                        };
                        return Ok(JobUpdate {
                            progress,
                            new_words: Vec::new(),
                            done: false,
                        });
                    }

                    collected.sort_by_key(|w| (w.start_ms, w.end_ms));
                    let final_words =
                        clean_words(collected, self.number_style, &self.replacements);
                    return Ok(JobUpdate {
                        progress: 1.0,
                        new_words: final_words,
                        done: true,
                    });
                }

                Ok(JobUpdate {
                    progress: 1.0,
                    new_words: Vec::new(),
                    done: true,
                })
            }

            JobState::Done => Ok(JobUpdate {
                progress: 1.0,
                new_words: Vec::new(),
                done: true,
            }),
        }
    }
}

fn transcribe_buffer(
    models: &tinyasr::Models,
    lang: &str,
    audio: &[f32],
    offset_ms: u32,
    audio_len_ms: u32,
    phrases: &[String],
) -> Result<Vec<WordOut>, ShunoError> {
    if audio.is_empty() {
        return Ok(Vec::new());
    }
    let mut tr =
        tinyasr::Transcription::new(models, lang, tinyasr::DEFAULT_BEAM).map_err(|e| {
            ShunoError::Internal {
                reason: format!("Transcription::new failed: {e}"),
            }
        })?;
    if !phrases.is_empty() {
        let refs: Vec<&str> = phrases.iter().map(String::as_str).collect();
        tr.set_context_phrases(&refs, tinyasr::DEFAULT_CONTEXT_SCORE);
    }

    // Feed in 1-second chunks so TinyASR's sliding window works cleanly
    for chunk in audio.chunks(TARGET_SAMPLE_RATE as usize) {
        tr.push(chunk);
    }
    tr.finish();

    let mut out = Vec::new();
    for piece in tr {
        for w in piece {
            let start_ms = offset_ms
                .saturating_add((w.start.max(0.0) * 1000.0).round() as u32)
                .min(audio_len_ms);
            let end_ms = offset_ms
                .saturating_add((w.end.max(0.0) * 1000.0).round() as u32)
                .min(audio_len_ms)
                .max(start_ms);
            out.push(WordOut {
                text: w.text,
                start_ms,
                end_ms,
                lang: lang.to_string(),
                no_space_before: w.join,
                paragraph_before: false,
            });
        }
    }
    Ok(out)
}

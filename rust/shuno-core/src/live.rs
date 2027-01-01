//! Live streaming speech recognition session running on a dedicated worker thread.
//!
//! `tinyasr::Session<'m>` borrows `&'m tinyasr::Models`. Keeping `Arc<Models>` owned
//! inside the worker thread avoids any `unsafe` self-referential struct while letting
//! Kotlin call `push()` and `finish()` synchronously across UniFFI.

use std::sync::mpsc::{self, Sender};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::Instant;

use crate::clean::{clean_words, join_words};
use crate::{LiveUpdate, NumberStyle, ShunoError, WordOut, cpu};

enum Cmd {
    Push(Vec<i16>, Sender<Result<LiveUpdate, ShunoError>>),
    Finish(Sender<Result<LiveUpdate, ShunoError>>),
}

pub struct LiveSession {
    tx: Mutex<Option<Sender<Cmd>>>,
}

impl LiveSession {
    pub(crate) fn spawn(
        models: Arc<tinyasr::Models>,
        lang: String,
        low_cpu: bool,
        phrases: Vec<String>,
        number_style: NumberStyle,
        replacements: Vec<(String, String)>,
    ) -> Result<Self, ShunoError> {
        let (cmd_tx, cmd_rx) = mpsc::channel::<Cmd>();
        let (init_tx, init_rx) = mpsc::channel::<Result<(), ShunoError>>();

        thread::Builder::new()
            .name("shuno-live".to_string())
            .spawn(move || {
                let _ = cpu::pin_to_big_cores();
                let t0 = Instant::now();
                let opt = tinyasr::Options {
                    clock: Some(Box::new(move || t0.elapsed().as_secs_f64())),
                    low_cpu,
                    ..Default::default()
                };

                let mut session = match tinyasr::Session::new(&models, &lang, opt) {
                    Ok(s) => s,
                    Err(e) => {
                        let _ = init_tx.send(Err(ShunoError::Internal {
                            reason: format!("Session::new failed: {e}"),
                        }));
                        return;
                    }
                };

                if !phrases.is_empty() {
                    let refs: Vec<&str> = phrases.iter().map(String::as_str).collect();
                    session.set_context_phrases(&refs, tinyasr::DEFAULT_CONTEXT_SCORE);
                }

                if init_tx.send(Ok(())).is_err() {
                    return;
                }

                let mut last_partial = String::new();

                while let Ok(cmd) = cmd_rx.recv() {
                    match cmd {
                        Cmd::Push(pcm16, reply) => {
                            let f32s: Vec<f32> =
                                pcm16.iter().map(|&s| (s as f32) / 32768.0).collect();
                            let events = session.push(&f32s);
                            let update = events_to_update(
                                events,
                                &lang,
                                number_style,
                                &replacements,
                                &mut last_partial,
                            );
                            let _ = reply.send(Ok(update));
                        }
                        Cmd::Finish(reply) => {
                            let events = session.finish();
                            last_partial.clear();
                            let update = events_to_update(
                                events,
                                &lang,
                                number_style,
                                &replacements,
                                &mut last_partial,
                            );
                            let _ = reply.send(Ok(update));
                            break;
                        }
                    }
                }
            })
            .map_err(|e| ShunoError::Internal {
                reason: format!("failed to spawn live worker thread: {e}"),
            })?;

        match init_rx.recv() {
            Ok(Ok(())) => Ok(Self {
                tx: Mutex::new(Some(cmd_tx)),
            }),
            Ok(Err(e)) => Err(e),
            Err(_) => Err(ShunoError::Internal {
                reason: "live worker exited during init".into(),
            }),
        }
    }

    pub fn push(&self, pcm16: Vec<i16>) -> Result<LiveUpdate, ShunoError> {
        let tx = {
            let guard = self.tx.lock().map_err(|_| ShunoError::Internal {
                reason: "live session mutex poisoned".into(),
            })?;
            guard.clone().ok_or(ShunoError::Cancelled)?
        };
        let (reply_tx, reply_rx) = mpsc::channel();
        tx.send(Cmd::Push(pcm16, reply_tx))
            .map_err(|_| ShunoError::Cancelled)?;
        reply_rx.recv().map_err(|_| ShunoError::Internal {
            reason: "live worker dropped reply".into(),
        })?
    }

    pub fn finish(&self) -> Result<LiveUpdate, ShunoError> {
        let tx = {
            let mut guard = self.tx.lock().map_err(|_| ShunoError::Internal {
                reason: "live session mutex poisoned".into(),
            })?;
            guard.take().ok_or(ShunoError::Cancelled)?
        };
        let (reply_tx, reply_rx) = mpsc::channel();
        tx.send(Cmd::Finish(reply_tx))
            .map_err(|_| ShunoError::Cancelled)?;
        reply_rx.recv().map_err(|_| ShunoError::Internal {
            reason: "live worker dropped finish reply".into(),
        })?
    }
}

fn events_to_update(
    events: Vec<tinyasr::Event>,
    lang: &str,
    number_style: NumberStyle,
    replacements: &[(String, String)],
    last_partial: &mut String,
) -> LiveUpdate {
    let mut committed: Vec<WordOut> = Vec::new();
    for ev in events {
        match ev {
            tinyasr::Event::Commit(words) | tinyasr::Event::Replace(words) => {
                for w in words {
                    committed.push(WordOut {
                        text: w.text,
                        start_ms: (w.start.max(0.0) * 1000.0).round() as u32,
                        end_ms: (w.end.max(0.0) * 1000.0).round() as u32,
                        lang: lang.to_string(),
                        no_space_before: w.join,
                        paragraph_before: false,
                    });
                }
            }
            tinyasr::Event::Partial { open, tail } => {
                let mut combined: Vec<WordOut> = Vec::with_capacity(open.len() + tail.len());
                for w in open.into_iter().chain(tail.into_iter()) {
                    combined.push(WordOut {
                        text: w.text,
                        start_ms: (w.start.max(0.0) * 1000.0).round() as u32,
                        end_ms: (w.end.max(0.0) * 1000.0).round() as u32,
                        lang: lang.to_string(),
                        no_space_before: w.join,
                        paragraph_before: false,
                    });
                }
                let cleaned = clean_words(combined, number_style, replacements);
                *last_partial = join_words(&cleaned);
            }
            tinyasr::Event::Eou { .. } => {}
        }
    }

    let cleaned_committed = clean_words(committed, number_style, replacements);
    LiveUpdate {
        committed: cleaned_committed,
        partial: last_partial.clone(),
    }
}

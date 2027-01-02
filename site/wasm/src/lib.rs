//! Minimal WebAssembly bridge for TinyASR in the browser (zero external JS/WASM deps).
//!
//! Runs inside a Web Worker on the Shuno landing page so users can try live
//! offline Bangla, English, and multilingual speech recognition right in their browser.

#![allow(static_mut_refs)]

extern crate alloc;

use alloc::string::String;
use alloc::vec::Vec;

use tinyasr::{Event, Files, Models, Session, Transcription, Word};

static mut LOADED_MODELS: Option<Models> = None;
static mut ACTIVE_SESSION: Option<Session<'static>> = None;
static mut OUTPUT_BUF: Vec<u8> = Vec::new();

#[unsafe(no_mangle)]
pub extern "C" fn wasm_alloc(len: usize) -> *mut u8 {
    let mut v = Vec::<u8>::with_capacity(len);
    let ptr = v.as_mut_ptr();
    core::mem::forget(v);
    ptr
}

#[unsafe(no_mangle)]
pub extern "C" fn wasm_dealloc(ptr: *mut u8, len: usize) {
    if !ptr.is_null() && len > 0 {
        unsafe {
            let _ = Vec::from_raw_parts(ptr, 0, len);
        }
    }
}

#[unsafe(no_mangle)]
pub extern "C" fn wasm_output_ptr() -> *const u8 {
    unsafe { OUTPUT_BUF.as_ptr() }
}

#[unsafe(no_mangle)]
pub extern "C" fn wasm_output_len() -> usize {
    unsafe { OUTPUT_BUF.len() }
}

fn set_output(s: &str) {
    unsafe {
        OUTPUT_BUF.clear();
        OUTPUT_BUF.extend_from_slice(s.as_bytes());
    }
}

#[unsafe(no_mangle)]
pub extern "C" fn wasm_version() -> u32 {
    tinyasr::version()
}

/// Load unpacked `.tzf` + `silero_vad.onnx` bytes into memory. Returns 0 on success, 1 on error.
#[unsafe(no_mangle)]
pub extern "C" fn wasm_load_models(
    asr_ptr: *const u8,
    asr_len: usize,
    vad_ptr: *const u8,
    vad_len: usize,
) -> i32 {
    unsafe {
        ACTIVE_SESSION = None;
        LOADED_MODELS = None;
        let asr = core::slice::from_raw_parts(asr_ptr, asr_len);
        let vad = core::slice::from_raw_parts(vad_ptr, vad_len);
        match Models::load(Files { asr, vad }) {
            Ok(m) => {
                LOADED_MODELS = Some(m);
                set_output("ok");
                0
            }
            Err(e) => {
                set_output(e);
                1
            }
        }
    }
}

/// Start a live streaming session for `lang` (UTF-8, e.g. "bn" or "en").
#[unsafe(no_mangle)]
pub extern "C" fn wasm_session_start(lang_ptr: *const u8, lang_len: usize) -> i32 {
    unsafe {
        ACTIVE_SESSION = None;
        let Some(models) = LOADED_MODELS.as_ref() else {
            set_output("Models not loaded");
            return 1;
        };
        let lang_bytes = core::slice::from_raw_parts(lang_ptr, lang_len);
        let lang = core::str::from_utf8(lang_bytes).unwrap_or("bn");
        match Session::new(models, lang, Default::default()) {
            Ok(s) => {
                ACTIVE_SESSION = Some(s);
                set_output("ok");
                0
            }
            Err(e) => {
                set_output(&e);
                1
            }
        }
    }
}

fn push_escaped_json(out: &mut String, s: &str) {
    out.push('"');
    for ch in s.chars() {
        match ch {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            c => out.push(c),
        }
    }
    out.push('"');
}

fn format_words_text(words: &[Word]) -> String {
    let mut out = String::new();
    for (i, w) in words.iter().enumerate() {
        if i > 0 && !w.join {
            out.push(' ');
        }
        out.push_str(&w.text);
    }
    out
}

fn serialize_events(events: &[Event]) -> String {
    let mut committed = String::new();
    let mut partial = String::new();
    let mut replaced = false;

    for ev in events {
        match ev {
            Event::Commit(words) => {
                let txt = format_words_text(words);
                if !txt.is_empty() {
                    if !committed.is_empty() {
                        committed.push(' ');
                    }
                    committed.push_str(&txt);
                }
            }
            Event::Replace(words) => {
                committed = format_words_text(words);
                replaced = true;
            }
            Event::Partial { open, tail } => {
                let mut p = format_words_text(open);
                let t = format_words_text(tail);
                if !t.is_empty() {
                    if !p.is_empty() {
                        p.push(' ');
                    }
                    p.push_str(&t);
                }
                partial = p;
            }
            Event::Eou { .. } => {}
        }
    }

    let mut json = String::from("{\"committed\":");
    push_escaped_json(&mut json, &committed);
    json.push_str(",\"partial\":");
    push_escaped_json(&mut json, &partial);
    json.push_str(",\"replace\":");
    json.push_str(if replaced { "true" } else { "false" });
    json.push('}');
    json
}

/// Push mono 16 kHz f32 PCM samples into the active live session.
#[unsafe(no_mangle)]
pub extern "C" fn wasm_session_push(pcm_ptr: *const f32, pcm_len: usize) -> i32 {
    unsafe {
        let Some(sess) = ACTIVE_SESSION.as_mut() else {
            set_output("{\"committed\":\"\",\"partial\":\"\",\"replace\":false}");
            return 1;
        };
        let pcm = core::slice::from_raw_parts(pcm_ptr, pcm_len);
        let events = sess.push(pcm);
        set_output(&serialize_events(&events));
        0
    }
}

/// Finish the active live session and flush final committed words.
#[unsafe(no_mangle)]
pub extern "C" fn wasm_session_finish() -> i32 {
    unsafe {
        let Some(mut sess) = ACTIVE_SESSION.take() else {
            set_output("{\"committed\":\"\",\"partial\":\"\",\"replace\":false}");
            return 1;
        };
        let events = sess.finish();
        set_output(&serialize_events(&events));
        0
    }
}

/// Transcribe a full mono 16 kHz f32 PCM audio clip in one call.
#[unsafe(no_mangle)]
pub extern "C" fn wasm_transcribe_file(
    lang_ptr: *const u8,
    lang_len: usize,
    pcm_ptr: *const f32,
    pcm_len: usize,
) -> i32 {
    unsafe {
        let Some(models) = LOADED_MODELS.as_ref() else {
            set_output("Models not loaded");
            return 1;
        };
        let lang_bytes = core::slice::from_raw_parts(lang_ptr, lang_len);
        let lang = core::str::from_utf8(lang_bytes).unwrap_or("bn");
        let pcm = core::slice::from_raw_parts(pcm_ptr, pcm_len);

        let mut tx = match Transcription::new(models, lang, tinyasr::DEFAULT_BEAM) {
            Ok(t) => t,
            Err(e) => {
                set_output(&e);
                return 1;
            }
        };
        for chunk in pcm.chunks(tinyasr::SAMPLE_RATE as usize) {
            tx.push(chunk);
        }
        tx.finish();
        let mut all_words = Vec::new();
        for chunk in tx {
            all_words.extend(chunk);
        }
        set_output(&format_words_text(&all_words));
        0
    }
}

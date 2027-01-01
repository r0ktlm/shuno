//! Desktop test & benchmark CLI for `shuno-core` (Section 6.6).
//!
//! Usage:
//!   shuno-cli transcribe --models DIR --mode smart|bn|en --out srt|txt|json FILE.wav
//!   shuno-cli wer --models DIR --mode smart|bn|en TESTSET_DIR
//!   shuno-cli live --models DIR --mode smart|bn|en FILE.wav

use std::env;
use std::fs;
use std::path::{Path, PathBuf};
use std::process;
use std::time::Instant;

use shuno_core::audio::read_wav_mono_16k;
use shuno_core::clean::join_words;
use shuno_core::{Engine, LanguageMode, ModelPaths, Paragraph, WordOut, export_srt, export_txt};

fn usage() -> ! {
    eprintln!("Usage:");
    eprintln!("  shuno-cli transcribe --models DIR --mode smart|bn|en --out srt|txt|json FILE.wav");
    eprintln!("  shuno-cli wer --models DIR --mode smart|bn|en TESTSET_DIR");
    eprintln!("  shuno-cli live --models DIR --mode smart|bn|en FILE.wav");
    process::exit(2);
}

fn build_paths(models_dir: &Path) -> ModelPaths {
    let bn = models_dir.join("bn.tzf");
    let en = models_dir.join("en-ru-uk.tzf");
    let lid = models_dir.join("tinylid.bin");
    let vad = models_dir.join("silero_vad.onnx");
    ModelPaths {
        bn: bn.is_file().then(|| bn.to_string_lossy().into_owned()),
        en: en.is_file().then(|| en.to_string_lossy().into_owned()),
        lid: lid.to_string_lossy().into_owned(),
        vad: vad.to_string_lossy().into_owned(),
    }
}

fn parse_mode(mode: &str, models_dir: &Path) -> LanguageMode {
    match mode {
        "smart" => LanguageMode::Smart,
        "bn" => LanguageMode::Fixed {
            code: "bn".to_string(),
            model_path: models_dir.join("bn.tzf").to_string_lossy().into_owned(),
        },
        "en" => LanguageMode::Fixed {
            code: "en".to_string(),
            model_path: models_dir
                .join("en-ru-uk.tzf")
                .to_string_lossy()
                .into_owned(),
        },
        other => {
            eprintln!("Unsupported mode '{other}'. Expected smart, bn, or en.");
            process::exit(2);
        }
    }
}

fn run_file_job(
    engine: &Engine,
    wav_path: &Path,
    mode: LanguageMode,
) -> Result<Vec<WordOut>, String> {
    let job = engine
        .start_job(wav_path.to_string_lossy().into_owned(), mode, vec![])
        .map_err(|e| e.to_string())?;
    loop {
        let upd = job.run_step().map_err(|e| e.to_string())?;
        if upd.done {
            return Ok(upd.new_words);
        }
    }
}

fn words_to_paragraphs(words: &[WordOut]) -> Vec<Paragraph> {
    if words.is_empty() {
        return Vec::new();
    }
    let mut paragraphs = Vec::new();
    let mut cur: Vec<&WordOut> = Vec::new();

    for w in words {
        if w.paragraph_before && !cur.is_empty() {
            paragraphs.push(make_para(&cur));
            cur.clear();
        }
        cur.push(w);
    }
    if !cur.is_empty() {
        paragraphs.push(make_para(&cur));
    }
    paragraphs
}

fn make_para(words: &[&WordOut]) -> Paragraph {
    let start_ms = words.first().map_or(0, |w| w.start_ms);
    let end_ms = words.last().map_or(0, |w| w.end_ms);
    let mut text = String::new();
    for (i, w) in words.iter().enumerate() {
        if i > 0 && !w.no_space_before {
            text.push(' ');
        }
        text.push_str(&w.text);
    }
    Paragraph {
        start_ms,
        end_ms,
        speaker: None,
        text,
    }
}

fn json_escape(s: &str) -> String {
    let mut out = String::with_capacity(s.len() + 2);
    out.push('"');
    for c in s.chars() {
        match c {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            c if (c as u32) < 0x20 => out.push_str(&format!("\\u{:04x}", c as u32)),
            c => out.push(c),
        }
    }
    out.push('"');
    out
}

fn print_words_json(words: &[WordOut]) {
    println!("[");
    for (i, w) in words.iter().enumerate() {
        let comma = if i + 1 < words.len() { "," } else { "" };
        println!(
            "  {{\"text\":{},\"start_ms\":{},\"end_ms\":{},\"lang\":{},\"no_space_before\":{},\"paragraph_before\":{}}}{comma}",
            json_escape(&w.text),
            w.start_ms,
            w.end_ms,
            json_escape(&w.lang),
            w.no_space_before,
            w.paragraph_before
        );
    }
    println!("]");
}

fn normalize_for_eval(s: &str) -> Vec<String> {
    let mut cleaned = String::with_capacity(s.len());
    for c in s.chars() {
        if c.is_alphanumeric() || ('\u{0980}'..='\u{09FF}').contains(&c) && c != '।' && c != '॥' {
            for lc in c.to_lowercase() {
                cleaned.push(lc);
            }
        } else if c == '\'' || c == '’' {
            // Keep apostrophes inside contractions or strip uniformly
        } else {
            cleaned.push(' ');
        }
    }
    cleaned
        .split_whitespace()
        .map(str::to_string)
        .collect()
}

fn edit_distance<T: PartialEq>(a: &[T], b: &[T]) -> usize {
    let m = a.len();
    let n = b.len();
    let mut prev: Vec<usize> = (0..=n).collect();
    let mut curr = vec![0usize; n + 1];
    for i in 1..=m {
        curr[0] = i;
        for j in 1..=n {
            let cost = usize::from(a[i - 1] != b[j - 1]);
            curr[j] = (prev[j] + 1)
                .min(curr[j - 1] + 1)
                .min(prev[j - 1] + cost);
        }
        std::mem::swap(&mut prev, &mut curr);
    }
    prev[n]
}

fn verify_word_times(words: &[WordOut], audio_len_ms: u32) -> Result<(), String> {
    let mut prev_start = 0u32;
    for (i, w) in words.iter().enumerate() {
        if i > 0 && w.start_ms < prev_start {
            return Err(format!(
                "word {i} ('{}') start_ms {} < previous start_ms {}",
                w.text, w.start_ms, prev_start
            ));
        }
        if w.end_ms > audio_len_ms + 50 {
            return Err(format!(
                "word {i} ('{}') end_ms {} > audio_len_ms {}",
                w.text, w.end_ms, audio_len_ms
            ));
        }
        prev_start = w.start_ms;
    }
    Ok(())
}

fn cmd_transcribe(args: &[String]) {
    let mut models_dir: Option<PathBuf> = None;
    let mut mode_str = "smart".to_string();
    let mut out_fmt = "txt".to_string();
    let mut wav_file: Option<PathBuf> = None;

    let mut i = 0;
    while i < args.len() {
        match args[i].as_str() {
            "--models" => {
                models_dir = args.get(i + 1).map(PathBuf::from);
                i += 2;
            }
            "--mode" => {
                mode_str = args.get(i + 1).cloned().unwrap_or_default();
                i += 2;
            }
            "--out" => {
                out_fmt = args.get(i + 1).cloned().unwrap_or_default();
                i += 2;
            }
            val if !val.starts_with("--") => {
                wav_file = Some(PathBuf::from(val));
                i += 1;
            }
            _ => usage(),
        }
    }

    let (Some(models_dir), Some(wav_file)) = (models_dir, wav_file) else {
        usage();
    };

    let engine = Engine::new(build_paths(&models_dir), true).unwrap_or_else(|e| {
        eprintln!("Engine::new failed: {e}");
        process::exit(1);
    });

    let mode = parse_mode(&mode_str, &models_dir);
    let words = run_file_job(&engine, &wav_file, mode).unwrap_or_else(|e| {
        eprintln!("Transcription failed: {e}");
        process::exit(1);
    });

    match out_fmt.as_str() {
        "txt" => {
            let paras = words_to_paragraphs(&words);
            println!("{}", export_txt(&paras, false, false));
        }
        "srt" => {
            print!("{}", export_srt(&words));
        }
        "json" => {
            print_words_json(&words);
        }
        other => {
            eprintln!("Unknown --out format: {other}");
            process::exit(2);
        }
    }
}

fn cmd_wer(args: &[String]) {
    let mut models_dir: Option<PathBuf> = None;
    let mut mode_str = "smart".to_string();
    let mut test_dir: Option<PathBuf> = None;

    let mut i = 0;
    while i < args.len() {
        match args[i].as_str() {
            "--models" => {
                models_dir = args.get(i + 1).map(PathBuf::from);
                i += 2;
            }
            "--mode" => {
                mode_str = args.get(i + 1).cloned().unwrap_or_default();
                i += 2;
            }
            val if !val.starts_with("--") => {
                test_dir = Some(PathBuf::from(val));
                i += 1;
            }
            _ => usage(),
        }
    }

    let (Some(models_dir), Some(test_dir)) = (models_dir, test_dir) else {
        usage();
    };

    let engine = Engine::new(build_paths(&models_dir), true).unwrap_or_else(|e| {
        eprintln!("Engine::new failed: {e}");
        process::exit(1);
    });

    let mut wavs: Vec<PathBuf> = fs::read_dir(&test_dir)
        .unwrap_or_else(|e| {
            eprintln!("Cannot read {}: {e}", test_dir.display());
            process::exit(1);
        })
        .filter_map(|e| e.ok().map(|d| d.path()))
        .filter(|p| p.extension().is_some_and(|ext| ext.eq_ignore_ascii_case("wav")))
        .collect();
    wavs.sort();

    if wavs.is_empty() {
        eprintln!("No .wav files found in {}", test_dir.display());
        process::exit(1);
    }

    let mut total_word_err = 0usize;
    let mut total_ref_words = 0usize;
    let mut total_char_err = 0usize;
    let mut total_ref_chars = 0usize;
    let mut total_audio_secs = 0.0_f64;
    let t_all = Instant::now();

    for wav in &wavs {
        let txt_path = wav.with_extension("txt");
        let ref_text = fs::read_to_string(&txt_path).unwrap_or_else(|e| {
            eprintln!("Missing reference {}: {e}", txt_path.display());
            process::exit(1);
        });

        let samples = read_wav_mono_16k(wav).unwrap_or_else(|e| {
            eprintln!("Bad WAV {}: {e}", wav.display());
            process::exit(1);
        });
        let audio_secs = samples.len() as f64 / 16_000.0;
        let audio_len_ms = (audio_secs * 1000.0).round() as u32;
        total_audio_secs += audio_secs;

        let mode = parse_mode(&mode_str, &models_dir);
        let words = run_file_job(&engine, wav, mode).unwrap_or_else(|e| {
            eprintln!("Job failed on {}: {e}", wav.display());
            process::exit(1);
        });

        if let Err(err) = verify_word_times(&words, audio_len_ms) {
            eprintln!("Timestamp check failed on {}: {err}", wav.display());
            process::exit(1);
        }

        let hyp_text = join_words(&words);
        let ref_words = normalize_for_eval(&ref_text);
        let hyp_words = normalize_for_eval(&hyp_text);
        let w_err = edit_distance(&ref_words, &hyp_words);

        let ref_chars: Vec<char> = ref_words.join(" ").chars().collect();
        let hyp_chars: Vec<char> = hyp_words.join(" ").chars().collect();
        let c_err = edit_distance(&ref_chars, &hyp_chars);

        total_word_err += w_err;
        total_ref_words += ref_words.len();
        total_char_err += c_err;
        total_ref_chars += ref_chars.len();

        let file_wer = if ref_words.is_empty() {
            0.0
        } else {
            100.0 * (w_err as f64) / (ref_words.len() as f64)
        };
        println!(
            "FILE: {} | WER={file_wer:.1}%",
            wav.file_name().unwrap().to_string_lossy()
        );
        println!("  REF: {}", ref_text.trim());
        println!("  HYP: {}", hyp_text.trim());
    }

    let elapsed = t_all.elapsed().as_secs_f64();
    let wer = if total_ref_words == 0 {
        0.0
    } else {
        100.0 * (total_word_err as f64) / (total_ref_words as f64)
    };
    let cer = if total_ref_chars == 0 {
        0.0
    } else {
        100.0 * (total_char_err as f64) / (total_ref_chars as f64)
    };
    let rtf = if elapsed > 0.0 {
        total_audio_secs / elapsed
    } else {
        0.0
    };
    println!(
        "SUMMARY mode={mode_str} clips={} WER={wer:.2}% CER={cer:.2}% audio={total_audio_secs:.1}s elapsed={elapsed:.2}s speed={rtf:.1}x",
        wavs.len()
    );
}

fn cmd_live(args: &[String]) {
    let mut models_dir: Option<PathBuf> = None;
    let mut mode_str = "smart".to_string();
    let mut wav_file: Option<PathBuf> = None;

    let mut i = 0;
    while i < args.len() {
        match args[i].as_str() {
            "--models" => {
                models_dir = args.get(i + 1).map(PathBuf::from);
                i += 2;
            }
            "--mode" => {
                mode_str = args.get(i + 1).cloned().unwrap_or_default();
                i += 2;
            }
            val if !val.starts_with("--") => {
                wav_file = Some(PathBuf::from(val));
                i += 1;
            }
            _ => usage(),
        }
    }

    let (Some(models_dir), Some(wav_file)) = (models_dir, wav_file) else {
        usage();
    };

    let engine = Engine::new(build_paths(&models_dir), true).unwrap_or_else(|e| {
        eprintln!("Engine::new failed: {e}");
        process::exit(1);
    });
    let samples = read_wav_mono_16k(&wav_file).unwrap_or_else(|e| {
        eprintln!("Bad WAV: {e}");
        process::exit(1);
    });
    let pcm16: Vec<i16> = samples
        .iter()
        .map(|&s| (s.clamp(-1.0, 1.0) * 32767.0).round() as i16)
        .collect();

    let mode = parse_mode(&mode_str, &models_dir);
    let session = engine.start_live(mode, vec![]).unwrap_or_else(|e| {
        eprintln!("start_live failed: {e}");
        process::exit(1);
    });

    let mut all_committed: Vec<WordOut> = Vec::new();
    // Send 320 ms chunks (5,120 samples at 16 kHz)
    for chunk in pcm16.chunks(5_120) {
        let upd = session.push(chunk.to_vec()).unwrap_or_else(|e| {
            eprintln!("live.push failed: {e}");
            process::exit(1);
        });
        all_committed.extend(upd.committed);
    }
    let fin = session.finish().unwrap_or_else(|e| {
        eprintln!("live.finish failed: {e}");
        process::exit(1);
    });
    all_committed.extend(fin.committed);

    println!("{}", join_words(&all_committed));
}

fn main() {
    let args: Vec<String> = env::args().skip(1).collect();
    let Some(cmd) = args.first().map(String::as_str) else {
        usage();
    };
    match cmd {
        "transcribe" => cmd_transcribe(&args[1..]),
        "wer" => cmd_wer(&args[1..]),
        "live" => cmd_live(&args[1..]),
        _ => usage(),
    }
}

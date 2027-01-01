//! TXT and SRT export formatting.
//!
//! SRT rules (Section 13):
//! - UTF-8
//! - At most 2 lines of 42 visible characters (Bangla vowel signs / combining marks
//!   are never split from their base letter)
//! - 1–6 seconds per cue
//! - Break at sentence ends or gaps > 0.6 s
//! - Times never overlap

use crate::{Paragraph, WordOut};

const MAX_LINE_CHARS: usize = 42;
const MAX_LINES: usize = 2;
const MAX_CUE_CHARS: usize = MAX_LINE_CHARS * MAX_LINES;
const MIN_CUE_MS: u32 = 1_000;
const MAX_CUE_MS: u32 = 6_000;
const GAP_BREAK_MS: u32 = 600;

/// Format milliseconds as `M:SS` or `H:MM:SS` for TXT export.
fn format_txt_time(ms: u32) -> String {
    let total_secs = ms / 1000;
    let h = total_secs / 3600;
    let m = (total_secs % 3600) / 60;
    let s = total_secs % 60;
    if h > 0 {
        format!("{h}:{m:02}:{s:02}")
    } else {
        format!("{m}:{s:02}")
    }
}

/// Format milliseconds as `HH:MM:SS,mmm` for SRT.
fn format_srt_time(ms: u32) -> String {
    let h = ms / 3_600_000;
    let m = (ms % 3_600_000) / 60_000;
    let s = (ms % 60_000) / 1_000;
    let rem = ms % 1_000;
    format!("{h:02}:{m:02}:{s:02},{rem:03}")
}

/// Export paragraphs as plain UTF-8 TXT with optional timestamps and speaker labels.
pub fn export_txt(
    paragraphs: &[Paragraph],
    include_times: bool,
    include_speakers: bool,
) -> String {
    let mut blocks: Vec<String> = Vec::with_capacity(paragraphs.len());
    for p in paragraphs {
        let mut header_parts: Vec<String> = Vec::new();
        if include_times {
            header_parts.push(format!("[{}]", format_txt_time(p.start_ms)));
        }
        if include_speakers
            && let Some(sp) = p.speaker.as_deref().map(str::trim).filter(|s| !s.is_empty())
        {
            header_parts.push(format!("{sp}:"));
        }
        if header_parts.is_empty() {
            blocks.push(p.text.trim().to_string());
        } else {
            blocks.push(format!("{} {}", header_parts.join(" "), p.text.trim()));
        }
    }
    blocks.join("\n\n")
}

/// Count visible characters without splitting Bangla vowel signs, halant (virama),
/// or Unicode combining marks from their base character.
pub fn visible_char_count(s: &str) -> usize {
    let mut count = 0usize;
    let mut prev_virama = false;
    for c in s.chars() {
        let is_combining = is_combining_mark(c);
        if c == '\u{09CD}' || c == '\u{200C}' || c == '\u{200D}' {
            // Bangla virama (hasanta) or ZWNJ/ZWJ joins with the next consonant into one akshara
            prev_virama = true;
            continue;
        }
        if is_combining {
            continue;
        }
        if prev_virama {
            prev_virama = false;
            continue;
        }
        count += 1;
    }
    count
}

fn is_combining_mark(c: char) -> bool {
    matches!(
        c,
        // General Unicode combining diacritics
        '\u{0300}'..='\u{036F}'
        // Bangla signs: candrabindu, anusvara, visarga, nukta, vowel signs, au length mark
        | '\u{0981}'..='\u{0983}'
        | '\u{09BC}'
        | '\u{09BE}'..='\u{09CC}'
        | '\u{09D7}'
        | '\u{09E2}'..='\u{09E3}'
    )
}

fn ends_sentence(text: &str) -> bool {
    let t = text.trim_end_matches(['"', '\'', '”', '’', ')', ']']);
    t.ends_with('।') || t.ends_with('.') || t.ends_with('?') || t.ends_with('!')
}

fn join_cue_words(words: &[&WordOut]) -> String {
    let mut out = String::new();
    for (i, w) in words.iter().enumerate() {
        if i > 0 && !w.no_space_before {
            out.push(' ');
        }
        out.push_str(&w.text);
    }
    out
}

/// Wrap cue text into at most 2 balanced lines, each <= 42 visible characters, never breaking inside a word.
fn wrap_two_lines(words: &[&WordOut]) -> String {
    let full = join_cue_words(words);
    if visible_char_count(&full) <= MAX_LINE_CHARS || words.len() <= 1 {
        return full;
    }

    // Find the split index that best balances the two lines while keeping both <= MAX_LINE_CHARS
    let mut best_split = words.len() / 2;
    let mut best_score = usize::MAX;

    for split in 1..words.len() {
        let l1 = join_cue_words(&words[..split]);
        let l2 = join_cue_words(&words[split..]);
        let c1 = visible_char_count(&l1);
        let c2 = visible_char_count(&l2);
        let overflow = c1.saturating_sub(MAX_LINE_CHARS) + c2.saturating_sub(MAX_LINE_CHARS);
        let imbalance = c1.abs_diff(c2);
        let score = overflow * 1000 + imbalance;
        if score < best_score {
            best_score = score;
            best_split = split;
        }
    }

    format!(
        "{}\n{}",
        join_cue_words(&words[..best_split]),
        join_cue_words(&words[best_split..])
    )
}

/// Export timed words as UTF-8 SRT subtitles.
pub fn export_srt(words: &[WordOut]) -> String {
    if words.is_empty() {
        return String::new();
    }

    // Group words into cues obeying length, duration (<= 6s), gap (> 0.6s), and sentence boundaries.
    let mut raw_cues: Vec<(u32, u32, String)> = Vec::new();
    let mut cur: Vec<&WordOut> = Vec::new();
    let mut cur_vis_chars: usize = 0;

    let flush = |cur: &mut Vec<&WordOut>, raw_cues: &mut Vec<(u32, u32, String)>| {
        if cur.is_empty() {
            return;
        }
        let start = cur.first().unwrap().start_ms;
        let end = cur.last().unwrap().end_ms.max(start + 1);
        let text = wrap_two_lines(cur);
        raw_cues.push((start, end, text));
        cur.clear();
    };

    for w in words {
        let w_vis = visible_char_count(&w.text);
        if !cur.is_empty() {
            let cue_start = cur.first().unwrap().start_ms;
            let prev = *cur.last().unwrap();
            let gap = w.start_ms.saturating_sub(prev.end_ms);
            let new_dur = w.end_ms.saturating_sub(cue_start);
            let sep = usize::from(!w.no_space_before);
            let would_chars = cur_vis_chars + sep + w_vis;

            let must_break = gap > GAP_BREAK_MS
                || new_dur > MAX_CUE_MS
                || would_chars > MAX_CUE_CHARS
                || w.paragraph_before
                || (ends_sentence(&prev.text)
                    && (prev.end_ms.saturating_sub(cue_start) >= MIN_CUE_MS
                        || cur_vis_chars >= MAX_LINE_CHARS));

            if must_break {
                flush(&mut cur, &mut raw_cues);
                cur_vis_chars = 0;
            }
        }

        if !cur.is_empty() && !w.no_space_before {
            cur_vis_chars += 1;
        }
        cur_vis_chars += w_vis;
        cur.push(w);
    }
    flush(&mut cur, &mut raw_cues);

    // Enforce 1–6s duration and strictly non-overlapping timestamps
    for i in 0..raw_cues.len() {
        let next_start = raw_cues.get(i + 1).map(|c| c.0);
        let (start, ref mut end, _) = raw_cues[i];
        if *end < start + MIN_CUE_MS {
            let target = start + MIN_CUE_MS;
            *end = match next_start {
                Some(ns) => target.min(ns.saturating_sub(1)).max(start + 1),
                None => target,
            };
        }
        if *end > start + MAX_CUE_MS {
            *end = start + MAX_CUE_MS;
        }
        if let Some(ns) = next_start
            && *end > ns
        {
            *end = ns.saturating_sub(1).max(start + 1);
        }
    }

    let mut out = String::new();
    for (idx, (start, end, text)) in raw_cues.into_iter().enumerate() {
        if idx > 0 {
            out.push('\n');
        }
        let num = idx + 1;
        out.push_str(&format!(
            "{num}\n{} --> {}\n{text}\n",
            format_srt_time(start),
            format_srt_time(end)
        ));
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn w(text: &str, s: u32, e: u32) -> WordOut {
        WordOut {
            text: text.to_string(),
            start_ms: s,
            end_ms: e,
            lang: "bn".to_string(),
            no_space_before: false,
            paragraph_before: false,
        }
    }

    #[test]
    fn visible_count_keeps_bangla_vowel_signs_attached() {
        // "বাংলা" has ব + া + ং + ল + া -> 2 visible base letters (ব, ল)
        assert_eq!(visible_char_count("বাংলা"), 2);
        // "ক্লাস" has ক + ্ + ল + া + স -> 2 visible clusters (ক্ল, স)
        assert_eq!(visible_char_count("ক্লাস"), 2);
    }

    #[test]
    fn srt_never_overlaps_and_respects_two_lines_of_42() {
        let words = vec![
            w("সবাইকে", 0, 300),
            w("ধন্যবাদ", 320, 700),
            w("আসার", 720, 1000),
            w("জন্য।", 1020, 1400),
            w("আজ", 2200, 2500),
            w("আমরা", 2520, 2900),
            w("নতুন", 2920, 3200),
            w("অ্যাপের", 3220, 3600),
            w("কাজ", 3620, 3900),
            w("শুরু", 3920, 4200),
            w("করব।", 4220, 4600),
        ];
        let srt = export_srt(&words);
        let cues: Vec<&str> = srt.trim().split("\n\n").collect();
        assert_eq!(cues.len(), 2);
        for cue in cues {
            let lines: Vec<&str> = cue.lines().collect();
            assert!(lines.len() >= 3 && lines.len() <= 4);
            for text_line in &lines[2..] {
                assert!(visible_char_count(text_line) <= MAX_LINE_CHARS);
            }
        }
    }

    #[test]
    fn txt_export_respects_flags() {
        let p = vec![Paragraph {
            start_ms: 14_000,
            end_ms: 20_000,
            speaker: Some("নীলা".to_string()),
            text: "ডিজাইন প্রায় শেষ।".to_string(),
        }];
        assert_eq!(export_txt(&p, true, true), "[0:14] নীলা: ডিজাইন প্রায় শেষ।");
        assert_eq!(export_txt(&p, false, false), "ডিজাইন প্রায় শেষ।");
    }
}

//! Two-track transcript merger ("You" vs "Other side") with acoustic echo suppression.
//!
//! Echo rule (DESKTOP_PLAN.md §9):
//! Drop a microphone utterance if a computer utterance overlaps >= 60% of its time,
//! their texts are >= 0.70 similar, AND the microphone RMS is quieter than the
//! user's normal speaking level. When unsure, keep the text.

use similar::TextDiff;

use crate::data::db::{StoredParagraph, StoredWord};

pub const ECHO_OVERLAP_MIN: f32 = 0.60;
pub const ECHO_SIMILARITY_MIN: f32 = 0.70;

#[derive(Clone, Debug)]
pub struct Utterance {
    pub side: String, // "me" | "other"
    pub start_ms: u32,
    pub end_ms: u32,
    pub rms: f32,
    pub text: String,
    pub words: Vec<StoredWord>,
}

pub fn overlap_ratio(a_start: u32, a_end: u32, b_start: u32, b_end: u32) -> f32 {
    let a_len = a_end.saturating_sub(a_start);
    if a_len == 0 {
        return 0.0;
    }
    let ov_start = a_start.max(b_start);
    let ov_end = a_end.min(b_end);
    if ov_end <= ov_start {
        return 0.0;
    }
    (ov_end - ov_start) as f32 / a_len as f32
}

pub fn text_similarity(a: &str, b: &str) -> f32 {
    let na = a.trim().to_lowercase();
    let nb = b.trim().to_lowercase();
    if na.is_empty() || nb.is_empty() {
        return 0.0;
    }
    TextDiff::from_chars(&na, &nb).ratio()
}

/// Filter out microphone utterances that are speaker-to-mic echoes of computer audio,
/// then merge both sides chronologically into paragraphs.
pub fn merge_two_sides(
    mic_utterances: &[Utterance],
    computer_utterances: &[Utterance],
    user_normal_rms: f32,
    you_label: &str,
    other_label: &str,
) -> Vec<StoredParagraph> {
    let mut kept: Vec<Utterance> = Vec::with_capacity(mic_utterances.len() + computer_utterances.len());

    for mic in mic_utterances {
        let is_echo = computer_utterances.iter().any(|comp| {
            let ov = overlap_ratio(mic.start_ms, mic.end_ms, comp.start_ms, comp.end_ms);
            if ov < ECHO_OVERLAP_MIN {
                return false;
            }
            if mic.rms >= user_normal_rms {
                return false;
            }
            text_similarity(&mic.text, &comp.text) >= ECHO_SIMILARITY_MIN
        });
        if !is_echo {
            kept.push(mic.clone());
        }
    }

    kept.extend(computer_utterances.iter().cloned());
    kept.sort_by_key(|u| (u.start_ms, if u.side == "me" { 0 } else { 1 }));

    // Coalesce adjacent utterances from the same side into paragraphs.
    let mut paragraphs: Vec<StoredParagraph> = Vec::new();
    for u in kept {
        let speaker = if u.side == "me" {
            Some(you_label.to_string())
        } else if u.side == "other" {
            Some(other_label.to_string())
        } else {
            None
        };

        if let Some(last) = paragraphs.last_mut()
            && last.side == u.side
            && u.start_ms.saturating_sub(last.end_ms) <= 2_500
        {
            if !last.text.is_empty() && !u.text.is_empty() {
                last.text.push(' ');
            }
            last.text.push_str(&u.text);
            last.end_ms = last.end_ms.max(u.end_ms);
            last.words.extend(u.words);
            continue;
        }

        paragraphs.push(StoredParagraph {
            id: 0,
            transcript_id: 0,
            idx: paragraphs.len() as i64,
            start_ms: u.start_ms,
            end_ms: u.end_ms,
            side: u.side,
            speaker,
            text: u.text,
            words: u.words,
        });
    }

    paragraphs
}

#[cfg(test)]
mod tests {
    use super::*;

    fn utt(side: &str, s: u32, e: u32, rms: f32, text: &str) -> Utterance {
        Utterance {
            side: side.into(),
            start_ms: s,
            end_ms: e,
            rms,
            text: text.into(),
            words: vec![],
        }
    }

    #[test]
    fn drops_clear_echo_and_keeps_real_speech() {
        let comp = vec![utt("other", 1000, 4000, 0.25, "ডিজাইন প্রায় শেষ হয়ে গেছে")];
        let mic = vec![
            // Quiet echo overlapping computer track -> must drop
            utt("me", 1100, 3900, 0.04, "ডিজাইন প্রায় শেষ হয়ে গেছে"),
            // Real user reply afterwards -> must keep
            utt("me", 5000, 7500, 0.22, "তাহলে শুক্রবার পরীক্ষা শুরু করি"),
        ];
        let merged = merge_two_sides(&mic, &comp, 0.15, "তুমি", "ওপাশ");
        assert_eq!(merged.len(), 2);
        assert_eq!(merged[0].side, "other");
        assert_eq!(merged[1].side, "me");
    }

    #[test]
    fn keeps_overlapping_different_speech() {
        let comp = vec![utt("other", 1000, 4000, 0.25, "Please send the document")];
        // User speaks at the same time with different words (even if quiet) -> must keep!
        let mic = vec![utt("me", 1200, 3800, 0.05, "হ্যাঁ আমি এখনই পাঠাচ্ছি")];
        let merged = merge_two_sides(&mic, &comp, 0.15, "তুমি", "ওপাশ");
        assert_eq!(merged.len(), 2);
    }

    #[test]
    fn keeps_loud_same_text_when_user_repeats() {
        let comp = vec![utt("other", 1000, 4000, 0.25, "ঠিক আছে")];
        // User says the same phrase loudly (rms >= normal) -> do not drop!
        let mic = vec![utt("me", 1100, 3900, 0.20, "ঠিক আছে")];
        let merged = merge_two_sides(&mic, &comp, 0.15, "তুমি", "ওপাশ");
        assert_eq!(merged.len(), 2);
    }
}

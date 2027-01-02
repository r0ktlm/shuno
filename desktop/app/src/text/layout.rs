//! Transcript word layout, hit-testing, and edit-time preservation.
//!
//! Splits paragraphs at whitespace only (never breaking Bangla conjunct shaping),
//! falling back to grapheme clusters only when a single token exceeds column width.

use similar::{ChangeTag, TextDiff};
use unicode_segmentation::UnicodeSegmentation;

use crate::data::db::StoredWord;

#[derive(Clone, Debug)]
pub struct PositionedWord {
    pub word_index: usize,
    pub text: String,
    pub x: f32,
    pub y: f32,
    pub width: f32,
    pub height: f32,
    pub start_ms: u32,
    pub end_ms: u32,
}

#[derive(Clone, Debug)]
pub struct LaidOutLine {
    pub y: f32,
    pub words: Vec<PositionedWord>,
}

/// Lay out words into lines up to `max_width` using a caller-supplied width estimator.
pub fn layout_paragraph<F>(
    words: &[StoredWord],
    max_width: f32,
    line_height: f32,
    space_width: f32,
    mut measure: F,
) -> Vec<LaidOutLine>
where
    F: FnMut(&str) -> f32,
{
    let mut lines: Vec<LaidOutLine> = Vec::new();
    let mut cur_line = LaidOutLine {
        y: 0.0,
        words: Vec::new(),
    };
    let mut x = 0.0f32;
    let mut y = 0.0f32;

    for (idx, w) in words.iter().enumerate() {
        let gap = if cur_line.words.is_empty() || w.no_space_before {
            0.0
        } else {
            space_width
        };
        let mut word_w = measure(&w.text);

        // If a single word is wider than max_width, break cleanly at grapheme boundaries.
        if word_w > max_width && max_width > 20.0 {
            if !cur_line.words.is_empty() {
                lines.push(cur_line);
                y += line_height;
                cur_line = LaidOutLine {
                    y,
                    words: Vec::new(),
                };
                x = 0.0;
            }
            let mut chunk = String::new();
            for g in w.text.graphemes(true) {
                let candidate = format!("{chunk}{g}");
                if !chunk.is_empty() && measure(&candidate) > max_width {
                    let cw = measure(&chunk);
                    cur_line.words.push(PositionedWord {
                        word_index: idx,
                        text: chunk,
                        x,
                        y,
                        width: cw,
                        height: line_height,
                        start_ms: w.start_ms,
                        end_ms: w.end_ms,
                    });
                    lines.push(cur_line);
                    y += line_height;
                    cur_line = LaidOutLine {
                        y,
                        words: Vec::new(),
                    };
                    x = 0.0;
                    chunk = g.to_string();
                } else {
                    chunk = candidate;
                }
            }
            if !chunk.is_empty() {
                word_w = measure(&chunk);
                cur_line.words.push(PositionedWord {
                    word_index: idx,
                    text: chunk,
                    x,
                    y,
                    width: word_w,
                    height: line_height,
                    start_ms: w.start_ms,
                    end_ms: w.end_ms,
                });
                x += word_w;
            }
            continue;
        }

        if !cur_line.words.is_empty() && x + gap + word_w > max_width {
            lines.push(cur_line);
            y += line_height;
            cur_line = LaidOutLine {
                y,
                words: Vec::new(),
            };
            x = 0.0;
        } else {
            x += gap;
        }

        cur_line.words.push(PositionedWord {
            word_index: idx,
            text: w.text.clone(),
            x,
            y,
            width: word_w,
            height: line_height,
            start_ms: w.start_ms,
            end_ms: w.end_ms,
        });
        x += word_w;
    }

    if !cur_line.words.is_empty() {
        lines.push(cur_line);
    }
    lines
}

/// Hit-test a click position `(px, py)` against laid-out lines.
pub fn hit_test_word(lines: &[LaidOutLine], px: f32, py: f32) -> Option<usize> {
    for line in lines {
        for w in &line.words {
            if px >= w.x && px <= w.x + w.width && py >= w.y && py <= w.y + w.height {
                return Some(w.word_index);
            }
        }
    }
    None
}

/// Preserve timestamps of unchanged words after inline paragraph editing,
/// distributing gaps evenly across newly inserted words.
pub fn preserve_word_times(old_words: &[StoredWord], new_text: &str) -> Vec<StoredWord> {
    let new_tokens: Vec<&str> = new_text.split_whitespace().collect();
    if new_tokens.is_empty() {
        return Vec::new();
    }
    if old_words.is_empty() {
        return new_tokens
            .into_iter()
            .map(|t| StoredWord {
                text: t.to_string(),
                start_ms: 0,
                end_ms: 0,
                lang: "bn".into(),
                side: "none".into(),
                no_space_before: false,
            })
            .collect();
    }

    let old_tokens: Vec<&str> = old_words.iter().map(|w| w.text.as_str()).collect();
    let diff = TextDiff::from_slices(&old_tokens, &new_tokens);

    let default_lang = old_words[0].lang.clone();
    let default_side = old_words[0].side.clone();
    let para_start = old_words.first().map(|w| w.start_ms).unwrap_or(0);
    let para_end = old_words.last().map(|w| w.end_ms).unwrap_or(para_start);

    // Map each new token to an optional matched old word.
    let mut mapped: Vec<Option<StoredWord>> = Vec::with_capacity(new_tokens.len());
    for change in diff.iter_all_changes() {
        match change.tag() {
            ChangeTag::Equal => {
                if let Some(old_i) = change.old_index() {
                    mapped.push(Some(old_words[old_i].clone()));
                }
            }
            ChangeTag::Insert => {
                mapped.push(None);
            }
            ChangeTag::Delete => {}
        }
    }

    let mut out = Vec::with_capacity(new_tokens.len());
    let mut i = 0;
    while i < new_tokens.len() {
        if let Some(Some(w)) = mapped.get(i) {
            out.push(w.clone());
            i += 1;
            continue;
        }
        // Contiguous run of inserted words `i..j`.
        let mut j = i;
        while j < new_tokens.len() && mapped.get(j).and_then(|o| o.as_ref()).is_none() {
            j += 1;
        }
        let gap_start = if i > 0 {
            out.last().map(|w| w.end_ms).unwrap_or(para_start)
        } else {
            para_start
        };
        let gap_end = mapped
            .get(j)
            .and_then(|o| o.as_ref())
            .map(|w| w.start_ms)
            .unwrap_or(para_end)
            .max(gap_start);
        let count = (j - i) as u32;
        let span = gap_end.saturating_sub(gap_start);
        for (k, tok) in new_tokens[i..j].iter().enumerate() {
            let s = gap_start + (span * k as u32) / count;
            let e = gap_start + (span * (k as u32 + 1)) / count;
            out.push(StoredWord {
                text: (*tok).to_string(),
                start_ms: s,
                end_ms: e,
                lang: default_lang.clone(),
                side: default_side.clone(),
                no_space_before: false,
            });
        }
        i = j;
    }

    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn mk(text: &str, start_ms: u32, end_ms: u32) -> StoredWord {
        StoredWord {
            text: text.into(),
            start_ms,
            end_ms,
            lang: "bn".into(),
            side: "me".into(),
            no_space_before: false,
        }
    }

    #[test]
    fn bangla_conjuncts_and_hit_test() {
        let words = vec![
            mk("ক্ষমা", 0, 500),
            mk("স্ত্রী", 500, 1000),
            mk("সূর্য", 1000, 1500),
            mk("English", 1500, 2000),
        ];
        let lines = layout_paragraph(&words, 120.0, 28.0, 6.0, |s| s.graphemes(true).count() as f32 * 14.0);
        assert!(!lines.is_empty());
        let first = &lines[0].words[0];
        assert_eq!(hit_test_word(&lines, first.x + 2.0, first.y + 4.0), Some(0));
    }

    #[test]
    fn edit_preserves_unchanged_timestamps() {
        let old = vec![
            mk("আজ", 0, 300),
            mk("আবহাওয়া", 300, 900),
            mk("সুন্দর", 900, 1500),
        ];
        let updated = preserve_word_times(&old, "আজকের আবহাওয়া খুব সুন্দর");
        assert_eq!(updated.len(), 4);
        assert_eq!(updated[1].text, "আবহাওয়া");
        assert_eq!(updated[1].start_ms, 300);
        assert_eq!(updated[1].end_ms, 900);
        assert_eq!(updated[3].text, "সুন্দর");
        assert_eq!(updated[3].start_ms, 900);
    }
}

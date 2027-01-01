//! Text cleaning, punctuation normalization, paragraphing, digits, and whole-word replacements.

use crate::{NumberStyle, WordOut};

/// Pause duration (ms) that starts a new paragraph.
pub const PARAGRAPH_PAUSE_MS: u32 = 1_500;
/// Character count after which the next sentence end starts a new paragraph.
pub const PARAGRAPH_CHAR_LIMIT: usize = 350;

fn is_bangla_letter(c: char) -> bool {
    ('\u{0980}'..='\u{09FF}').contains(&c)
        && c != '।'
        && c != '॥'
        && !('\u{09E6}'..='\u{09EF}').contains(&c)
}

fn is_no_space_before_punct(c: char) -> bool {
    matches!(c, '।' | ',' | '?' | '!' | '.' | ':' | ';')
}

fn is_sentence_end(s: &str) -> bool {
    let trimmed = s.trim_end_matches(['"', '\'', '”', '’', ')', ']']);
    trimmed.ends_with('।')
        || trimmed.ends_with('?')
        || trimmed.ends_with('!')
        || (trimmed.ends_with('.') && !trimmed.ends_with("..."))
}

/// Convert digits according to the user's `NumberStyle` preference.
pub fn convert_digits(s: &str, style: NumberStyle) -> String {
    match style {
        NumberStyle::AsHeard => s.to_string(),
        NumberStyle::BanglaDigits => s
            .chars()
            .map(|c| match c {
                '0'..='9' => char::from_u32('০' as u32 + (c as u32 - '0' as u32)).unwrap_or(c),
                _ => c,
            })
            .collect(),
        NumberStyle::EnglishDigits => s
            .chars()
            .map(|c| match c {
                '০'..='৯' => char::from_u32('0' as u32 + (c as u32 - '০' as u32)).unwrap_or(c),
                _ => c,
            })
            .collect(),
    }
}

/// Clean a single token/text fragment (both live and final).
pub fn clean_fragment(input: &str, lang: &str, style: NumberStyle) -> String {
    let mut s = input.to_string();

    // 1. `।.` -> `।` (known Bangla model quirk)
    while s.contains("।.") {
        s = s.replace("।.", "।");
    }
    while s.contains(".।") {
        s = s.replace(".।", "।");
    }

    // 2. Collapse repeated `।।` -> `।`
    while s.contains("।।") {
        s = s.replace("।।", "।");
    }

    // 3. Collapse repeated `..` -> `.` while preserving `...`
    s = collapse_dots_keep_ellipsis(&s);

    // 4. Remove spaces before `। , ? ! . : ;`
    s = strip_spaces_before_punct(&s);

    // 5. In a Bangla run, replace a trailing `.` (not `...`) right after a Bangla letter with `।`
    if lang.eq_ignore_ascii_case("bn") {
        s = bangla_period_to_dari(&s);
    }

    // 6. Number style
    convert_digits(&s, style)
}

fn collapse_dots_keep_ellipsis(s: &str) -> String {
    let chars: Vec<char> = s.chars().collect();
    let mut out = String::with_capacity(s.len());
    let mut i = 0;
    while i < chars.len() {
        if chars[i] == '.' {
            let start = i;
            while i < chars.len() && chars[i] == '.' {
                i += 1;
            }
            let count = i - start;
            if count == 3 {
                out.push_str("...");
            } else {
                out.push('.');
            }
        } else {
            out.push(chars[i]);
            i += 1;
        }
    }
    out
}

fn strip_spaces_before_punct(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for c in s.chars() {
        if is_no_space_before_punct(c) {
            while out.ends_with(' ') {
                out.pop();
            }
        }
        out.push(c);
    }
    out
}

fn bangla_period_to_dari(s: &str) -> String {
    let chars: Vec<char> = s.chars().collect();
    let mut out = String::with_capacity(s.len());
    let mut i = 0;
    while i < chars.len() {
        if chars[i] == '.' {
            // Check if part of `...`
            let is_ellipsis = (i + 2 < chars.len() && chars[i + 1] == '.' && chars[i + 2] == '.')
                || (i >= 1 && i + 1 < chars.len() && chars[i - 1] == '.' && chars[i + 1] == '.')
                || (i >= 2 && chars[i - 1] == '.' && chars[i - 2] == '.');
            let prev_is_bn = i > 0 && is_bangla_letter(chars[i - 1]);
            let next_is_boundary = i + 1 == chars.len()
                || chars[i + 1].is_whitespace()
                || matches!(chars[i + 1], '"' | '\'' | '”' | '’' | ')' | ']');
            if !is_ellipsis && prev_is_bn && next_is_boundary {
                out.push('।');
            } else {
                out.push('.');
            }
        } else {
            out.push(chars[i]);
        }
        i += 1;
    }
    out
}

/// Apply whole-word replacements (Section 12.7).
pub fn apply_replacements(text: &str, replacements: &[(String, String)]) -> String {
    if replacements.is_empty() || text.is_empty() {
        return text.to_string();
    }
    let mut current = text.to_string();
    for (from, to) in replacements {
        let from_t = from.trim();
        if from_t.is_empty() {
            continue;
        }
        current = replace_whole_word(&current, from_t, to);
    }
    current
}

fn is_word_char(c: char) -> bool {
    c.is_alphanumeric() || ('\u{0980}'..='\u{09FF}').contains(&c) && c != '।' && c != '॥'
}

fn replace_whole_word(text: &str, from: &str, to: &str) -> String {
    let mut out = String::with_capacity(text.len());
    let mut rest = text;
    let mut prev_char: Option<char> = None;

    while let Some(idx) = rest.find(from) {
        let before = &rest[..idx];
        let left_char = before.chars().last().or(prev_char);
        let after = &rest[idx + from.len()..];
        let right_char = after.chars().next();

        let left_ok = left_char.is_none_or(|c| !is_word_char(c));
        let right_ok = right_char.is_none_or(|c| !is_word_char(c));

        out.push_str(before);
        if left_ok && right_ok {
            out.push_str(to);
            prev_char = to.chars().last().or(left_char);
        } else {
            out.push_str(from);
            prev_char = from.chars().last().or(left_char);
        }
        rest = after;
    }
    out.push_str(rest);
    out
}

/// Clean a full text string in the given language and number style.
pub fn clean_text(
    text: &str,
    lang: &str,
    style: NumberStyle,
    replacements: &[(String, String)],
) -> String {
    let cleaned = clean_fragment(text, lang, style);
    apply_replacements(&cleaned, replacements)
}

/// Clean a sequence of timed words and compute `no_space_before` and `paragraph_before`.
pub fn clean_words(
    mut words: Vec<WordOut>,
    style: NumberStyle,
    replacements: &[(String, String)],
) -> Vec<WordOut> {
    let mut out: Vec<WordOut> = Vec::with_capacity(words.len());

    for mut w in words.drain(..) {
        w.text = clean_fragment(&w.text, &w.lang, style);
        if !replacements.is_empty() {
            w.text = apply_replacements(&w.text, replacements);
        }
        if w.text.is_empty() {
            continue;
        }
        if w.text.chars().next().is_some_and(is_no_space_before_punct) {
            w.no_space_before = true;
        }
        // Merge duplicate trailing punctuation across word boundaries (e.g., prev ends with `।` and next is `.`)
        if let Some(prev) = out.last_mut() {
            if prev.text.ends_with('।') && (w.text == "." || w.text == "।") {
                continue;
            }
            if prev.text.ends_with('.') && !prev.text.ends_with("...") && w.text == "." {
                continue;
            }
            if prev.lang.eq_ignore_ascii_case("bn")
                && prev.text.chars().last().is_some_and(is_bangla_letter)
                && w.text == "."
            {
                w.text = "।".to_string();
                w.no_space_before = true;
            }
        }
        out.push(w);
    }

    // Paragraph breaks: pause >= 1.5s, or first sentence end after 350 characters.
    let mut para_chars: usize = 0;
    let mut prev_end_ms: Option<u32> = None;
    let mut break_next = false;

    for (idx, w) in out.iter_mut().enumerate() {
        let pause_break = prev_end_ms
            .is_some_and(|pe| w.start_ms.saturating_sub(pe) >= PARAGRAPH_PAUSE_MS);
        if idx > 0 && (pause_break || break_next) {
            w.paragraph_before = true;
            para_chars = 0;
            break_next = false;
        } else {
            w.paragraph_before = false;
        }

        if para_chars > 0 && !w.no_space_before {
            para_chars += 1;
        }
        para_chars += w.text.chars().count();

        if para_chars >= PARAGRAPH_CHAR_LIMIT && is_sentence_end(&w.text) {
            break_next = true;
        }
        prev_end_ms = Some(w.end_ms);
    }

    out
}

/// Join cleaned words into readable text (with `\n\n` at paragraph breaks).
pub fn join_words(words: &[WordOut]) -> String {
    let mut out = String::new();
    for (i, w) in words.iter().enumerate() {
        if i > 0 {
            if w.paragraph_before {
                out.push_str("\n\n");
            } else if !w.no_space_before {
                out.push(' ');
            }
        }
        out.push_str(&w.text);
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn word(text: &str, start_ms: u32, end_ms: u32, lang: &str) -> WordOut {
        WordOut {
            text: text.to_string(),
            start_ms,
            end_ms,
            lang: lang.to_string(),
            no_space_before: false,
            paragraph_before: false,
        }
    }

    #[test]
    fn cleans_dari_dot_and_repeated_marks() {
        assert_eq!(clean_text("হ্যালো।.", "bn", NumberStyle::AsHeard, &[]), "হ্যালো।");
        assert_eq!(clean_text("হ্যালো।।", "bn", NumberStyle::AsHeard, &[]), "হ্যালো।");
        assert_eq!(clean_text("Wait..", "en", NumberStyle::AsHeard, &[]), "Wait.");
        assert_eq!(clean_text("Wait...", "en", NumberStyle::AsHeard, &[]), "Wait...");
    }

    #[test]
    fn cleans_space_before_punctuation_and_bangla_period() {
        assert_eq!(
            clean_text("ভালো আছি । তুমি কেমন ?", "bn", NumberStyle::AsHeard, &[]),
            "ভালো আছি। তুমি কেমন?"
        );
        assert_eq!(
            clean_text("আজ আবহাওয়া সুন্দর.", "bn", NumberStyle::AsHeard, &[]),
            "আজ আবহাওয়া সুন্দর।"
        );
        assert_eq!(
            clean_text("Let's start.", "en", NumberStyle::AsHeard, &[]),
            "Let's start."
        );
    }

    #[test]
    fn converts_digits_per_setting() {
        assert_eq!(clean_text("১২34", "bn", NumberStyle::AsHeard, &[]), "১২34");
        assert_eq!(clean_text("১২34", "bn", NumberStyle::BanglaDigits, &[]), "১২৩৪");
        assert_eq!(clean_text("১২34", "bn", NumberStyle::EnglishDigits, &[]), "1234");
    }

    #[test]
    fn applies_whole_word_replacements_only() {
        let reps = vec![("cat".to_string(), "dog".to_string())];
        assert_eq!(
            clean_text("cat scatter cat.", "en", NumberStyle::AsHeard, &reps),
            "dog scatter dog."
        );
    }

    #[test]
    fn creates_paragraph_break_on_long_pause() {
        let words = vec![
            word("প্রথম।", 0, 500, "bn"),
            word("দ্বিতীয়।", 2_500, 3_000, "bn"),
        ];
        let cleaned = clean_words(words, NumberStyle::AsHeard, &[]);
        assert!(!cleaned[0].paragraph_before);
        assert!(cleaned[1].paragraph_before);
        assert_eq!(join_words(&cleaned), "প্রথম।\n\nদ্বিতীয়।");
    }
}

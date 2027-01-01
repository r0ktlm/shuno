//! Smart Bangla + English routing algorithm (Section 4).
//!
//! All tuning constants live at the top of this file so they can be calibrated
//! against real recordings.

use crate::audio::TARGET_SAMPLE_RATE;

/// Sample rate used throughout routing (16 kHz).
pub const SR: usize = TARGET_SAMPLE_RATE as usize;

/// Step 1: Maximum VAD window length in seconds.
pub const VAD_WINDOW_SECS: usize = 120;
/// Step 2: Join speech ranges whose gap is strictly under 500 ms.
pub const MERGE_GAP_SECS: f32 = 0.50;
/// Step 2: Utterances shorter than 1.5 s may attach to a nearer neighbour.
pub const SHORT_UTTERANCE_SECS: f32 = 1.50;
/// Step 2 & 4: Maximum gap (2.0 s) to attach or inherit language from a neighbour.
pub const NEIGHBOUR_MAX_GAP_SECS: f32 = 2.00;
/// Step 2: Split utterances longer than 25 s at their longest inner gap.
pub const MAX_UTTERANCE_SECS: f32 = 25.0;

/// Step 3: RMS frame length in ms (20 ms = 320 samples at 16 kHz).
pub const RMS_FRAME_MS: usize = 20;
/// Step 3: Percentile of frame RMS used for volume normalization.
pub const RMS_PERCENTILE: f32 = 0.85;
/// Step 3: Target RMS level.
pub const TARGET_RMS: f32 = 0.10;
/// Step 3: Minimum normalization gain.
pub const MIN_GAIN: f32 = 0.5;
/// Step 3: Maximum normalization gain.
pub const MAX_GAIN: f32 = 20.0;

/// Step 4: Minimum English probability for utterances >= 1.5 s.
pub const EN_CONF_NORMAL: f32 = 0.60;
/// Step 4: Minimum English probability for utterances < 1.5 s.
pub const EN_CONF_SHORT: f32 = 0.75;

/// Step 5: Maximum merged same-language run length in seconds.
pub const MAX_RUN_SECS: f32 = 120.0;
/// Step 6: Context padding before each run (200 ms).
pub const RUN_PAD_BEFORE_SECS: f32 = 0.20;
/// Step 6: Context padding after each run (300 ms).
pub const RUN_PAD_AFTER_SECS: f32 = 0.30;

/// A candidate utterance with global sample boundaries `[start, end)` and original inner gaps.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Utterance {
    pub start: usize,
    pub end: usize,
    /// Original VAD sub-ranges inside `[start, end)` so >25 s utterances can split at longest inner gap.
    pub sub_ranges: Vec<(usize, usize)>,
}

impl Utterance {
    pub fn len_samples(&self) -> usize {
        self.end.saturating_sub(self.start)
    }

    pub fn duration_secs(&self) -> f32 {
        self.len_samples() as f32 / SR as f32
    }
}

/// An utterance with its decided language code (`"bn"` or `"en"`).
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct LabeledUtterance {
    pub start: usize,
    pub end: usize,
    pub lang: String,
}

/// A merged same-language run ready for ASR, with neighbour-safe padding bounds.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct SpeechRun {
    pub lang: String,
    /// Logical speech bounds `[start, end)`.
    pub start: usize,
    pub end: usize,
    /// Padded audio slice bounds `[pad_start, pad_end)` (never entering a neighbouring run).
    pub pad_start: usize,
    pub pad_end: usize,
    /// Constituent utterances (for per-utterance normalized audio reconstruction).
    pub utterances: Vec<(usize, usize)>,
}

/// Step 1: Run `lid::Model::speech_ranges` in windows of at most 120 s, carrying
/// any speech segment that touches a window boundary into the next window.
pub fn find_speech_ranges(lid: &tinyasr::lid::Model, audio: &[f32]) -> Vec<(usize, usize)> {
    if audio.is_empty() {
        return Vec::new();
    }
    let window_samples = VAD_WINDOW_SECS * SR;
    let mut all: Vec<(usize, usize)> = Vec::new();
    let mut offset = 0usize;

    while offset < audio.len() {
        let win_end = (offset + window_samples).min(audio.len());
        let slice = &audio[offset..win_end];
        let mut ranges = lid.speech_ranges(slice).unwrap_or_default();

        // Check if the last range touches the end of a non-final window
        let mut carry_start: Option<usize> = None;
        if win_end < audio.len()
            && let Some(&(rs, re)) = ranges.last()
            && slice.len().saturating_sub(re) <= SR / 25
            && rs > 0
        {
            carry_start = Some(offset + rs);
            ranges.pop();
        }

        for (rs, re) in ranges {
            let gs = offset + rs;
            let ge = offset + re;
            if let Some(last) = all.last_mut()
                && gs <= last.1
            {
                last.1 = last.1.max(ge);
                continue;
            }
            all.push((gs, ge));
        }

        if let Some(cs) = carry_start {
            offset = cs;
        } else {
            offset = win_end;
        }
    }

    all
}

/// Step 2: Convert raw VAD speech ranges into utterances:
/// 1. Join ranges with gap < 500 ms.
/// 2. Attach utterances < 1.5 s to nearer neighbour if gap < 2.0 s.
/// 3. Split any utterance > 25 s at its longest inner gap.
pub fn make_utterances(raw_ranges: &[(usize, usize)]) -> Vec<Utterance> {
    if raw_ranges.is_empty() {
        return Vec::new();
    }

    let merge_gap = (MERGE_GAP_SECS * SR as f32) as usize;
    let short_len = (SHORT_UTTERANCE_SECS * SR as f32) as usize;
    let attach_gap = (NEIGHBOUR_MAX_GAP_SECS * SR as f32) as usize;
    let max_len = (MAX_UTTERANCE_SECS * SR as f32) as usize;

    // 2a. Join ranges with gap < 500 ms
    let mut utts: Vec<Utterance> = Vec::new();
    for &(s, e) in raw_ranges {
        if e <= s {
            continue;
        }
        if let Some(last) = utts.last_mut()
            && s.saturating_sub(last.end) < merge_gap
        {
            last.end = last.end.max(e);
            last.sub_ranges.push((s, e));
            continue;
        }
        utts.push(Utterance {
            start: s,
            end: e,
            sub_ranges: vec![(s, e)],
        });
    }

    // 2b. Attach utterances < 1.5 s to nearer neighbour if gap < 2.0 s
    let mut changed = true;
    while changed && utts.len() > 1 {
        changed = false;
        for i in 0..utts.len() {
            if utts[i].len_samples() >= short_len {
                continue;
            }
            let left_gap = if i > 0 {
                Some(utts[i].start.saturating_sub(utts[i - 1].end))
            } else {
                None
            };
            let right_gap = if i + 1 < utts.len() {
                Some(utts[i + 1].start.saturating_sub(utts[i].end))
            } else {
                None
            };

            let attach_left = match (left_gap, right_gap) {
                (Some(lg), Some(rg)) if lg < attach_gap && rg < attach_gap => Some(lg <= rg),
                (Some(lg), _) if lg < attach_gap => Some(true),
                (_, Some(rg)) if rg < attach_gap => Some(false),
                _ => None,
            };

            if let Some(to_left) = attach_left {
                let u = utts.remove(i);
                if to_left {
                    let target = &mut utts[i - 1];
                    target.end = target.end.max(u.end);
                    target.sub_ranges.extend(u.sub_ranges);
                } else {
                    let target = &mut utts[i];
                    target.start = target.start.min(u.start);
                    let mut subs = u.sub_ranges;
                    subs.extend(target.sub_ranges.drain(..));
                    target.sub_ranges = subs;
                }
                changed = true;
                break;
            }
        }
    }

    // 2c. Split any utterance > 25 s at its longest inner gap (recursively if needed)
    let mut final_utts: Vec<Utterance> = Vec::with_capacity(utts.len());
    for u in utts {
        split_long_utterance(u, max_len, &mut final_utts);
    }
    final_utts
}

fn split_long_utterance(u: Utterance, max_len: usize, out: &mut Vec<Utterance>) {
    if u.len_samples() <= max_len {
        out.push(u);
        return;
    }

    // Find the longest gap between consecutive sub_ranges
    if u.sub_ranges.len() >= 2 {
        let mut best_idx = 0usize;
        let mut best_gap = 0usize;
        for i in 0..(u.sub_ranges.len() - 1) {
            let gap = u.sub_ranges[i + 1].0.saturating_sub(u.sub_ranges[i].1);
            if gap >= best_gap {
                best_gap = gap;
                best_idx = i + 1;
            }
        }
        let left_subs = u.sub_ranges[..best_idx].to_vec();
        let right_subs = u.sub_ranges[best_idx..].to_vec();
        let left = Utterance {
            start: left_subs.first().unwrap().0,
            end: left_subs.last().unwrap().1,
            sub_ranges: left_subs,
        };
        let right = Utterance {
            start: right_subs.first().unwrap().0,
            end: right_subs.last().unwrap().1,
            sub_ranges: right_subs,
        };
        split_long_utterance(left, max_len, out);
        split_long_utterance(right, max_len, out);
    } else {
        // Single uninterrupted speech stretch > 25 s: split evenly at midpoint
        let mid = u.start + u.len_samples() / 2;
        let left = Utterance {
            start: u.start,
            end: mid,
            sub_ranges: vec![(u.start, mid)],
        };
        let right = Utterance {
            start: mid,
            end: u.end,
            sub_ranges: vec![(mid, u.end)],
        };
        split_long_utterance(left, max_len, out);
        split_long_utterance(right, max_len, out);
    }
}

/// Step 3: Normalize an utterance using the 85th-percentile RMS of 20 ms frames.
pub fn normalize_utterance(audio: &[f32]) -> Vec<f32> {
    if audio.is_empty() {
        return Vec::new();
    }
    let frame_len = (SR * RMS_FRAME_MS) / 1000; // 320 samples
    let mut frame_rms: Vec<f32> = Vec::with_capacity(audio.len() / frame_len + 1);

    for chunk in audio.chunks(frame_len) {
        if chunk.is_empty() {
            continue;
        }
        let mean_sq = chunk.iter().map(|&s| s * s).sum::<f32>() / (chunk.len() as f32);
        frame_rms.push(mean_sq.sqrt());
    }

    if frame_rms.is_empty() {
        return audio.to_vec();
    }

    frame_rms.sort_by(|a, b| a.total_cmp(b));
    let idx = (((frame_rms.len() - 1) as f32) * RMS_PERCENTILE).round() as usize;
    let p85 = frame_rms[idx.min(frame_rms.len() - 1)];

    let gain = if p85 > 1e-6 {
        (TARGET_RMS / p85).clamp(MIN_GAIN, MAX_GAIN)
    } else {
        1.0
    };

    audio
        .iter()
        .map(|&s| (s * gain).clamp(-1.0, 1.0))
        .collect()
}

/// Step 4: Decide `"bn"` or `"en"` for each utterance from tinylid detections.
pub fn decide_languages(
    utterances: &[Utterance],
    detections: &[Option<(String, f32)>],
) -> Vec<LabeledUtterance> {
    let max_gap = (NEIGHBOUR_MAX_GAP_SECS * SR as f32) as usize;
    let mut decided: Vec<Option<String>> = vec![None; utterances.len()];

    for (i, u) in utterances.iter().enumerate() {
        let dur = u.duration_secs();
        let det = detections.get(i).and_then(|d| d.as_ref());
        let is_en = |min_p: f32| {
            det.is_some_and(|(lang, p)| lang.eq_ignore_ascii_case("en") && *p >= min_p)
        };

        if dur >= SHORT_UTTERANCE_SECS {
            decided[i] = Some(if is_en(EN_CONF_NORMAL) {
                "en".to_string()
            } else {
                "bn".to_string()
            });
        } else if is_en(EN_CONF_SHORT) {
            decided[i] = Some("en".to_string());
        } else {
            // Short utterance below 0.75 confidence: defer to nearer neighbour if gap < 2 s
            decided[i] = None;
        }
    }

    // Resolve deferred short utterances from nearer neighbour if gap < 2.0 s, else Bangla
    let snapshot = decided.clone();
    for i in 0..utterances.len() {
        if decided[i].is_some() {
            continue;
        }
        let left_cand = if i > 0 {
            let gap = utterances[i].start.saturating_sub(utterances[i - 1].end);
            if gap < max_gap {
                snapshot[i - 1].as_deref().map(|l| (gap, l))
            } else {
                None
            }
        } else {
            None
        };
        let right_cand = if i + 1 < utterances.len() {
            let gap = utterances[i + 1].start.saturating_sub(utterances[i].end);
            if gap < max_gap {
                snapshot[i + 1].as_deref().map(|l| (gap, l))
            } else {
                None
            }
        } else {
            None
        };

        let chosen = match (left_cand, right_cand) {
            (Some((lg, ll)), Some((rg, rl))) => {
                if lg <= rg {
                    ll
                } else {
                    rl
                }
            }
            (Some((_, ll)), None) => ll,
            (None, Some((_, rl))) => rl,
            (None, None) => "bn",
        };
        decided[i] = Some(chosen.to_string());
    }

    utterances
        .iter()
        .enumerate()
        .map(|(i, u)| LabeledUtterance {
            start: u.start,
            end: u.end,
            lang: decided[i].clone().unwrap_or_else(|| "bn".to_string()),
        })
        .collect()
}

/// Step 5 & 6: Merge neighbouring same-language utterances into runs <= 120 s,
/// compute non-overlapping padding bounds (200 ms before, 300 ms after),
/// and order all `"bn"` runs before all `"en"` runs so only one ASR model is needed at a time.
pub fn merge_runs(labeled: &[LabeledUtterance], total_samples: usize) -> Vec<SpeechRun> {
    if labeled.is_empty() {
        return Vec::new();
    }

    let max_run_samples = (MAX_RUN_SECS * SR as f32) as usize;
    let pad_before = (RUN_PAD_BEFORE_SECS * SR as f32) as usize;
    let pad_after = (RUN_PAD_AFTER_SECS * SR as f32) as usize;

    let mut runs: Vec<SpeechRun> = Vec::new();
    for u in labeled {
        let can_merge = runs.last().is_some_and(|last| {
            last.lang == u.lang && u.end.saturating_sub(last.start) <= max_run_samples
        });
        if can_merge {
            let last = runs.last_mut().unwrap();
            last.end = last.end.max(u.end);
            last.utterances.push((u.start, u.end));
        } else {
            runs.push(SpeechRun {
                lang: u.lang.clone(),
                start: u.start,
                end: u.end,
                pad_start: u.start,
                pad_end: u.end,
                utterances: vec![(u.start, u.end)],
            });
        }
    }

    // Apply padding without entering any neighbouring run
    for i in 0..runs.len() {
        let prev_end = if i > 0 { runs[i - 1].end } else { 0 };
        let next_start = if i + 1 < runs.len() {
            runs[i + 1].start
        } else {
            total_samples
        };
        let desired_start = runs[i].start.saturating_sub(pad_before);
        let desired_end = (runs[i].end + pad_after).min(total_samples);
        runs[i].pad_start = desired_start.max(prev_end);
        runs[i].pad_end = desired_end.min(next_start).max(runs[i].end);
    }

    // Group all Bangla runs first, then English runs, preserving chronological order within each group
    let mut bn_runs = Vec::new();
    let mut en_runs = Vec::new();
    for r in runs {
        if r.lang.eq_ignore_ascii_case("en") {
            en_runs.push(r);
        } else {
            bn_runs.push(r);
        }
    }
    bn_runs.extend(en_runs);
    bn_runs
}

/// Build the normalized audio slice for a run (using normalized audio for each constituent utterance
/// and raw/quiet audio in gaps and padding).
pub fn build_run_audio(full_audio: &[f32], run: &SpeechRun) -> Vec<f32> {
    let start = run.pad_start.min(full_audio.len());
    let end = run.pad_end.min(full_audio.len());
    if end <= start {
        return Vec::new();
    }
    let mut buf = full_audio[start..end].to_vec();
    for &(us, ue) in &run.utterances {
        let s = us.max(start).min(end);
        let e = ue.max(s).min(end);
        if e > s {
            let norm = normalize_utterance(&full_audio[s..e]);
            buf[(s - start)..(e - start)].copy_from_slice(&norm);
        }
    }
    buf
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn joins_short_gaps_and_attaches_short_utterances() {
        // Range 1: 0..2s, Range 2: 2.3s..4s (gap 0.3s -> joined)
        // Range 3: 5.0s..5.8s (0.8s short, gap 1.0s < 2s -> attached to Range 1+2)
        // Range 4: 9.0s..12.0s (gap 3.2s -> separate)
        let ranges = vec![
            (0, 2 * SR),
            (2 * SR + 4800, 4 * SR),
            (5 * SR, 5 * SR + 12800),
            (9 * SR, 12 * SR),
        ];
        let utts = make_utterances(&ranges);
        assert_eq!(utts.len(), 2);
        assert_eq!(utts[0].start, 0);
        assert_eq!(utts[0].end, 5 * SR + 12800);
        assert_eq!(utts[1].start, 9 * SR);
        assert_eq!(utts[1].end, 12 * SR);
    }

    #[test]
    fn splits_utterances_over_25s_at_longest_inner_gap() {
        // 30s total with sub-ranges having a 0.4s gap at 15s and 0.1s gap at 5s
        let ranges = vec![
            (0, 5 * SR),
            (5 * SR + 1600, 15 * SR),
            (15 * SR + 6400, 30 * SR),
        ];
        let utts = make_utterances(&ranges);
        assert_eq!(utts.len(), 2);
        assert_eq!(utts[0].end, 15 * SR);
        assert_eq!(utts[1].start, 15 * SR + 6400);
    }

    #[test]
    fn normalizes_quiet_audio_and_clamps_gain() {
        let quiet = vec![0.01f32; SR];
        let norm = normalize_utterance(&quiet);
        assert!((norm[100] - 0.10).abs() < 1e-3);

        let ultra_quiet = vec![0.001f32; SR];
        let norm2 = normalize_utterance(&ultra_quiet);
        // Gain capped at 20x -> 0.02
        assert!((norm2[100] - 0.02).abs() < 1e-3);
    }

    #[test]
    fn decides_languages_with_thresholds_and_neighbour_fallback() {
        let utts = vec![
            Utterance { start: 0, end: 3 * SR, sub_ranges: vec![(0, 3 * SR)] },
            Utterance { start: 4 * SR, end: 4 * SR + SR / 2, sub_ranges: vec![(4 * SR, 4 * SR + SR / 2)] },
            Utterance { start: 8 * SR, end: 11 * SR, sub_ranges: vec![(8 * SR, 11 * SR)] },
        ];
        let dets = vec![
            Some(("en".to_string(), 0.70)), // >= 0.60 and >= 1.5s -> en
            Some(("en".to_string(), 0.65)), // < 1.5s and < 0.75 -> inherits left neighbour (gap 1s < 2s) -> en
            Some(("en".to_string(), 0.55)), // < 0.60 -> bn
        ];
        let labeled = decide_languages(&utts, &dets);
        assert_eq!(labeled[0].lang, "en");
        assert_eq!(labeled[1].lang, "en");
        assert_eq!(labeled[2].lang, "bn");
    }

    #[test]
    fn merges_runs_and_clamps_padding_without_overlap() {
        let labeled = vec![
            LabeledUtterance { start: SR, end: 4 * SR, lang: "bn".into() },
            LabeledUtterance { start: 4 * SR + 1600, end: 8 * SR, lang: "en".into() },
        ];
        let runs = merge_runs(&labeled, 10 * SR);
        assert_eq!(runs.len(), 2);
        // bn run first, then en run
        assert_eq!(runs[0].lang, "bn");
        assert_eq!(runs[1].lang, "en");
        // Padding must not cross into neighbour
        assert!(runs[0].pad_end <= runs[1].start);
        assert!(runs[1].pad_start >= runs[0].end);
    }
}

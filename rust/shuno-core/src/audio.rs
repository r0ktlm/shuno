//! Audio I/O (WAV) and streaming windowed-sinc resampler with low-pass filter.

use std::fs::File;
use std::io::{BufReader, BufWriter, Read, Write};
use std::path::Path;

use crate::ShunoError;

pub const TARGET_SAMPLE_RATE: u32 = 16_000;

/// Streaming Blackman-windowed sinc resampler with low-pass anti-aliasing filter.
///
/// Preserves exact sample history and fractional phase across chunks so arbitrary
/// chunk boundaries produce the same output as processing the whole signal at once.
pub struct SincResampler {
    src_rate: u32,
    dst_rate: u32,
    step: f64,
    cutoff: f64,
    half_len: usize,
    /// Buffered input samples starting at global input index `buf_start`.
    buf: Vec<f32>,
    buf_start: i64,
    /// Global fractional input position of the next output sample.
    pos: f64,
    /// Total input samples pushed so far.
    total_in: i64,
}

impl SincResampler {
    pub fn new(src_rate: u32, dst_rate: u32) -> Result<Self, ShunoError> {
        if src_rate == 0 || dst_rate == 0 {
            return Err(ShunoError::BadAudio {
                reason: format!("invalid sample rate: {src_rate} -> {dst_rate}"),
            });
        }
        let step = src_rate as f64 / dst_rate as f64;
        // Cutoff at 0.45 * min(src, dst) normalized to src_rate:
        // Keeps 1 kHz well within <0.05 dB and attenuates 10 kHz by >55 dB when downsampling to 16 kHz.
        let cutoff = if dst_rate < src_rate {
            0.45 * (dst_rate as f64 / src_rate as f64)
        } else {
            0.45
        };
        let half_len = (24.0 * step.max(1.0)).ceil() as usize;

        Ok(Self {
            src_rate,
            dst_rate,
            step,
            cutoff,
            half_len,
            buf: Vec::with_capacity(half_len * 4 + 1024),
            buf_start: 0,
            pos: 0.0,
            total_in: 0,
        })
    }

    /// Push a chunk of mono `f32` samples and return all newly ready resampled samples.
    pub fn process(&mut self, input: &[f32]) -> Vec<f32> {
        if input.is_empty() {
            return Vec::new();
        }
        if self.src_rate == self.dst_rate {
            self.total_in += input.len() as i64;
            return input.to_vec();
        }

        self.buf.extend_from_slice(input);
        self.total_in += input.len() as i64;

        let mut out = Vec::new();
        let half = self.half_len as i64;

        // We can emit an output sample at `self.pos` as soon as we have all future taps up to `floor(pos) + half_len`.
        while (self.pos.floor() as i64) + half < self.total_in {
            out.push(self.eval_at(self.pos));
            self.pos += self.step;
        }

        self.prune_history();
        out
    }

    /// Flush remaining samples at end-of-stream (zero-padded beyond end of input).
    pub fn finish(&mut self) -> Vec<f32> {
        if self.src_rate == self.dst_rate {
            return Vec::new();
        }
        let mut out = Vec::new();
        let expected_out =
            ((self.total_in as f64) * (self.dst_rate as f64) / (self.src_rate as f64)).round()
                as usize;
        let emitted = (self.pos / self.step).round() as usize;
        let remaining = expected_out.saturating_sub(emitted);
        for _ in 0..remaining {
            if self.pos >= self.total_in as f64 {
                break;
            }
            out.push(self.eval_at(self.pos));
            self.pos += self.step;
        }
        self.prune_history();
        out
    }

    fn eval_at(&self, pos: f64) -> f32 {
        let center = pos.floor() as i64;
        let half = self.half_len as i64;
        let start = center - half + 1;
        let end = center + half;
        let half_f = self.half_len as f64;
        let two_fc = 2.0 * self.cutoff;

        let mut sum = 0.0_f64;
        let mut weight_sum = 0.0_f64;

        for idx in start..=end {
            let x = pos - (idx as f64);
            let ax = x.abs();
            if ax >= half_f {
                continue;
            }
            // Blackman window over [-half_len, +half_len]
            let u = (x + half_f) / (2.0 * half_f);
            let w = 0.42
                - 0.5 * (2.0 * std::f64::consts::PI * u).cos()
                + 0.08 * (4.0 * std::f64::consts::PI * u).cos();

            let sinc = if ax < 1e-9 {
                two_fc
            } else {
                let pix = std::f64::consts::PI * x;
                (two_fc * pix).sin() / pix
            };

            let coeff = sinc * w;
            weight_sum += coeff;

            let sample = if idx >= self.buf_start && idx < self.total_in {
                let local = (idx - self.buf_start) as usize;
                self.buf.get(local).copied().unwrap_or(0.0) as f64
            } else {
                0.0
            };
            sum += sample * coeff;
        }

        let norm = if weight_sum.abs() > 1e-9 {
            sum / weight_sum
        } else {
            0.0
        };
        norm.clamp(-1.0, 1.0) as f32
    }

    fn prune_history(&mut self) {
        let keep_from = (self.pos.floor() as i64) - (self.half_len as i64);
        if keep_from > self.buf_start {
            let drop_n = ((keep_from - self.buf_start) as usize).min(self.buf.len());
            if drop_n > 0 {
                self.buf.drain(..drop_n);
                self.buf_start += drop_n as i64;
            }
        }
    }
}

/// Decoded WAV contents (mono f32 in [-1, 1] and original sample rate).
pub struct WavAudio {
    pub sample_rate: u32,
    pub samples: Vec<f32>,
}

/// Read a WAV file (16-bit PCM or 32-bit IEEE float, any channel count) as mono `f32`.
pub fn read_wav_f32(path: impl AsRef<Path>) -> Result<WavAudio, ShunoError> {
    let mut reader = BufReader::new(File::open(path.as_ref()).map_err(|e| ShunoError::BadAudio {
        reason: format!("cannot open wav: {e}"),
    })?);

    let mut header = [0u8; 12];
    reader.read_exact(&mut header).map_err(|_| ShunoError::BadAudio {
        reason: "file is too short to be a WAV".into(),
    })?;
    if &header[0..4] != b"RIFF" || &header[8..12] != b"WAVE" {
        return Err(ShunoError::BadAudio {
            reason: "not a RIFF/WAVE file".into(),
        });
    }

    let mut audio_format: Option<u16> = None;
    let mut channels: u16 = 0;
    let mut sample_rate: u32 = 0;
    let mut bits_per_sample: u16 = 0;
    let mut data_bytes: Option<Vec<u8>> = None;

    loop {
        let mut chunk_hdr = [0u8; 8];
        match reader.read_exact(&mut chunk_hdr) {
            Ok(()) => {}
            Err(e) if e.kind() == std::io::ErrorKind::UnexpectedEof => break,
            Err(e) => {
                return Err(ShunoError::BadAudio {
                    reason: format!("failed reading WAV chunk: {e}"),
                });
            }
        }
        let id = &chunk_hdr[0..4];
        let size = u32::from_le_bytes(chunk_hdr[4..8].try_into().unwrap()) as usize;

        if id == b"fmt " {
            if size < 16 {
                return Err(ShunoError::BadAudio {
                    reason: "WAV fmt chunk too small".into(),
                });
            }
            let mut fmt = vec![0u8; size];
            reader.read_exact(&mut fmt).map_err(|e| ShunoError::BadAudio {
                reason: format!("truncated fmt chunk: {e}"),
            })?;
            let fmt_tag = u16::from_le_bytes([fmt[0], fmt[1]]);
            channels = u16::from_le_bytes([fmt[2], fmt[3]]);
            sample_rate = u32::from_le_bytes([fmt[4], fmt[5], fmt[6], fmt[7]]);
            bits_per_sample = u16::from_le_bytes([fmt[14], fmt[15]]);
            // Handle WAVE_FORMAT_EXTENSIBLE (0xFFFE)
            audio_format = if fmt_tag == 0xFFFE && size >= 26 {
                Some(u16::from_le_bytes([fmt[24], fmt[25]]))
            } else {
                Some(fmt_tag)
            };
        } else if id == b"data" {
            let mut buf = vec![0u8; size];
            // Tolerate slightly truncated data chunks (e.g. recovered files)
            let mut read_total = 0;
            while read_total < size {
                let n = reader.read(&mut buf[read_total..]).map_err(|e| ShunoError::BadAudio {
                    reason: format!("failed reading WAV data: {e}"),
                })?;
                if n == 0 {
                    break;
                }
                read_total += n;
            }
            buf.truncate(read_total);
            data_bytes = Some(buf);
        } else {
            let mut skip = vec![0u8; size];
            let _ = reader.read_exact(&mut skip);
        }

        // RIFF chunks are word-aligned (pad byte if odd size)
        if size % 2 == 1 {
            let mut pad = [0u8; 1];
            let _ = reader.read_exact(&mut pad);
        }
    }

    let fmt = audio_format.ok_or_else(|| ShunoError::BadAudio {
        reason: "WAV missing fmt chunk".into(),
    })?;
    let raw = data_bytes.ok_or_else(|| ShunoError::BadAudio {
        reason: "WAV missing data chunk".into(),
    })?;
    if channels == 0 || sample_rate == 0 {
        return Err(ShunoError::BadAudio {
            reason: "WAV has zero channels or sample rate".into(),
        });
    }

    let ch = channels as usize;
    let samples = match (fmt, bits_per_sample) {
        (1, 16) => {
            let frame_bytes = ch * 2;
            let frames = raw.len() / frame_bytes;
            let mut out = Vec::with_capacity(frames);
            for f in 0..frames {
                let mut acc = 0.0_f32;
                for c in 0..ch {
                    let off = f * frame_bytes + c * 2;
                    let s = i16::from_le_bytes([raw[off], raw[off + 1]]);
                    acc += (s as f32) / 32768.0;
                }
                out.push((acc / ch as f32).clamp(-1.0, 1.0));
            }
            out
        }
        (3, 32) => {
            let frame_bytes = ch * 4;
            let frames = raw.len() / frame_bytes;
            let mut out = Vec::with_capacity(frames);
            for f in 0..frames {
                let mut acc = 0.0_f32;
                for c in 0..ch {
                    let off = f * frame_bytes + c * 4;
                    let s = f32::from_le_bytes([raw[off], raw[off + 1], raw[off + 2], raw[off + 3]]);
                    acc += if s.is_finite() { s } else { 0.0 };
                }
                out.push((acc / ch as f32).clamp(-1.0, 1.0));
            }
            out
        }
        _ => {
            return Err(ShunoError::BadAudio {
                reason: format!(
                    "unsupported WAV format={fmt} bits={bits_per_sample} (need 16-bit PCM or 32-bit float)"
                ),
            });
        }
    };

    Ok(WavAudio {
        sample_rate,
        samples,
    })
}

/// Read any WAV file and return 16 kHz mono `f32` audio.
pub fn read_wav_mono_16k(path: impl AsRef<Path>) -> Result<Vec<f32>, ShunoError> {
    let wav = read_wav_f32(path)?;
    if wav.samples.is_empty() {
        return Ok(Vec::new());
    }
    if wav.sample_rate == TARGET_SAMPLE_RATE {
        return Ok(wav.samples);
    }
    let mut r = SincResampler::new(wav.sample_rate, TARGET_SAMPLE_RATE)?;
    let mut out = r.process(&wav.samples);
    out.extend(r.finish());
    Ok(out)
}

/// Write mono 16-bit PCM WAV at `sample_rate`.
pub fn write_wav_f32(
    path: impl AsRef<Path>,
    samples: &[f32],
    sample_rate: u32,
) -> Result<(), ShunoError> {
    let mut w = BufWriter::new(File::create(path.as_ref()).map_err(|e| ShunoError::BadAudio {
        reason: format!("cannot create wav: {e}"),
    })?);
    let data_bytes = (samples.len() * 2) as u32;
    let riff_size = 36u32.saturating_add(data_bytes);

    let write_err = |e: std::io::Error| ShunoError::BadAudio {
        reason: format!("failed writing wav: {e}"),
    };

    w.write_all(b"RIFF").map_err(write_err)?;
    w.write_all(&riff_size.to_le_bytes()).map_err(write_err)?;
    w.write_all(b"WAVE").map_err(write_err)?;
    w.write_all(b"fmt ").map_err(write_err)?;
    w.write_all(&16u32.to_le_bytes()).map_err(write_err)?;
    w.write_all(&1u16.to_le_bytes()).map_err(write_err)?; // PCM
    w.write_all(&1u16.to_le_bytes()).map_err(write_err)?; // mono
    w.write_all(&sample_rate.to_le_bytes()).map_err(write_err)?;
    w.write_all(&(sample_rate * 2).to_le_bytes()).map_err(write_err)?; // byte rate
    w.write_all(&2u16.to_le_bytes()).map_err(write_err)?; // block align
    w.write_all(&16u16.to_le_bytes()).map_err(write_err)?; // bits per sample
    w.write_all(b"data").map_err(write_err)?;
    w.write_all(&data_bytes.to_le_bytes()).map_err(write_err)?;

    for &s in samples {
        let clamped = s.clamp(-1.0, 1.0);
        let q = (clamped * 32767.0).round() as i16;
        w.write_all(&q.to_le_bytes()).map_err(write_err)?;
    }
    w.flush().map_err(write_err)?;
    Ok(())
}

/// Resample a WAV file from any sample rate / channel count to a 16 kHz mono 16-bit WAV.
pub fn resample_file(
    input_path: impl AsRef<Path>,
    output_path: impl AsRef<Path>,
) -> Result<u32, ShunoError> {
    let mono_16k = read_wav_mono_16k(input_path)?;
    write_wav_f32(output_path, &mono_16k, TARGET_SAMPLE_RATE)?;
    let duration_ms = ((mono_16k.len() as f64) * 1000.0 / (TARGET_SAMPLE_RATE as f64)).round() as u32;
    Ok(duration_ms)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sine_wave(freq_hz: f64, sample_rate: u32, secs: f64) -> Vec<f32> {
        let n = (sample_rate as f64 * secs).round() as usize;
        (0..n)
            .map(|i| (2.0 * std::f64::consts::PI * freq_hz * (i as f64) / (sample_rate as f64)).sin() as f32)
            .collect()
    }

    fn rms_db(samples: &[f32]) -> f64 {
        // Ignore edge transients (first and last 10%)
        let skip = samples.len() / 10;
        let mid = &samples[skip..samples.len().saturating_sub(skip)];
        let mean_sq = mid.iter().map(|&s| (s as f64) * (s as f64)).sum::<f64>() / (mid.len().max(1) as f64);
        10.0 * mean_sq.max(1e-18).log10()
    }

    #[test]
    fn resampler_preserves_1khz_within_0_5_db() {
        for &src_rate in &[44_100u32, 48_000u32] {
            let input = sine_wave(1000.0, src_rate, 1.0);
            let in_db = rms_db(&input);
            let mut r = SincResampler::new(src_rate, 16_000).unwrap();
            let mut out = r.process(&input);
            out.extend(r.finish());
            let out_db = rms_db(&out);
            let diff = (out_db - in_db).abs();
            assert!(
                diff <= 0.5,
                "1 kHz level drifted by {diff:.3} dB for {src_rate} Hz (in={in_db:.2}, out={out_db:.2})"
            );
        }
    }

    #[test]
    fn resampler_attenuates_10khz_by_at_least_40_db() {
        for &src_rate in &[44_100u32, 48_000u32] {
            let input = sine_wave(10_000.0, src_rate, 1.0);
            let in_db = rms_db(&input);
            let mut r = SincResampler::new(src_rate, 16_000).unwrap();
            let mut out = r.process(&input);
            out.extend(r.finish());
            let out_db = rms_db(&out);
            let attenuation = in_db - out_db;
            assert!(
                attenuation >= 40.0,
                "10 kHz attenuation only {attenuation:.2} dB for {src_rate} Hz"
            );
        }
    }

    #[test]
    fn resampler_chunked_matches_whole() {
        let input = sine_wave(630.0, 44_100, 0.5);

        let mut whole = SincResampler::new(44_100, 16_000).unwrap();
        let mut expected = whole.process(&input);
        expected.extend(whole.finish());

        let mut chunked = SincResampler::new(44_100, 16_000).unwrap();
        let mut actual = Vec::new();
        let chunk_sizes = [13, 257, 1, 1024, 73, 511, 37, 2000];
        let mut offset = 0;
        let mut k = 0;
        while offset < input.len() {
            let sz = chunk_sizes[k % chunk_sizes.len()].min(input.len() - offset);
            actual.extend(chunked.process(&input[offset..offset + sz]));
            offset += sz;
            k += 1;
        }
        actual.extend(chunked.finish());

        assert_eq!(expected.len(), actual.len());
        for (i, (a, b)) in expected.iter().zip(actual.iter()).enumerate() {
            assert!(
                (a - b).abs() < 1e-6,
                "mismatch at sample {i}: expected {a}, got {b}"
            );
        }
    }
}

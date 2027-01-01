//! Audio capture (microphone + system loopback), shared recording clock,
//! 5-second incremental WAV header flushing, and crash recovery.

use std::fs::{self, File};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, AtomicU32, Ordering};
use std::time::{Duration, Instant};

use cpal::traits::{DeviceTrait, HostTrait, StreamTrait};
use shuno_core::audio::SincResampler;

use crate::audio::import::{TARGET_SAMPLE_RATE, write_wav_header};

pub const DRIFT_CORRECTION_THRESHOLD_MS: i64 = 50;
pub const WAV_FLUSH_INTERVAL: Duration = Duration::from_secs(5);

#[derive(Clone, Debug)]
pub struct AudioDeviceInfo {
    pub name: String,
    pub is_default: bool,
    pub is_loopback: bool,
}

/// Shared clock for keeping microphone and computer-audio tracks aligned.
pub struct TrackClock {
    sample_rate: u32,
    written_samples: u64,
    started_at: Instant,
}

impl TrackClock {
    pub fn new(sample_rate: u32) -> Self {
        Self {
            sample_rate,
            written_samples: 0,
            started_at: Instant::now(),
        }
    }

    /// Compute how many silence samples to prepend to fill gaps (e.g. WASAPI loopback silence)
    /// or correct drift exceeding 50 ms.
    pub fn gap_samples_before(&mut self, incoming_samples: usize, now: Instant) -> usize {
        let elapsed_ms = now.saturating_duration_since(self.started_at).as_millis() as i64;
        let expected_samples = (elapsed_ms * self.sample_rate as i64) / 1000;
        let actual_after = self.written_samples as i64 + incoming_samples as i64;
        let drift_samples = expected_samples - actual_after;
        let threshold_samples = (DRIFT_CORRECTION_THRESHOLD_MS * self.sample_rate as i64) / 1000;

        if drift_samples > threshold_samples {
            let pad = drift_samples as usize;
            self.written_samples += pad as u64 + incoming_samples as u64;
            pad
        } else {
            self.written_samples += incoming_samples as u64;
            0
        }
    }
}

/// List available input microphones.
pub fn list_microphones() -> Vec<AudioDeviceInfo> {
    let host = cpal::default_host();
    let default_name = host
        .default_input_device()
        .and_then(|d| d.description().ok())
        .map(|d| d.name().to_string())
        .unwrap_or_default();

    let mut out = Vec::new();
    if let Ok(devices) = host.input_devices() {
        for dev in devices {
            if let Ok(desc) = dev.description() {
                let name = desc.name().to_string();
                let is_loopback = name.to_lowercase().contains("monitor")
                    || name.to_lowercase().contains("loopback");
                if !is_loopback {
                    out.push(AudioDeviceInfo {
                        is_default: name == default_name,
                        name,
                        is_loopback: false,
                    });
                }
            }
        }
    }
    out
}

/// Scan `work_dir` for unfinished WAV recordings left behind by a crash or power loss.
pub fn find_recoverable_recordings(work_dir: &Path) -> Vec<PathBuf> {
    let Ok(entries) = fs::read_dir(work_dir) else {
        return Vec::new();
    };
    let mut found = Vec::new();
    for entry in entries.flatten() {
        let p = entry.path();
        if p.extension().and_then(|e| e.to_str()) == Some("wav")
            && fs::metadata(&p).map(|m| m.len() > 44).unwrap_or(false)
        {
            found.push(p);
        }
    }
    found
}

/// Repair a truncated WAV header by recalculating data size from actual file length.
#[allow(dead_code)]
pub fn repair_wav_header(path: &Path) -> Result<u32, String> {
    let len = fs::metadata(path).map_err(|e| e.to_string())?.len();
    if len <= 44 {
        return Err("Empty WAV file".into());
    }
    let samples = ((len - 44) / 2) as u32;
    let mut f = fs::OpenOptions::new()
        .read(true)
        .write(true)
        .open(path)
        .map_err(|e| e.to_string())?;
    write_wav_header(&mut f, samples)?;
    f.flush().map_err(|e| e.to_string())?;
    Ok(((samples as u64 * 1000) / TARGET_SAMPLE_RATE as u64) as u32)
}

/// Handle to an active microphone recording writing incrementally to a 16 kHz WAV file.
pub struct ActiveRecorder {
    stop_flag: Arc<AtomicBool>,
    rms_bits: Arc<AtomicU32>,
    wav_path: PathBuf,
    _stream: Option<cpal::Stream>,
}

impl ActiveRecorder {
    /// Start recording from the default microphone to `wav_path`.
    pub fn start_mic(wav_path: PathBuf) -> Result<Self, String> {
        let host = cpal::default_host();
        let device = host
            .default_input_device()
            .ok_or_else(|| "No microphone device found.".to_string())?;
        let config = device
            .default_input_config()
            .map_err(|e| format!("Default mic config failed: {e}"))?;

        if let Some(parent) = wav_path.parent() {
            fs::create_dir_all(parent).map_err(|e| e.to_string())?;
        }
        let mut wav_file = File::create(&wav_path).map_err(|e| e.to_string())?;
        write_wav_header(&mut wav_file, 0)?;

        let stop_flag = Arc::new(AtomicBool::new(false));
        let rms_bits = Arc::new(AtomicU32::new(0));
        let (tx, rx) = std::sync::mpsc::sync_channel::<Vec<f32>>(64);

        let src_rate = config.sample_rate();
        let channels = config.channels() as usize;
        let stop_writer = Arc::clone(&stop_flag);
        let rms_writer = Arc::clone(&rms_bits);

        std::thread::Builder::new()
            .name("shuno-wav-writer".into())
            .spawn(move || {
                let mut resampler = if src_rate != TARGET_SAMPLE_RATE {
                    SincResampler::new(src_rate, TARGET_SAMPLE_RATE).ok()
                } else {
                    None
                };
                let mut total_samples: u32 = 0;
                let mut last_flush = Instant::now();

                while let Ok(chunk) = rx.recv() {
                    if !chunk.is_empty() {
                        let sum_sq: f32 = chunk.iter().map(|s| s * s).sum();
                        let rms = (sum_sq / chunk.len() as f32).sqrt();
                        rms_writer.store(rms.to_bits(), Ordering::Relaxed);
                    }

                    let out_samples = if let Some(rs) = resampler.as_mut() {
                        rs.process(&chunk)
                    } else {
                        chunk
                    };

                    let mut bytes = Vec::with_capacity(out_samples.len() * 2);
                    for s in out_samples {
                        let v = (s * 32767.0).clamp(-32768.0, 32767.0) as i16;
                        bytes.extend_from_slice(&v.to_le_bytes());
                        total_samples = total_samples.saturating_add(1);
                    }
                    let _ = wav_file.write_all(&bytes);

                    if last_flush.elapsed() >= WAV_FLUSH_INTERVAL {
                        let _ = write_wav_header(&mut wav_file, total_samples);
                        let _ = wav_file.flush();
                        let _ = std::io::Seek::seek(&mut wav_file, std::io::SeekFrom::End(0));
                        last_flush = Instant::now();
                    }

                    if stop_writer.load(Ordering::Relaxed) {
                        break;
                    }
                }
                let _ = write_wav_header(&mut wav_file, total_samples);
                let _ = wav_file.flush();
            })
            .map_err(|e| format!("spawn writer: {e}"))?;

        let stream_config: cpal::StreamConfig = config.into();
        let stop_cb = Arc::clone(&stop_flag);
        let stream = device
            .build_input_stream(
                stream_config,
                move |data: &[f32], _| {
                    if stop_cb.load(Ordering::Relaxed) {
                        return;
                    }
                    let frames = data.len() / channels.max(1);
                    let mut mono = Vec::with_capacity(frames);
                    for f in 0..frames {
                        let mut sum = 0.0f32;
                        for c in 0..channels.max(1) {
                            sum += data[f * channels.max(1) + c];
                        }
                        mono.push(sum / channels.max(1) as f32);
                    }
                    let _ = tx.try_send(mono);
                },
                |err| tracing::warn!("Audio input stream error: {err}"),
                None,
            )
            .map_err(|e| format!("build input stream: {e}"))?;

        stream.play().map_err(|e| format!("play stream: {e}"))?;

        Ok(Self {
            stop_flag,
            rms_bits,
            wav_path,
            _stream: Some(stream),
        })
    }

    pub fn current_rms(&self) -> f32 {
        f32::from_bits(self.rms_bits.load(Ordering::Relaxed))
    }

    pub fn stop(mut self) -> PathBuf {
        self.stop_flag.store(true, Ordering::Relaxed);
        self._stream = None;
        self.wav_path
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn clock_fills_gaps_over_50ms() {
        let mut clock = TrackClock::new(16_000);
        let start = clock.started_at;
        let pad = clock.gap_samples_before(1600, start + Duration::from_millis(500));
        // Expected 8000 samples at 500ms; incoming 1600 -> 6400 silence samples padded.
        assert_eq!(pad, 6400);
    }

    #[test]
    fn wav_crash_recovery_repairs_header() {
        let p = std::env::temp_dir().join(format!("shuno_recover_{}.wav", std::process::id()));
        {
            let mut f = File::create(&p).unwrap();
            write_wav_header(&mut f, 0).unwrap(); // Simulate un-flushed header
            f.write_all(&vec![0u8; 32_000]).unwrap(); // 1 second of 16kHz PCM
        }
        let dur_ms = repair_wav_header(&p).unwrap();
        assert_eq!(dur_ms, 1000);
        let _ = fs::remove_file(&p);
    }
}

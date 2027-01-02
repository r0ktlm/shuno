//! Audio capture (microphone + system loopback), shared recording clock,
//! multi-format cpal support, live PCM streaming tap, 5-second WAV flushing,
//! pause/resume, and crash recovery.

use std::fs::{self, File};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, AtomicU32, AtomicU64, Ordering};
use std::sync::mpsc::SyncSender;
use std::time::{Duration, Instant};

use cpal::SampleFormat;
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

/// Return the default microphone's friendly display name, if any.
pub fn default_microphone_name() -> Option<String> {
    let host = cpal::default_host();
    host.default_input_device()
        .and_then(|d| d.description().ok())
        .map(|d| d.name().to_string())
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

fn build_mono_input_stream(
    device: &cpal::Device,
    config: &cpal::SupportedStreamConfig,
    tx: SyncSender<Vec<f32>>,
    stop_cb: Arc<AtomicBool>,
    paused_cb: Arc<AtomicBool>,
) -> Result<cpal::Stream, String> {
    let channels = (config.channels() as usize).max(1);
    let sample_format = config.sample_format();
    let stream_config: cpal::StreamConfig = config.clone().into();

    let err_fn = |err| tracing::warn!("Audio input stream error: {err}");

    let stream = match sample_format {
        SampleFormat::F32 => device.build_input_stream(
            stream_config,
            move |data: &[f32], _| {
                if stop_cb.load(Ordering::Relaxed) || paused_cb.load(Ordering::Relaxed) {
                    return;
                }
                let frames = data.len() / channels;
                let mut mono = Vec::with_capacity(frames);
                for f in 0..frames {
                    let mut sum = 0.0f32;
                    for c in 0..channels {
                        sum += data[f * channels + c];
                    }
                    mono.push(sum / channels as f32);
                }
                let _ = tx.try_send(mono);
            },
            err_fn,
            None,
        ),
        SampleFormat::I16 => device.build_input_stream(
            stream_config,
            move |data: &[i16], _| {
                if stop_cb.load(Ordering::Relaxed) || paused_cb.load(Ordering::Relaxed) {
                    return;
                }
                let frames = data.len() / channels;
                let mut mono = Vec::with_capacity(frames);
                for f in 0..frames {
                    let mut sum = 0.0f32;
                    for c in 0..channels {
                        sum += data[f * channels + c] as f32 / 32768.0;
                    }
                    mono.push(sum / channels as f32);
                }
                let _ = tx.try_send(mono);
            },
            err_fn,
            None,
        ),
        SampleFormat::U16 => device.build_input_stream(
            stream_config,
            move |data: &[u16], _| {
                if stop_cb.load(Ordering::Relaxed) || paused_cb.load(Ordering::Relaxed) {
                    return;
                }
                let frames = data.len() / channels;
                let mut mono = Vec::with_capacity(frames);
                for f in 0..frames {
                    let mut sum = 0.0f32;
                    for c in 0..channels {
                        sum += (data[f * channels + c] as f32 - 32768.0) / 32768.0;
                    }
                    mono.push(sum / channels as f32);
                }
                let _ = tx.try_send(mono);
            },
            err_fn,
            None,
        ),
        SampleFormat::I32 => device.build_input_stream(
            stream_config,
            move |data: &[i32], _| {
                if stop_cb.load(Ordering::Relaxed) || paused_cb.load(Ordering::Relaxed) {
                    return;
                }
                let frames = data.len() / channels;
                let mut mono = Vec::with_capacity(frames);
                for f in 0..frames {
                    let mut sum = 0.0f32;
                    for c in 0..channels {
                        sum += data[f * channels + c] as f32 / 2147483648.0;
                    }
                    mono.push(sum / channels as f32);
                }
                let _ = tx.try_send(mono);
            },
            err_fn,
            None,
        ),
        _ => device.build_input_stream(
            stream_config,
            move |data: &[f32], _| {
                if stop_cb.load(Ordering::Relaxed) || paused_cb.load(Ordering::Relaxed) {
                    return;
                }
                let frames = data.len() / channels;
                let mut mono = Vec::with_capacity(frames);
                for f in 0..frames {
                    let mut sum = 0.0f32;
                    for c in 0..channels {
                        sum += data[f * channels + c];
                    }
                    mono.push(sum / channels as f32);
                }
                let _ = tx.try_send(mono);
            },
            err_fn,
            None,
        ),
    }
    .map_err(|e| format!("build input stream: {e}"))?;

    stream.play().map_err(|e| format!("play stream: {e}"))?;
    Ok(stream)
}

#[allow(clippy::too_many_arguments)]
fn spawn_wav_writer(
    name: &'static str,
    wav_path: PathBuf,
    src_rate: u32,
    rx: std::sync::mpsc::Receiver<Vec<f32>>,
    stop_flag: Arc<AtomicBool>,
    rms_bits: Arc<AtomicU32>,
    samples_written: Arc<AtomicU64>,
    live_tx: Option<SyncSender<Vec<i16>>>,
    fill_gaps: bool,
) -> Result<std::thread::JoinHandle<()>, String> {
    if let Some(parent) = wav_path.parent() {
        fs::create_dir_all(parent).map_err(|e| e.to_string())?;
    }
    let mut wav_file = File::create(&wav_path).map_err(|e| e.to_string())?;
    write_wav_header(&mut wav_file, 0)?;

    std::thread::Builder::new()
        .name(name.into())
        .spawn(move || {
            let mut resampler = if src_rate != TARGET_SAMPLE_RATE {
                SincResampler::new(src_rate, TARGET_SAMPLE_RATE).ok()
            } else {
                None
            };
            let mut clock = TrackClock::new(TARGET_SAMPLE_RATE);
            let mut total_samples: u32 = 0;
            let mut last_flush = Instant::now();
            let mut live_accum: Vec<i16> = Vec::with_capacity(5120);

            while let Ok(chunk) = rx.recv() {
                if !chunk.is_empty() {
                    let sum_sq: f32 = chunk.iter().map(|s| s * s).sum();
                    let rms = (sum_sq / chunk.len() as f32).sqrt();
                    rms_bits.store(rms.to_bits(), Ordering::Relaxed);
                }

                let out_samples = if let Some(rs) = resampler.as_mut() {
                    rs.process(&chunk)
                } else {
                    chunk
                };

                if fill_gaps {
                    let pad = clock.gap_samples_before(out_samples.len(), Instant::now());
                    if pad > 0 && pad < TARGET_SAMPLE_RATE as usize * 30 {
                        let zeros = vec![0u8; pad * 2];
                        let _ = wav_file.write_all(&zeros);
                        total_samples = total_samples.saturating_add(pad as u32);
                    }
                }

                let mut bytes = Vec::with_capacity(out_samples.len() * 2);
                for s in out_samples {
                    let v = (s * 32767.0).clamp(-32768.0, 32767.0) as i16;
                    bytes.extend_from_slice(&v.to_le_bytes());
                    if live_tx.is_some() {
                        live_accum.push(v);
                    }
                    total_samples = total_samples.saturating_add(1);
                }
                let _ = wav_file.write_all(&bytes);
                samples_written.store(total_samples as u64, Ordering::Relaxed);

                // Push ~320 ms (5120 samples at 16 kHz) batches to live recognizer.
                if let Some(ref ltx) = live_tx
                    && live_accum.len() >= 5120
                {
                    let batch = std::mem::replace(&mut live_accum, Vec::with_capacity(5120));
                    let _ = ltx.try_send(batch);
                }

                if last_flush.elapsed() >= WAV_FLUSH_INTERVAL {
                    let _ = write_wav_header(&mut wav_file, total_samples);
                    let _ = wav_file.flush();
                    let _ = std::io::Seek::seek(&mut wav_file, std::io::SeekFrom::End(0));
                    last_flush = Instant::now();
                }

                if stop_flag.load(Ordering::Relaxed) {
                    break;
                }
            }
            if let Some(ref ltx) = live_tx
                && !live_accum.is_empty()
            {
                let _ = ltx.try_send(live_accum);
            }
            let _ = write_wav_header(&mut wav_file, total_samples);
            let _ = wav_file.flush();
        })
        .map_err(|e| format!("spawn writer: {e}"))
}

/// Handle to an active microphone (+ optional computer audio loopback) recording.
pub struct ActiveRecorder {
    stop_flag: Arc<AtomicBool>,
    paused_flag: Arc<AtomicBool>,
    mic_rms_bits: Arc<AtomicU32>,
    comp_rms_bits: Arc<AtomicU32>,
    mic_samples: Arc<AtomicU64>,
    wav_path: PathBuf,
    computer_wav_path: Option<PathBuf>,
    started_at: Instant,
    paused_accum: Duration,
    paused_since: Option<Instant>,
    _mic_stream: Option<cpal::Stream>,
    _comp_stream: Option<cpal::Stream>,
    mic_writer: Option<std::thread::JoinHandle<()>>,
    comp_writer: Option<std::thread::JoinHandle<()>>,
}

impl ActiveRecorder {
    /// Start recording from the default microphone to `wav_path`.
    pub fn start_mic(wav_path: PathBuf) -> Result<Self, String> {
        Self::start_with_options(wav_path, None, None)
    }

    /// Start recording with optional computer-audio loopback track and optional live 16 kHz PCM tap.
    pub fn start_with_options(
        wav_path: PathBuf,
        computer_wav_path: Option<PathBuf>,
        live_tx: Option<SyncSender<Vec<i16>>>,
    ) -> Result<Self, String> {
        let host = cpal::default_host();
        let device = host
            .default_input_device()
            .ok_or_else(|| "No microphone device found.".to_string())?;
        let config = device
            .default_input_config()
            .map_err(|e| format!("Microphone unavailable: {e}"))?;

        let stop_flag = Arc::new(AtomicBool::new(false));
        let paused_flag = Arc::new(AtomicBool::new(false));
        let mic_rms_bits = Arc::new(AtomicU32::new(0));
        let comp_rms_bits = Arc::new(AtomicU32::new(0));
        let mic_samples = Arc::new(AtomicU64::new(0));

        let (tx, rx) = std::sync::mpsc::sync_channel::<Vec<f32>>(64);
        let mic_writer = spawn_wav_writer(
            "shuno-mic-writer",
            wav_path.clone(),
            config.sample_rate(),
            rx,
            Arc::clone(&stop_flag),
            Arc::clone(&mic_rms_bits),
            Arc::clone(&mic_samples),
            live_tx,
            false,
        )?;

        let mic_stream = build_mono_input_stream(
            &device,
            &config,
            tx,
            Arc::clone(&stop_flag),
            Arc::clone(&paused_flag),
        )?;

        // Optional computer-sound loopback capture (WASAPI loopback on Windows).
        let mut comp_stream = None;
        let mut comp_writer = None;
        let mut active_comp_path = None;

        if let Some(comp_path) = computer_wav_path
            && let Some(out_dev) = host.default_output_device()
            && let Ok(out_cfg) = out_dev.default_output_config()
        {
            let (ctx, crx) = std::sync::mpsc::sync_channel::<Vec<f32>>(64);
            let comp_samples = Arc::new(AtomicU64::new(0));
            if let Ok(stream) = build_mono_input_stream(
                &out_dev,
                &out_cfg,
                ctx,
                Arc::clone(&stop_flag),
                Arc::clone(&paused_flag),
            ) && let Ok(handle) = spawn_wav_writer(
                "shuno-comp-writer",
                comp_path.clone(),
                out_cfg.sample_rate(),
                crx,
                Arc::clone(&stop_flag),
                Arc::clone(&comp_rms_bits),
                comp_samples,
                None,
                true,
            ) {
                comp_stream = Some(stream);
                comp_writer = Some(handle);
                active_comp_path = Some(comp_path);
            }
        }

        Ok(Self {
            stop_flag,
            paused_flag,
            mic_rms_bits,
            comp_rms_bits,
            mic_samples,
            wav_path,
            computer_wav_path: active_comp_path,
            started_at: Instant::now(),
            paused_accum: Duration::ZERO,
            paused_since: None,
            _mic_stream: Some(mic_stream),
            _comp_stream: comp_stream,
            mic_writer: Some(mic_writer),
            comp_writer,
        })
    }

    pub fn set_paused(&mut self, paused: bool) {
        let was_paused = self.paused_flag.swap(paused, Ordering::Relaxed);
        if paused && !was_paused {
            self.paused_since = Some(Instant::now());
            self.mic_rms_bits.store(0, Ordering::Relaxed);
            self.comp_rms_bits.store(0, Ordering::Relaxed);
        } else if !paused
            && was_paused
            && let Some(since) = self.paused_since.take()
        {
            self.paused_accum += since.elapsed();
        }
    }

    pub fn is_paused(&self) -> bool {
        self.paused_flag.load(Ordering::Relaxed)
    }

    pub fn elapsed_ms(&self) -> u32 {
        let mut paused = self.paused_accum;
        if let Some(since) = self.paused_since {
            paused += since.elapsed();
        }
        self.started_at
            .elapsed()
            .saturating_sub(paused)
            .as_millis() as u32
    }

    pub fn current_rms(&self) -> f32 {
        f32::from_bits(self.mic_rms_bits.load(Ordering::Relaxed))
    }

    pub fn computer_rms(&self) -> f32 {
        f32::from_bits(self.comp_rms_bits.load(Ordering::Relaxed))
    }

    pub fn has_computer_track(&self) -> bool {
        self.computer_wav_path.is_some()
    }

    pub fn recorded_duration_ms(&self) -> u32 {
        let samples = self.mic_samples.load(Ordering::Relaxed);
        ((samples * 1000) / TARGET_SAMPLE_RATE as u64) as u32
    }

    pub fn stop(self) -> PathBuf {
        let (mic, _comp) = self.stop_tracks();
        mic
    }

    /// Stop recording, flush WAV headers completely, and return `(mic_wav, optional_computer_wav)`.
    pub fn stop_tracks(mut self) -> (PathBuf, Option<PathBuf>) {
        self.stop_flag.store(true, Ordering::Relaxed);
        // Drop streams first so the senders close and writer threads finish cleanly.
        self._mic_stream = None;
        self._comp_stream = None;
        if let Some(h) = self.mic_writer.take() {
            let _ = h.join();
        }
        if let Some(h) = self.comp_writer.take() {
            let _ = h.join();
        }
        (self.wav_path, self.computer_wav_path)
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
        assert_eq!(pad, 6400);
    }

    #[test]
    fn wav_crash_recovery_repairs_header() {
        let p = std::env::temp_dir().join(format!("shuno_recover_{}.wav", std::process::id()));
        {
            let mut f = File::create(&p).unwrap();
            write_wav_header(&mut f, 0).unwrap();
            f.write_all(&vec![0u8; 32_000]).unwrap();
        }
        let dur_ms = repair_wav_header(&p).unwrap();
        assert_eq!(dur_ms, 1000);
        let _ = fs::remove_file(&p);
    }
}

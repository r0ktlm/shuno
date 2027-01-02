//! Audio playback controller & real cpal output player for transcript FLAC/WAV files.

use std::fs::File;
use std::path::Path;
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, AtomicU32, AtomicU64, Ordering};

use cpal::traits::{DeviceTrait, HostTrait, StreamTrait};
use symphonia::core::codecs::CodecParameters;
use symphonia::core::codecs::audio::AudioDecoderOptions;
use symphonia::core::errors::Error as SymphError;
use symphonia::core::formats::FormatOptions;
use symphonia::core::formats::probe::Hint;
use symphonia::core::io::MediaSourceStream;
use symphonia::core::meta::MetadataOptions;

#[derive(Clone, Debug)]
pub struct PlaybackState {
    pub playing: bool,
    pub position_ms: u32,
    pub duration_ms: u32,
    pub speed: f32,
}

impl PlaybackState {
    pub fn new(duration_ms: u32) -> Self {
        Self {
            playing: false,
            position_ms: 0,
            duration_ms,
            speed: 1.0,
        }
    }

    pub fn seek_ms(&mut self, ms: u32) {
        self.position_ms = ms.min(self.duration_ms);
    }

    pub fn skip_by_secs(&mut self, delta_secs: i32) {
        let next = self.position_ms as i64 + delta_secs as i64 * 1000;
        self.position_ms = next.clamp(0, self.duration_ms as i64) as u32;
    }

    pub fn cycle_speed(&mut self) {
        self.speed = match self.speed {
            s if (s - 1.0).abs() < 0.05 => 1.25,
            s if (s - 1.25).abs() < 0.05 => 1.5,
            s if (s - 1.5).abs() < 0.05 => 2.0,
            s if (s - 2.0).abs() < 0.05 => 0.75,
            _ => 1.0,
        };
    }
}

/// Real audio player backed by `symphonia` (decoded mono PCM) + `cpal` output stream.
pub struct AudioPlayer {
    playing: Arc<AtomicBool>,
    // Fractional sample index stored as f64 bits for smooth speed changes.
    cursor_bits: Arc<AtomicU64>,
    speed_bits: Arc<AtomicU32>,
    sample_rate: u32,
    total_samples: usize,
    duration_ms: u32,
    _stream: Option<cpal::Stream>,
}

impl AudioPlayer {
    /// Load a FLAC/WAV/MP3 file into memory for smooth instant seeking and speed control.
    pub fn load(path: &Path) -> Result<Self, String> {
        let (samples, src_rate) = decode_file_mono_f32(path)?;
        let total_samples = samples.len();
        let duration_ms = ((total_samples as u64 * 1000) / src_rate.max(1) as u64) as u32;

        let host = cpal::default_host();
        let device = host
            .default_output_device()
            .ok_or_else(|| "No audio output device available.".to_string())?;
        let out_cfg = device
            .default_output_config()
            .map_err(|e| format!("Output audio config failed: {e}"))?;
        let out_rate = out_cfg.sample_rate();
        let out_channels = (out_cfg.channels() as usize).max(1);

        let playing = Arc::new(AtomicBool::new(false));
        let cursor_bits = Arc::new(AtomicU64::new(0.0f64.to_bits()));
        let speed_bits = Arc::new(AtomicU32::new(1.0f32.to_bits()));

        let samples_arc = Arc::new(samples);
        let play_cb = Arc::clone(&playing);
        let cur_cb = Arc::clone(&cursor_bits);
        let spd_cb = Arc::clone(&speed_bits);
        let ratio = src_rate as f64 / out_rate.max(1) as f64;

        let stream_cfg: cpal::StreamConfig = out_cfg.into();
        let stream = device
            .build_output_stream(
                stream_cfg,
                move |data: &mut [f32], _| {
                    if !play_cb.load(Ordering::Relaxed) || samples_arc.is_empty() {
                        data.fill(0.0);
                        return;
                    }
                    let speed = f32::from_bits(spd_cb.load(Ordering::Relaxed)) as f64;
                    let step = ratio * speed;
                    let mut pos = f64::from_bits(cur_cb.load(Ordering::Relaxed));
                    let len = samples_arc.len();

                    for frame in data.chunks_mut(out_channels) {
                        let idx = pos as usize;
                        if idx >= len {
                            frame.fill(0.0);
                            play_cb.store(false, Ordering::Relaxed);
                            pos = len as f64;
                        } else {
                            let s0 = samples_arc[idx];
                            let s1 = samples_arc.get(idx + 1).copied().unwrap_or(s0);
                            let frac = (pos - idx as f64) as f32;
                            let val = s0 + (s1 - s0) * frac;
                            frame.fill(val);
                            pos += step;
                        }
                    }
                    cur_cb.store(pos.to_bits(), Ordering::Relaxed);
                },
                |err| tracing::warn!("Audio playback error: {err}"),
                None,
            )
            .map_err(|e| format!("build output stream: {e}"))?;
        stream.play().map_err(|e| format!("start output stream: {e}"))?;

        Ok(Self {
            playing,
            cursor_bits,
            speed_bits,
            sample_rate: src_rate,
            total_samples,
            duration_ms,
            _stream: Some(stream),
        })
    }

    pub fn set_playing(&self, play: bool) {
        if play && self.position_ms() >= self.duration_ms.saturating_sub(150) {
            self.seek_ms(0);
        }
        self.playing.store(play, Ordering::Relaxed);
    }

    pub fn is_playing(&self) -> bool {
        self.playing.load(Ordering::Relaxed)
    }

    pub fn seek_ms(&self, ms: u32) {
        let clamped = ms.min(self.duration_ms);
        let sample_pos = (clamped as f64 / 1000.0) * self.sample_rate as f64;
        self.cursor_bits.store(
            sample_pos.min(self.total_samples as f64).to_bits(),
            Ordering::Relaxed,
        );
    }

    pub fn skip_by_secs(&self, delta_secs: i32) {
        let cur = self.position_ms() as i64;
        let next = (cur + delta_secs as i64 * 1000).clamp(0, self.duration_ms as i64) as u32;
        self.seek_ms(next);
    }

    pub fn set_speed(&self, speed: f32) {
        self.speed_bits
            .store(speed.clamp(0.5, 2.5).to_bits(), Ordering::Relaxed);
    }

    pub fn speed(&self) -> f32 {
        f32::from_bits(self.speed_bits.load(Ordering::Relaxed))
    }

    pub fn position_ms(&self) -> u32 {
        let pos = f64::from_bits(self.cursor_bits.load(Ordering::Relaxed));
        ((pos / self.sample_rate.max(1) as f64) * 1000.0) as u32
    }

    pub fn duration_ms(&self) -> u32 {
        self.duration_ms
    }
}

fn decode_file_mono_f32(path: &Path) -> Result<(Vec<f32>, u32), String> {
    let file = File::open(path).map_err(|e| format!("open audio: {e}"))?;
    let mss = MediaSourceStream::new(Box::new(file), Default::default());
    let mut hint = Hint::new();
    if let Some(ext) = path.extension().and_then(|e| e.to_str()) {
        hint.with_extension(ext);
    }
    let mut format = symphonia::default::get_probe()
        .probe(
            &hint,
            mss,
            FormatOptions::default(),
            MetadataOptions::default(),
        )
        .map_err(|e| format!("probe audio: {e}"))?;

    let (track_id, audio_params) = format
        .tracks()
        .iter()
        .find_map(|t| match &t.codec_params {
            Some(CodecParameters::Audio(ap)) => Some((t.id, ap.clone())),
            _ => None,
        })
        .ok_or_else(|| "No audio track".to_string())?;

    let sample_rate = audio_params.sample_rate.unwrap_or(16_000);
    let channels = audio_params
        .channels
        .as_ref()
        .map(|c| c.count())
        .unwrap_or(1)
        .max(1);

    let mut decoder = symphonia::default::get_codecs()
        .make_audio_decoder(&audio_params, &AudioDecoderOptions::default())
        .map_err(|e| format!("audio decoder: {e}"))?;

    let mut interleaved = Vec::new();
    let mut mono = Vec::new();

    loop {
        let packet = match format.next_packet() {
            Ok(Some(p)) => p,
            Ok(None) => break,
            Err(SymphError::IoError(e)) if e.kind() == std::io::ErrorKind::UnexpectedEof => break,
            Err(SymphError::ResetRequired) => continue,
            Err(_) => break,
        };
        if packet.track_id != track_id {
            continue;
        }
        let Ok(decoded) = decoder.decode(&packet) else {
            continue;
        };
        let ch = decoded.num_planes().max(channels).max(1);
        let total = decoded.samples_interleaved();
        if total == 0 {
            continue;
        }
        interleaved.resize(total, 0.0);
        decoded.copy_to_slice_interleaved(&mut interleaved[..]);
        let frames = total / ch;
        mono.reserve(frames);
        for f in 0..frames {
            let mut sum = 0.0f32;
            for c in 0..ch {
                sum += interleaved[f * ch + c];
            }
            mono.push(sum / ch as f32);
        }
    }

    Ok((mono, sample_rate))
}

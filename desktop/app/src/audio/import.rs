//! Streaming media file decoder (Symphonia 0.6) -> 16 kHz mono 16-bit WAV.
//!
//! Supports mp3, m4a/mp4 (AAC-LC, ALAC), wav, flac, ogg, mkv, webm.
//! Decodes packet-by-packet so large recordings never load entirely into RAM.

use std::fs::File;
use std::io::{Seek, SeekFrom, Write};
use std::path::Path;

use shuno_core::audio::SincResampler;
use symphonia::core::codecs::CodecParameters;
use symphonia::core::codecs::audio::AudioDecoderOptions;
use symphonia::core::errors::Error as SymphError;
use symphonia::core::formats::FormatOptions;
use symphonia::core::formats::probe::Hint;
use symphonia::core::io::MediaSourceStream;
use symphonia::core::meta::MetadataOptions;

pub const TARGET_SAMPLE_RATE: u32 = 16_000;

pub const SUPPORTED_EXTENSIONS: &[&str] = &[
    "mp3", "m4a", "mp4", "wav", "flac", "ogg", "opus", "mkv", "webm",
];

#[allow(dead_code)]
pub fn is_supported_extension(path: &Path) -> bool {
    path.extension()
        .and_then(|e| e.to_str())
        .map(|ext| SUPPORTED_EXTENSIONS.contains(&ext.to_lowercase().as_str()))
        .unwrap_or(false)
}

/// Write a standard 44-byte RIFF/WAVE header for 16 kHz mono 16-bit PCM.
pub fn write_wav_header<W: Write + Seek>(writer: &mut W, num_samples: u32) -> Result<(), String> {
    let data_bytes = num_samples.saturating_mul(2);
    let riff_size = 36u32.saturating_add(data_bytes);
    writer.seek(SeekFrom::Start(0)).map_err(|e| e.to_string())?;
    writer.write_all(b"RIFF").map_err(|e| e.to_string())?;
    writer
        .write_all(&riff_size.to_le_bytes())
        .map_err(|e| e.to_string())?;
    writer.write_all(b"WAVE").map_err(|e| e.to_string())?;
    writer.write_all(b"fmt ").map_err(|e| e.to_string())?;
    writer.write_all(&16u32.to_le_bytes()).map_err(|e| e.to_string())?;
    writer.write_all(&1u16.to_le_bytes()).map_err(|e| e.to_string())?;
    writer.write_all(&1u16.to_le_bytes()).map_err(|e| e.to_string())?;
    writer
        .write_all(&TARGET_SAMPLE_RATE.to_le_bytes())
        .map_err(|e| e.to_string())?;
    writer
        .write_all(&(TARGET_SAMPLE_RATE * 2).to_le_bytes())
        .map_err(|e| e.to_string())?;
    writer.write_all(&2u16.to_le_bytes()).map_err(|e| e.to_string())?;
    writer.write_all(&16u16.to_le_bytes()).map_err(|e| e.to_string())?;
    writer.write_all(b"data").map_err(|e| e.to_string())?;
    writer
        .write_all(&data_bytes.to_le_bytes())
        .map_err(|e| e.to_string())?;
    Ok(())
}

/// Decode any supported audio/video file piece-by-piece into a 16 kHz mono WAV.
/// Returns total duration in milliseconds.
pub fn decode_to_wav_16k(input_path: &Path, output_wav: &Path) -> Result<u32, String> {
    let file = File::open(input_path)
        .map_err(|e| format!("Could not open {}: {e}", input_path.display()))?;
    let mss = MediaSourceStream::new(Box::new(file), Default::default());

    let mut hint = Hint::new();
    if let Some(ext) = input_path.extension().and_then(|e| e.to_str()) {
        hint.with_extension(ext);
    }

    let mut format = symphonia::default::get_probe()
        .probe(
            &hint,
            mss,
            FormatOptions::default(),
            MetadataOptions::default(),
        )
        .map_err(|_| {
            "এই ধরনের ফাইল পড়তে পারি না। MP3 বা WAV করে দাও। (Unsupported media format; convert to MP3 or WAV.)".to_string()
        })?;

    let (track_id, audio_params) = format
        .tracks()
        .iter()
        .find_map(|t| match &t.codec_params {
            Some(CodecParameters::Audio(ap)) => Some((t.id, ap.clone())),
            _ => None,
        })
        .ok_or_else(|| "No audio track found in file.".to_string())?;

    let sample_rate = audio_params
        .sample_rate
        .ok_or_else(|| "Unknown sample rate in media file.".to_string())?;
    let channels = audio_params
        .channels
        .as_ref()
        .map(|c| c.count())
        .unwrap_or(1)
        .max(1);

    let mut decoder = symphonia::default::get_codecs()
        .make_audio_decoder(&audio_params, &AudioDecoderOptions::default())
        .map_err(|_| {
            "এই ধরনের ফাইল পড়তে পারি না। MP3 বা WAV করে দাও। (Unsupported audio codec; convert to MP3 or WAV.)".to_string()
        })?;

    if let Some(parent) = output_wav.parent() {
        std::fs::create_dir_all(parent).map_err(|e| format!("mkdir {}: {e}", parent.display()))?;
    }
    let mut out = File::create(output_wav)
        .map_err(|e| format!("create {}: {e}", output_wav.display()))?;
    write_wav_header(&mut out, 0)?;

    let mut resampler = if sample_rate != TARGET_SAMPLE_RATE {
        Some(
            SincResampler::new(sample_rate, TARGET_SAMPLE_RATE)
                .map_err(|e| format!("resampler init: {e}"))?,
        )
    } else {
        None
    };

    let mut interleaved: Vec<f32> = Vec::new();
    let mut mono_chunk: Vec<f32> = Vec::new();
    let mut total_out_samples: u32 = 0;

    loop {
        let packet = match format.next_packet() {
            Ok(Some(p)) => p,
            Ok(None) => break,
            Err(SymphError::IoError(e)) if e.kind() == std::io::ErrorKind::UnexpectedEof => break,
            Err(SymphError::ResetRequired) => continue,
            Err(e) => return Err(format!("Media read error: {e}")),
        };
        if packet.track_id != track_id {
            continue;
        }
        let decoded = match decoder.decode(&packet) {
            Ok(d) => d,
            Err(SymphError::DecodeError(_)) => continue,
            Err(e) => return Err(format!("Decode error: {e}")),
        };

        let ch = decoded.num_planes().max(channels).max(1);
        let total_interleaved = decoded.samples_interleaved();
        if total_interleaved == 0 {
            continue;
        }
        interleaved.resize(total_interleaved, 0.0);
        decoded.copy_to_slice_interleaved(&mut interleaved[..]);

        mono_chunk.clear();
        let frames = total_interleaved / ch;
        mono_chunk.reserve(frames);
        for f in 0..frames {
            let mut sum = 0.0f32;
            for c in 0..ch {
                sum += interleaved[f * ch + c];
            }
            mono_chunk.push(sum / ch as f32);
        }

        let resampled: Vec<f32> = if let Some(rs) = resampler.as_mut() {
            rs.process(&mono_chunk)
        } else {
            mono_chunk.clone()
        };

        let mut pcm_bytes = Vec::with_capacity(resampled.len() * 2);
        for s in resampled {
            let clamped = (s * 32767.0).clamp(-32768.0, 32767.0) as i16;
            pcm_bytes.extend_from_slice(&clamped.to_le_bytes());
            total_out_samples = total_out_samples.saturating_add(1);
        }
        out.write_all(&pcm_bytes).map_err(|e| e.to_string())?;
    }

    write_wav_header(&mut out, total_out_samples)?;
    out.flush().map_err(|e| e.to_string())?;

    let duration_ms = ((total_out_samples as u64 * 1000) / TARGET_SAMPLE_RATE as u64) as u32;
    Ok(duration_ms)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reject_invalid_file_cleanly() {
        let bad = std::env::temp_dir().join(format!("shuno_bad_media_{}.xyz", std::process::id()));
        let out = std::env::temp_dir().join(format!("shuno_bad_out_{}.wav", std::process::id()));
        std::fs::write(&bad, b"not an audio file").unwrap();
        let res = decode_to_wav_16k(&bad, &out);
        assert!(res.is_err());
        let _ = std::fs::remove_file(&bad);
        let _ = std::fs::remove_file(&out);
    }

    #[test]
    fn wav_decode_roundtrip() {
        let src = std::env::temp_dir().join(format!("shuno_src_{}.wav", std::process::id()));
        let dst = std::env::temp_dir().join(format!("shuno_dst_{}.wav", std::process::id()));
        {
            let mut f = File::create(&src).unwrap();
            write_wav_header(&mut f, 16_000).unwrap();
            let silence = vec![0u8; 32_000];
            f.write_all(&silence).unwrap();
        }
        let dur_ms = decode_to_wav_16k(&src, &dst).unwrap();
        assert!((900..=1100).contains(&dur_ms), "unexpected duration {dur_ms}");
        let _ = std::fs::remove_file(&src);
        let _ = std::fs::remove_file(&dst);
    }
}

//! Pure-Rust FLAC storage using `flacenc` with verification before deleting temp WAV.

use std::fs;
use std::path::Path;

use flacenc::bitsink::ByteSink;
use flacenc::component::BitRepr;
use flacenc::config;
use flacenc::error::Verify;
use flacenc::source::MemSource;

use crate::audio::import::TARGET_SAMPLE_RATE;

/// Encode a 16 kHz mono 16-bit PCM WAV file into a verified FLAC file.
pub fn encode_wav_to_flac(wav_path: &Path, flac_path: &Path) -> Result<(), String> {
    let raw = fs::read(wav_path).map_err(|e| format!("read wav: {e}"))?;
    if raw.len() <= 44 {
        return Err("WAV file too small to encode to FLAC".into());
    }
    let pcm_bytes = &raw[44..];
    let mut samples: Vec<i32> = Vec::with_capacity(pcm_bytes.len() / 2);
    for chunk in pcm_bytes.as_chunks::<2>().0 {
        samples.push(i16::from_le_bytes(*chunk) as i32);
    }

    let cfg = config::Encoder::default()
        .into_verified()
        .map_err(|(_, e)| format!("flac config: {e:?}"))?;
    let source = MemSource::from_samples(&samples, 1, 16, TARGET_SAMPLE_RATE as usize);
    let flac_stream = flacenc::encode_with_fixed_block_size(&cfg, source, cfg.block_size)
        .map_err(|e| format!("flac encode: {e:?}"))?;

    let mut sink = ByteSink::new();
    flac_stream
        .write(&mut sink)
        .map_err(|e| format!("flac write: {e:?}"))?;

    if let Some(parent) = flac_path.parent() {
        fs::create_dir_all(parent).map_err(|e| e.to_string())?;
    }
    let bytes = sink.as_slice();
    if bytes.len() < 4 || &bytes[0..4] != b"fLaC" {
        return Err("Generated FLAC stream failed magic header check".into());
    }
    fs::write(flac_path, bytes).map_err(|e| format!("write flac: {e}"))?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::audio::import::write_wav_header;
    use std::io::Write;

    #[test]
    fn encodes_valid_flac_file() {
        let wav = std::env::temp_dir().join(format!("shuno_flac_src_{}.wav", std::process::id()));
        let flac = std::env::temp_dir().join(format!("shuno_flac_out_{}.flac", std::process::id()));
        {
            let mut f = fs::File::create(&wav).unwrap();
            write_wav_header(&mut f, 4096).unwrap();
            let pcm: Vec<u8> = (0..4096i16)
                .flat_map(|i| ((i.wrapping_mul(17)) % 1000).to_le_bytes())
                .collect();
            f.write_all(&pcm).unwrap();
        }
        encode_wav_to_flac(&wav, &flac).unwrap();
        let data = fs::read(&flac).unwrap();
        assert!(data.starts_with(b"fLaC"));
        let _ = fs::remove_file(&wav);
        let _ = fs::remove_file(&flac);
    }
}

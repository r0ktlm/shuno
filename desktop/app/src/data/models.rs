//! Model inventory, SHA-256 verification, and atomic unpacking.
//!
//! Slim desktop binaries bundle core `tinylid.bin.gz` + `silero_vad.onnx.gz`
//! (`--features bundled-core`), while Bangla and English download on demand on
//! first start. Offline CI/self-builds can enable `--features bundled-models`
//! to bundle all four files inside the binary.

use std::fs;
use std::io::{Read, Write};
use std::path::{Path, PathBuf};

use flate2::read::GzDecoder;
use sha2::{Digest, Sha256};
use shuno_core::ModelPaths;

#[derive(Clone, Copy, Debug)]
pub struct BuiltinModelSpec {
    pub code: &'static str,
    pub gz_name: &'static str,
    pub unpacked_name: &'static str,
    pub gz_bytes: u64,
    pub unpacked_bytes: u64,
    pub gz_sha256: &'static str,
}

pub const SPEC_BN: BuiltinModelSpec = BuiltinModelSpec {
    code: "bn",
    gz_name: "bn.tzf.gz",
    unpacked_name: "bn.tzf",
    gz_bytes: 35_834_382,
    unpacked_bytes: 40_115_488,
    gz_sha256: "acf676cdf33b97072f83224a5af7af105f1a4d86d7e448b6a4afc5d387cba791",
};

pub const SPEC_EN: BuiltinModelSpec = BuiltinModelSpec {
    code: "en",
    gz_name: "en-ru-uk.tzf.gz",
    unpacked_name: "en-ru-uk.tzf",
    gz_bytes: 33_400_935,
    unpacked_bytes: 38_257_705,
    gz_sha256: "5215d4e6c90b9c119f1267862d83833ba5b6ea9c28c5df4ebefe4265e26f2f53",
};

pub const SPEC_LID: BuiltinModelSpec = BuiltinModelSpec {
    code: "tinylid",
    gz_name: "tinylid.bin.gz",
    unpacked_name: "tinylid.bin",
    gz_bytes: 3_877_996,
    unpacked_bytes: 4_443_098,
    gz_sha256: "40237963d6012b31ac8a62a3efe887f0a1a1a07ed6dd99bf0b3e48b739029876",
};

pub const SPEC_VAD: BuiltinModelSpec = BuiltinModelSpec {
    code: "silero-vad",
    gz_name: "silero_vad.onnx.gz",
    unpacked_name: "silero_vad.onnx",
    gz_bytes: 1_936_861,
    unpacked_bytes: 2_204_103,
    gz_sha256: "4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13",
};

#[cfg(feature = "bundled-core")]
const EMBED_LID: &[u8] = include_bytes!(concat!(
    env!("SHUNO_MODELS_CACHE_DIR"),
    "/tinylid.bin.gz"
));

#[cfg(feature = "bundled-core")]
const EMBED_VAD: &[u8] = include_bytes!(concat!(
    env!("SHUNO_MODELS_CACHE_DIR"),
    "/silero_vad.onnx.gz"
));

#[cfg(feature = "bundled-models")]
const EMBED_BN: &[u8] = include_bytes!(concat!(
    env!("SHUNO_MODELS_CACHE_DIR"),
    "/bn.tzf.gz"
));

#[cfg(feature = "bundled-models")]
const EMBED_EN: &[u8] = include_bytes!(concat!(
    env!("SHUNO_MODELS_CACHE_DIR"),
    "/en-ru-uk.tzf.gz"
));

/// Unpack any embedded models that are missing or damaged in `dir`.
pub fn ensure_bundled_models(dir: &Path) -> Result<(), String> {
    fs::create_dir_all(dir).map_err(|e| format!("create models dir: {e}"))?;

    #[cfg(feature = "bundled-core")]
    {
        ensure_one_embedded(dir, &SPEC_LID, EMBED_LID)?;
        ensure_one_embedded(dir, &SPEC_VAD, EMBED_VAD)?;
    }

    #[cfg(feature = "bundled-models")]
    {
        ensure_one_embedded(dir, &SPEC_BN, EMBED_BN)?;
        ensure_one_embedded(dir, &SPEC_EN, EMBED_EN)?;
    }

    Ok(())
}

#[allow(dead_code)]
fn ensure_one_embedded(dir: &Path, spec: &BuiltinModelSpec, gz_data: &[u8]) -> Result<(), String> {
    let target = dir.join(spec.unpacked_name);
    if is_valid_unpacked(&target, spec.unpacked_bytes) {
        return Ok(());
    }
    verify_and_unpack_gz_bytes(gz_data, spec.gz_sha256, spec.unpacked_bytes, &target)
}

pub fn is_valid_unpacked(path: &Path, expected_bytes: u64) -> bool {
    fs::metadata(path)
        .map(|m| m.is_file() && m.len() == expected_bytes)
        .unwrap_or(false)
}

pub fn verify_and_unpack_gz_bytes(
    gz_data: &[u8],
    expected_sha256: &str,
    expected_unpacked_bytes: u64,
    dest: &Path,
) -> Result<(), String> {
    let mut hasher = Sha256::new();
    hasher.update(gz_data);
    let actual_sha = format!("{:x}", hasher.finalize());
    if !expected_sha256.is_empty() && actual_sha != expected_sha256 {
        return Err(format!(
            "SHA-256 mismatch for {}: expected {expected_sha256}, got {actual_sha}",
            dest.display()
        ));
    }

    if let Some(parent) = dest.parent() {
        fs::create_dir_all(parent).map_err(|e| format!("mkdir {}: {e}", parent.display()))?;
    }
    let tmp = dest.with_extension("tmp");
    let mut decoder = GzDecoder::new(gz_data);
    let mut out = fs::File::create(&tmp).map_err(|e| format!("create {}: {e}", tmp.display()))?;
    let mut buf = [0u8; 64 * 1024];
    let mut written = 0u64;
    loop {
        let n = decoder
            .read(&mut buf)
            .map_err(|e| format!("gunzip {}: {e}", dest.display()))?;
        if n == 0 {
            break;
        }
        out.write_all(&buf[..n])
            .map_err(|e| format!("write {}: {e}", tmp.display()))?;
        written += n as u64;
    }
    out.flush().map_err(|e| format!("flush: {e}"))?;
    drop(out);

    if expected_unpacked_bytes > 0 && written != expected_unpacked_bytes {
        let _ = fs::remove_file(&tmp);
        return Err(format!(
            "Unpacked size mismatch for {}: expected {expected_unpacked_bytes}, got {written}",
            dest.display()
        ));
    }

    fs::rename(&tmp, dest).map_err(|e| format!("rename {}: {e}", dest.display()))?;
    Ok(())
}

/// Resolve current `ModelPaths` from `models_dir`.
pub fn resolve_model_paths(dir: &Path) -> ModelPaths {
    let bn_path = dir.join(SPEC_BN.unpacked_name);
    let en_path = dir.join(SPEC_EN.unpacked_name);
    let lid_path = dir.join(SPEC_LID.unpacked_name);
    let vad_path = dir.join(SPEC_VAD.unpacked_name);

    ModelPaths {
        bn: bn_path.is_file().then(|| bn_path.to_string_lossy().into_owned()),
        en: en_path.is_file().then(|| en_path.to_string_lossy().into_owned()),
        lid: lid_path.to_string_lossy().into_owned(),
        vad: vad_path.to_string_lossy().into_owned(),
    }
}

pub fn model_status_summary(dir: &Path) -> Vec<(&'static str, PathBuf, bool)> {
    vec![
        ("Bangla (bn)", dir.join(SPEC_BN.unpacked_name), dir.join(SPEC_BN.unpacked_name).is_file()),
        ("English (en)", dir.join(SPEC_EN.unpacked_name), dir.join(SPEC_EN.unpacked_name).is_file()),
        ("Language ID (tinylid)", dir.join(SPEC_LID.unpacked_name), dir.join(SPEC_LID.unpacked_name).is_file()),
        ("Voice Activity (silero_vad)", dir.join(SPEC_VAD.unpacked_name), dir.join(SPEC_VAD.unpacked_name).is_file()),
    ]
}

#[cfg(test)]
mod tests {
    use super::*;
    use flate2::Compression;
    use flate2::write::GzEncoder;

    #[test]
    fn verify_and_unpack_roundtrip() {
        let payload = b"hello shuno model payload";
        let mut enc = GzEncoder::new(Vec::new(), Compression::default());
        enc.write_all(payload).unwrap();
        let gz = enc.finish().unwrap();

        let mut hasher = Sha256::new();
        hasher.update(&gz);
        let sha = format!("{:x}", hasher.finalize());

        let dest = std::env::temp_dir().join(format!("shuno_unpack_test_{}.bin", std::process::id()));
        verify_and_unpack_gz_bytes(&gz, &sha, payload.len() as u64, &dest).unwrap();
        assert_eq!(fs::read(&dest).unwrap(), payload);

        // Wrong SHA must fail.
        let err = verify_and_unpack_gz_bytes(&gz, "deadbeef", payload.len() as u64, &dest);
        assert!(err.is_err());

        let _ = fs::remove_file(&dest);
    }
}

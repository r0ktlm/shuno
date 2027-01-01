//! On-demand speech language catalog and downloader.
//!
//! PRIVACY RULE: This file and `data/updates.rs` are the ONLY files in the
//! entire desktop app permitted to perform network requests.

use std::collections::BTreeMap;
use std::fs;
use std::io::Read;
use std::path::Path;

use serde::{Deserialize, Serialize};

use crate::data::models::{SPEC_BN, SPEC_EN, SPEC_LID, SPEC_VAD, verify_and_unpack_gz_bytes};

pub const MODELS_JSON_URL: &str =
    "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models.json";
pub const MODELS_BASE_URL: &str =
    "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models";

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct CatalogEntry {
    pub languages: Vec<String>,
    pub model: String,
    pub version: u32,
}

#[derive(Clone, Debug)]
pub struct LanguageItem {
    pub code: String,
    pub native_name: String,
    pub display_name_bn: String,
    pub display_name_en: String,
    pub file_name: String,
    pub url: String,
    pub expected_sha256: Option<String>,
    pub expected_unpacked_bytes: u64,
    pub installed: bool,
}

#[derive(Clone, Copy, Debug)]
pub struct DownloadProgress {
    pub downloaded_bytes: u64,
    pub total_bytes: u64,
    pub percent: u8,
}

/// Resolve per-code best entry with `version <= lib_version` per TinyASR spec.
pub fn resolve_catalog(entries: &[CatalogEntry], lib_version: u32) -> BTreeMap<String, CatalogEntry> {
    let mut best: BTreeMap<String, CatalogEntry> = BTreeMap::new();
    for e in entries {
        if e.version > lib_version {
            continue;
        }
        for code in &e.languages {
            let key = code.to_lowercase().replace('_', "-");
            let replace = match best.get(&key) {
                None => true,
                Some(prev) => e.version > prev.version,
            };
            if replace {
                best.insert(key, e.clone());
            }
        }
    }
    best
}

pub fn default_languages(models_dir: &Path) -> Vec<LanguageItem> {
    let builtin = [
        ("bn", "বাংলা", "বাংলা", "Bengali", SPEC_BN.unpacked_name, SPEC_BN.gz_name, Some(SPEC_BN.gz_sha256), SPEC_BN.unpacked_bytes),
        ("en", "English", "ইংরেজি", "English", SPEC_EN.unpacked_name, SPEC_EN.gz_name, Some(SPEC_EN.gz_sha256), SPEC_EN.unpacked_bytes),
        ("hi", "हिन्दी", "হিন্দি", "Hindi", "hi-mr-ur.tzf", "hi-mr-ur.tzf.gz", None, 0),
        ("ar", "العربية", "আরবি", "Arabic", "ar.tzf", "ar.tzf.gz", None, 0),
        ("es", "Español", "স্প্যানিশ", "Spanish", "es-it-pt.tzf", "es-it-pt.tzf.gz", None, 0),
        ("fr", "Français", "ফরাসি", "French", "fr-de.tzf", "fr-de.tzf.gz", None, 0),
        ("ur", "اردو", "উর্দু", "Urdu", "hi-mr-ur.tzf", "hi-mr-ur.tzf.gz", None, 0),
        ("ja", "日本語", "জাপানি", "Japanese", "ja.tzf", "ja.tzf.gz", None, 0),
        ("ko", "한국어", "কোরিয়ান", "Korean", "ko.tzf", "ko.tzf.gz", None, 0),
    ];

    builtin
        .into_iter()
        .map(|(code, native, bn, en, unpacked, gz, sha, unpacked_bytes)| LanguageItem {
            code: code.to_string(),
            native_name: native.to_string(),
            display_name_bn: bn.to_string(),
            display_name_en: en.to_string(),
            file_name: unpacked.to_string(),
            url: format!("{MODELS_BASE_URL}/{gz}"),
            expected_sha256: sha.map(String::from),
            expected_unpacked_bytes: unpacked_bytes,
            installed: models_dir.join(unpacked).is_file(),
        })
        .collect()
}

/// Fetch live `models.json` from HuggingFace when the user opens the Languages page.
pub fn fetch_remote_catalog() -> Result<Vec<CatalogEntry>, String> {
    let mut resp = ureq::get(MODELS_JSON_URL)
        .call()
        .map_err(|e| format!("Failed to fetch language list: {e}"))?;
    let body = resp
        .body_mut()
        .read_to_string()
        .map_err(|e| format!("Failed to read language list: {e}"))?;
    serde_json::from_str(&body).map_err(|e| format!("Invalid models.json: {e}"))
}

/// Download a `.gz` model file with live progress, verify SHA-256 (when known), and unpack atomically.
pub fn download_and_install_model<F>(
    url: &str,
    dest_path: &Path,
    expected_sha256: Option<&str>,
    expected_unpacked_bytes: u64,
    mut on_progress: F,
) -> Result<(), String>
where
    F: FnMut(DownloadProgress),
{
    let resp = ureq::get(url)
        .call()
        .map_err(|e| format!("Download failed ({url}): {e}"))?;

    let total_bytes = resp
        .headers()
        .get("content-length")
        .and_then(|v| v.to_str().ok())
        .and_then(|s| s.parse::<u64>().ok())
        .unwrap_or(0);

    let mut reader = resp.into_body().into_reader();
    let mut gz_buf = Vec::with_capacity(total_bytes.min(48 * 1024 * 1024) as usize);
    let mut chunk = [0u8; 64 * 1024];
    let mut downloaded = 0u64;

    loop {
        let n = reader
            .read(&mut chunk)
            .map_err(|e| format!("Read stream failed: {e}"))?;
        if n == 0 {
            break;
        }
        gz_buf.extend_from_slice(&chunk[..n]);
        downloaded += n as u64;
        let percent = downloaded
            .saturating_mul(100)
            .checked_div(total_bytes)
            .unwrap_or(0)
            .min(100) as u8;
        on_progress(DownloadProgress {
            downloaded_bytes: downloaded,
            total_bytes,
            percent,
        });
    }

    verify_and_unpack_gz_bytes(
        &gz_buf,
        expected_sha256.unwrap_or(""),
        expected_unpacked_bytes,
        dest_path,
    )
}

/// Ensure core VAD + LID models exist (downloading if not bundled).
pub fn ensure_core_models<F>(models_dir: &Path, mut on_progress: F) -> Result<(), String>
where
    F: FnMut(&str, DownloadProgress),
{
    for spec in [&SPEC_VAD, &SPEC_LID] {
        let dest = models_dir.join(spec.unpacked_name);
        if !dest.is_file() {
            let url = format!("{MODELS_BASE_URL}/{}", spec.gz_name);
            download_and_install_model(
                &url,
                &dest,
                Some(spec.gz_sha256),
                spec.unpacked_bytes,
                |p| on_progress(spec.code, p),
            )?;
        }
    }
    Ok(())
}

pub fn remove_installed_model(models_dir: &Path, file_name: &str) -> Result<(), String> {
    let p = models_dir.join(file_name);
    if p.is_file() {
        fs::remove_file(&p).map_err(|e| format!("remove {}: {e}", p.display()))?;
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn resolve_catalog_respects_version_rule() {
        let entries = vec![
            CatalogEntry {
                languages: vec!["en".into(), "ru".into(), "uk".into()],
                model: "v10.tzf.gz".into(),
                version: 10,
            },
            CatalogEntry {
                languages: vec!["uk".into()],
                model: "v11.tzf.gz".into(),
                version: 11,
            },
        ];
        let v10 = resolve_catalog(&entries, 10);
        assert_eq!(v10["uk"].model, "v10.tzf.gz");

        let v11 = resolve_catalog(&entries, 11);
        assert_eq!(v11["uk"].model, "v11.tzf.gz");
        assert_eq!(v11["en"].model, "v10.tzf.gz");
    }
}

//! On-demand speech language catalog (full TinyASR v10 catalog) and downloader.
//!
//! PRIVACY RULE: This file and `data/updates.rs` are the ONLY files in the
//! entire desktop app permitted to perform network requests.

use std::collections::BTreeMap;
use std::fs;
use std::io::Read;
use std::path::Path;

use serde::{Deserialize, Serialize};

use crate::brand;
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
    pub size_label: String,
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

/// Full verified TinyASR v10 language catalog (all 55 languages from `models.json`).
pub fn default_languages(models_dir: &Path) -> Vec<LanguageItem> {
    #[allow(clippy::type_complexity)]
    let builtin: &[(&str, &str, &str, &str, &str, &str, &str, Option<&str>, u64)] = &[
        // Primary languages
        ("bn", "বাংলা", "বাংলা", "Bengali", "35 MB", SPEC_BN.unpacked_name, SPEC_BN.gz_name, Some(SPEC_BN.gz_sha256), SPEC_BN.unpacked_bytes),
        ("en", "English", "ইংরেজি", "English", "33 MB", SPEC_EN.unpacked_name, SPEC_EN.gz_name, Some(SPEC_EN.gz_sha256), SPEC_EN.unpacked_bytes),
        // South Asian
        ("hi", "हिन्दी", "হিন্দি", "Hindi", "38 MB", "hi-mr-ur.tzf", "hi-mr-ur.tzf.gz", None, 0),
        ("ur", "اردو", "উর্দু", "Urdu", "38 MB", "hi-mr-ur.tzf", "hi-mr-ur.tzf.gz", None, 0),
        ("mr", "मराठी", "মারাঠি", "Marathi", "38 MB", "hi-mr-ur.tzf", "hi-mr-ur.tzf.gz", None, 0),
        ("as", "অসমীয়া", "অসমীয়া", "Assamese", "37 MB", "gu-bn-pa-si-or-as.tzf", "gu-bn-pa-si-or-as.tzf.gz", None, 0),
        ("gu", "ગુજરાતી", "গুজরাটি", "Gujarati", "37 MB", "gu-bn-pa-si-or-as.tzf", "gu-bn-pa-si-or-as.tzf.gz", None, 0),
        ("pa", "ਪੰਜਾਬੀ", "পাঞ্জাবি", "Punjabi", "37 MB", "gu-bn-pa-si-or-as.tzf", "gu-bn-pa-si-or-as.tzf.gz", None, 0),
        ("or", "ଓଡ଼ିଆ", "ওড়িয়া", "Odia", "37 MB", "gu-bn-pa-si-or-as.tzf", "gu-bn-pa-si-or-as.tzf.gz", None, 0),
        ("si", "සිංහල", "সিংহলি", "Sinhala", "37 MB", "gu-bn-pa-si-or-as.tzf", "gu-bn-pa-si-or-as.tzf.gz", None, 0),
        ("ta", "தமிழ்", "তামিল", "Tamil", "37 MB", "ta-te-kn-ml.tzf", "ta-te-kn-ml.tzf.gz", None, 0),
        ("te", "తెలుగు", "তেলুগু", "Telugu", "37 MB", "ta-te-kn-ml.tzf", "ta-te-kn-ml.tzf.gz", None, 0),
        ("kn", "ಕನ್ನಡ", "কন্নড়", "Kannada", "37 MB", "ta-te-kn-ml.tzf", "ta-te-kn-ml.tzf.gz", None, 0),
        ("ml", "മലയാളം", "মালয়ালম", "Malayalam", "37 MB", "ta-te-kn-ml.tzf", "ta-te-kn-ml.tzf.gz", None, 0),
        // Middle Eastern & African
        ("ar", "العربية", "আরবি", "Arabic", "34 MB", "ar.tzf", "ar.tzf.gz", None, 0),
        ("fa", "فارسی", "ফার্সি", "Persian", "34 MB", "fa.tzf", "fa.tzf.gz", None, 0),
        ("tr", "Türkçe", "তুর্কি", "Turkish", "35 MB", "tr-az.tzf", "tr-az.tzf.gz", None, 0),
        ("az", "Azərbaycan", "আজারবাইজানি", "Azerbaijani", "35 MB", "tr-az.tzf", "tr-az.tzf.gz", None, 0),
        ("he", "עברית", "হিব্রু", "Hebrew", "34 MB", "he.tzf", "he.tzf.gz", None, 0),
        ("ku-Kurmanji", "Kurdî", "কুর্দি", "Kurdish", "34 MB", "ku.tzf", "ku.tzf.gz", None, 0),
        ("am", "አማርኛ", "আমহারিক", "Amharic", "34 MB", "am.tzf", "am.tzf.gz", None, 0),
        // Major European
        ("es", "Español", "স্প্যানিশ", "Spanish", "36 MB", "en-es-it-pt.tzf", "en-es-it-pt.tzf.gz", None, 0),
        ("fr", "Français", "ফরাসি", "French", "36 MB", "fr-de.tzf", "fr-de.tzf.gz", None, 0),
        ("de", "Deutsch", "জার্মান", "German", "36 MB", "fr-de.tzf", "fr-de.tzf.gz", None, 0),
        ("it", "Italiano", "ইতালীয়", "Italian", "36 MB", "en-es-it-pt.tzf", "en-es-it-pt.tzf.gz", None, 0),
        ("pt", "Português", "পর্তুগিজ", "Portuguese", "36 MB", "en-es-it-pt.tzf", "en-es-it-pt.tzf.gz", None, 0),
        ("ru", "Русский", "রুশ", "Russian", "33 MB", "en-ru-uk.tzf", "en-ru-uk.tzf.gz", Some(SPEC_EN.gz_sha256), SPEC_EN.unpacked_bytes),
        ("uk", "Українська", "ইউক্রেনীয়", "Ukrainian", "33 MB", "en-ru-uk.tzf", "en-ru-uk.tzf.gz", Some(SPEC_EN.gz_sha256), SPEC_EN.unpacked_bytes),
        ("nl", "Nederlands", "ডাচ", "Dutch", "37 MB", "nl-sv-no-da-is-af.tzf", "nl-sv-no-da-is-af.tzf.gz", None, 0),
        ("sv", "Svenska", "সুইডিশ", "Swedish", "37 MB", "nl-sv-no-da-is-af.tzf", "nl-sv-no-da-is-af.tzf.gz", None, 0),
        ("no-Bokmål", "Norsk", "নরওয়েজীয়", "Norwegian", "37 MB", "nl-sv-no-da-is-af.tzf", "nl-sv-no-da-is-af.tzf.gz", None, 0),
        ("da", "Dansk", "ড্যানিশ", "Danish", "37 MB", "nl-sv-no-da-is-af.tzf", "nl-sv-no-da-is-af.tzf.gz", None, 0),
        ("is", "Íslenska", "আইসল্যান্ডীয়", "Icelandic", "37 MB", "nl-sv-no-da-is-af.tzf", "nl-sv-no-da-is-af.tzf.gz", None, 0),
        ("af", "Afrikaans", "আফ্রিকান্স", "Afrikaans", "37 MB", "nl-sv-no-da-is-af.tzf", "nl-sv-no-da-is-af.tzf.gz", None, 0),
        ("pl", "Polski", "পোলিশ", "Polish", "36 MB", "pl-cs-sk.tzf", "pl-cs-sk.tzf.gz", None, 0),
        ("cs", "Čeština", "চেক", "Czech", "36 MB", "pl-cs-sk.tzf", "pl-cs-sk.tzf.gz", None, 0),
        ("sk", "Slovenčina", "স্লোভাক", "Slovak", "36 MB", "pl-cs-sk.tzf", "pl-cs-sk.tzf.gz", None, 0),
        ("el", "Ελληνικά", "গ্রিক", "Greek", "34 MB", "el.tzf", "el.tzf.gz", None, 0),
        ("ro", "Română", "রোমানীয়", "Romanian", "35 MB", "ro-sq.tzf", "ro-sq.tzf.gz", None, 0),
        ("sq", "Shqip", "আলবেনীয়", "Albanian", "35 MB", "ro-sq.tzf", "ro-sq.tzf.gz", None, 0),
        ("hu", "Magyar", "হাঙ্গেরীয়", "Hungarian", "36 MB", "hu-fi-et.tzf", "hu-fi-et.tzf.gz", None, 0),
        ("fi", "Suomi", "ফিনিশ", "Finnish", "36 MB", "hu-fi-et.tzf", "hu-fi-et.tzf.gz", None, 0),
        ("et", "Eesti", "এস্তোনীয়", "Estonian", "36 MB", "hu-fi-et.tzf", "hu-fi-et.tzf.gz", None, 0),
        ("bg", "Български", "বুলগেরীয়", "Bulgarian", "37 MB", "bg-sr-hr-bs-sl-mk.tzf", "bg-sr-hr-bs-sl-mk.tzf.gz", None, 0),
        ("sr", "Српски", "সার্বীয়", "Serbian", "37 MB", "bg-sr-hr-bs-sl-mk.tzf", "bg-sr-hr-bs-sl-mk.tzf.gz", None, 0),
        ("hr", "Hrvatski", "ক্রোয়েশীয়", "Croatian", "37 MB", "bg-sr-hr-bs-sl-mk.tzf", "bg-sr-hr-bs-sl-mk.tzf.gz", None, 0),
        ("sl", "Slovenščina", "স্লোভেনীয়", "Slovenian", "37 MB", "bg-sr-hr-bs-sl-mk.tzf", "bg-sr-hr-bs-sl-mk.tzf.gz", None, 0),
        ("be", "Беларуская", "বেলারুশীয়", "Belarusian", "34 MB", "be.tzf", "be.tzf.gz", None, 0),
        ("lt", "Lietuvių", "লিথুয়ানীয়", "Lithuanian", "35 MB", "lt-lv.tzf", "lt-lv.tzf.gz", None, 0),
        ("lv", "Latviešu", "লাটভীয়", "Latvian", "35 MB", "lt-lv.tzf", "lt-lv.tzf.gz", None, 0),
        // East & Southeast Asian
        ("zh-Hans", "中文 (简体)", "চীনা (সরলীকৃত)", "Chinese (Simplified)", "36 MB", "zh.tzf", "zh.tzf.gz", None, 0),
        ("zh-Hant", "中文 (繁體)", "চীনা (ঐতিহ্যবাহী)", "Chinese (Traditional)", "36 MB", "zh.tzf", "zh.tzf.gz", None, 0),
        ("ja", "日本語", "জাপানি", "Japanese", "35 MB", "ja.tzf", "ja.tzf.gz", None, 0),
        ("ko", "한국어", "কোরিয়ান", "Korean", "35 MB", "ko.tzf", "ko.tzf.gz", None, 0),
        ("yue", "廣東話", "ক্যান্টনিজ", "Cantonese", "35 MB", "yue.tzf", "yue.tzf.gz", None, 0),
        ("id", "Bahasa Indonesia", "ইন্দোনেশীয়", "Indonesian", "35 MB", "id-ms.tzf", "id-ms.tzf.gz", None, 0),
        ("ms", "Bahasa Melayu", "মালয়", "Malay", "35 MB", "id-ms.tzf", "id-ms.tzf.gz", None, 0),
        ("vi", "Tiếng Việt", "ভিয়েতনামী", "Vietnamese", "35 MB", "vi.tzf", "vi.tzf.gz", None, 0),
        ("th", "ไทย", "থাই", "Thai", "35 MB", "th-lo.tzf", "th-lo.tzf.gz", None, 0),
        ("lo", "ລາວ", "লাও", "Lao", "35 MB", "th-lo.tzf", "th-lo.tzf.gz", None, 0),
        ("my", "မြန်မာ", "বর্মী", "Burmese", "34 MB", "my.tzf", "my.tzf.gz", None, 0),
        ("km", "ខ្មែរ", "খমের", "Khmer", "35 MB", "en-km.tzf", "en-km.tzf.gz", None, 0),
        // Central Asian & Caucasian
        ("uz-Latn", "Oʻzbekcha", "উজবেক", "Uzbek", "34 MB", "uz.tzf", "uz.tzf.gz", None, 0),
        ("kk", "Қазақша", "কাজাখ", "Kazakh", "35 MB", "kk-ky.tzf", "kk-ky.tzf.gz", None, 0),
        ("ky", "Кыргызча", "কিরগিজ", "Kyrgyz", "35 MB", "kk-ky.tzf", "kk-ky.tzf.gz", None, 0),
        ("tg", "Тоҷикӣ", "তাজিক", "Tajik", "34 MB", "tg.tzf", "tg.tzf.gz", None, 0),
        ("tk", "Türkmençe", "তুর্কমেন", "Turkmen", "34 MB", "tk.tzf", "tk.tzf.gz", None, 0),
        ("mn", "Монгол", "মঙ্গোলীয়", "Mongolian", "34 MB", "mn.tzf", "mn.tzf.gz", None, 0),
        ("ka", "ქართული", "জর্জীয়", "Georgian", "35 MB", "ka-hy.tzf", "ka-hy.tzf.gz", None, 0),
        ("hy", "Հայերեն", "আর্মেনীয়", "Armenian", "35 MB", "ka-hy.tzf", "ka-hy.tzf.gz", None, 0),
    ];

    builtin
        .iter()
        .map(|&(code, native, bn, en, size, unpacked, gz, sha, unpacked_bytes)| LanguageItem {
            code: code.to_string(),
            native_name: native.to_string(),
            display_name_bn: bn.to_string(),
            display_name_en: en.to_string(),
            size_label: size.to_string(),
            file_name: unpacked.to_string(),
            url: format!("{MODELS_BASE_URL}/{gz}"),
            expected_sha256: sha.map(String::from),
            expected_unpacked_bytes: unpacked_bytes,
            installed: models_dir.join(unpacked).is_file(),
        })
        .collect()
}

/// Check if core VAD/LID and the model(s) needed by `speech_mode` are already on disk.
pub fn models_ready_for_mode(models_dir: &Path, speech_mode: &str) -> bool {
    let core_ok = models_dir.join(SPEC_VAD.unpacked_name).is_file()
        && models_dir.join(SPEC_LID.unpacked_name).is_file();
    if !core_ok {
        return false;
    }
    match speech_mode {
        "bn" => models_dir.join(SPEC_BN.unpacked_name).is_file(),
        "en" => models_dir.join(SPEC_EN.unpacked_name).is_file(),
        "smart" => {
            models_dir.join(SPEC_BN.unpacked_name).is_file()
                && models_dir.join(SPEC_EN.unpacked_name).is_file()
        }
        other => default_languages(models_dir)
            .into_iter()
            .find(|l| l.code == other)
            .map(|l| l.installed)
            .unwrap_or(false),
    }
}

/// Download any missing core (VAD + LID) and speech language models required for `speech_mode`,
/// reporting unified overall percentage `0..=100` and the active code being downloaded.
pub fn ensure_models_for_mode<F>(
    models_dir: &Path,
    speech_mode: &str,
    mut on_progress: F,
) -> Result<(), String>
where
    F: FnMut(&str, u8),
{
    let mut queue: Vec<(String, String, std::path::PathBuf, Option<String>, u64)> = Vec::new();

    for spec in [&SPEC_VAD, &SPEC_LID] {
        let dest = models_dir.join(spec.unpacked_name);
        if !dest.is_file() {
            queue.push((
                spec.code.to_string(),
                format!("{MODELS_BASE_URL}/{}", spec.gz_name),
                dest,
                Some(spec.gz_sha256.to_string()),
                spec.unpacked_bytes,
            ));
        }
    }

    let wanted_codes: Vec<&str> = match speech_mode {
        "smart" => vec!["bn", "en"],
        "en" => vec!["en"],
        "bn" => vec!["bn"],
        other => vec![other],
    };

    let catalog = default_languages(models_dir);
    for code in wanted_codes {
        if let Some(item) = catalog.iter().find(|i| i.code == code) {
            let dest = models_dir.join(&item.file_name);
            if !dest.is_file() {
                queue.push((
                    item.code.clone(),
                    item.url.clone(),
                    dest,
                    item.expected_sha256.clone(),
                    item.expected_unpacked_bytes,
                ));
            }
        }
    }

    if queue.is_empty() {
        return Ok(());
    }

    let total_steps = queue.len() as u64;
    for (idx, (code, url, dest, sha, unpacked_bytes)) in queue.into_iter().enumerate() {
        let base_pct = ((idx as u64) * 100) / total_steps;
        let step_span = 100 / total_steps;
        on_progress(&code, base_pct as u8);
        download_and_install_model(&url, &dest, sha.as_deref(), unpacked_bytes, |p| {
            let overall = (base_pct + (p.percent as u64 * step_span) / 100).min(99) as u8;
            on_progress(&code, overall);
        })?;
    }
    on_progress("done", 100);
    Ok(())
}

/// Fetch live `models.json` from HuggingFace when the user opens the Languages page.
pub fn fetch_remote_catalog() -> Result<Vec<CatalogEntry>, String> {
    let mut resp = ureq::get(MODELS_JSON_URL)
        .header(
            "User-Agent",
            &format!("{}-Desktop/{}", brand::NAME_EN, env!("CARGO_PKG_VERSION")),
        )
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
        .header(
            "User-Agent",
            &format!("{}-Desktop/{}", brand::NAME_EN, env!("CARGO_PKG_VERSION")),
        )
        .call()
        .map_err(|e| format!("Download failed: {e}"))?;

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
    let mut last_pct: u8 = 255;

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
            .min(99) as u8;
        if percent != last_pct {
            last_pct = percent;
            on_progress(DownloadProgress {
                downloaded_bytes: downloaded,
                total_bytes,
                percent,
            });
        }
    }

    verify_and_unpack_gz_bytes(
        &gz_buf,
        expected_sha256.unwrap_or(""),
        expected_unpacked_bytes,
        dest_path,
    )?;

    on_progress(DownloadProgress {
        downloaded_bytes: downloaded,
        total_bytes: total_bytes.max(downloaded),
        percent: 100,
    });
    Ok(())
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

    #[test]
    fn catalog_contains_full_tinyasr_languages() {
        let list = default_languages(Path::new("."));
        assert!(list.len() >= 60);
        assert!(list.iter().any(|l| l.code == "bn"));
        assert!(list.iter().any(|l| l.code == "es" && l.file_name == "en-es-it-pt.tzf"));
    }
}

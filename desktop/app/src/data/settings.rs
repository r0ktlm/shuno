//! Atomic settings persistence (`settings.json`).

use std::collections::HashMap;
use std::fs;
use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ThemeMode {
    Light,
    Dark,
    Auto,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum TriggerMode {
    HoldAndPress,
    HoldOnly,
    PressOnly,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum InsertPreference {
    Paste,
    TypeChars,
    CopyOnly,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(default)]
pub struct AppSettings {
    /// UI language: default Bangla (`bn`) per owner preference.
    pub ui_lang: String,
    /// Speech language mode: default Bangla (`bn`), with `"smart"` and `"en"` available.
    pub speech_mode: String,
    /// Theme: default White (`light`) per owner preference.
    pub theme: ThemeMode,
    /// Global voice-typing shortcut.
    pub hotkey: String,
    /// Hold vs press dictation behavior.
    pub trigger_mode: TriggerMode,
    /// Auto-stop after silence in press mode: 0 (off), 8, or 20 seconds.
    pub silence_stop_secs: u32,
    /// Show the thread at the screen edge.
    pub show_thread: bool,
    /// Thread edge ("right" | "left" | "top" | "bottom") and height fraction (0.0..1.0).
    pub thread_edge: String,
    pub thread_pos: f32,
    /// Keep dictated snippets in Notes (off by default).
    pub keep_dictated: bool,
    /// Keep FLAC audio after transcription finishes.
    pub keep_audio: bool,
    /// Preferred input microphone name (empty = system default).
    pub selected_mic: String,
    /// Recording audio source mode: "mic" | "both" | "computer".
    pub audio_source_mode: String,
    /// Start Shuno with the computer.
    pub autostart: bool,
    /// Include timestamps when exporting.
    pub export_times: bool,
    /// Include speaker names when exporting.
    pub export_names: bool,
    /// Completed first-start onboarding.
    pub onboarding_done: bool,
    /// Per-app text insertion overrides (lowercase app_id -> InsertPreference).
    pub per_app_insert: HashMap<String, InsertPreference>,
}

impl Default for AppSettings {
    fn default() -> Self {
        Self {
            ui_lang: "bn".to_string(),
            speech_mode: "bn".to_string(),
            theme: ThemeMode::Light,
            hotkey: "Ctrl+Alt+Space".to_string(),
            trigger_mode: TriggerMode::HoldAndPress,
            silence_stop_secs: 8,
            show_thread: true,
            thread_edge: "right".to_string(),
            thread_pos: 0.40,
            keep_dictated: false,
            keep_audio: true,
            selected_mic: String::new(),
            audio_source_mode: "mic".to_string(),
            autostart: false,
            export_times: true,
            export_names: true,
            onboarding_done: false,
            per_app_insert: HashMap::new(),
        }
    }
}

impl AppSettings {
    pub fn load(path: &Path) -> Self {
        let Ok(raw) = fs::read_to_string(path) else {
            return Self::default();
        };
        serde_json::from_str(&raw).unwrap_or_default()
    }

    /// Write settings to a temporary file and atomically rename.
    pub fn save(&self, path: &Path) -> Result<(), String> {
        if let Some(parent) = path.parent() {
            fs::create_dir_all(parent).map_err(|e| format!("create settings dir: {e}"))?;
        }
        let tmp: PathBuf = path.with_extension("json.tmp");
        let body =
            serde_json::to_string_pretty(self).map_err(|e| format!("serialize settings: {e}"))?;
        fs::write(&tmp, body).map_err(|e| format!("write temp settings: {e}"))?;
        fs::rename(&tmp, path).map_err(|e| format!("rename settings: {e}"))?;
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn defaults_match_owner_preferences() {
        let s = AppSettings::default();
        assert_eq!(s.ui_lang, "bn");
        assert_eq!(s.speech_mode, "bn");
        assert_eq!(s.theme, ThemeMode::Light);
        assert!(!s.keep_dictated);
        assert!(s.keep_audio);
    }

    #[test]
    fn atomic_save_and_reload() {
        let dir = std::env::temp_dir().join(format!("shuno_settings_test_{}", std::process::id()));
        let path = dir.join("settings.json");
        let s = AppSettings {
            speech_mode: "smart".into(),
            theme: ThemeMode::Dark,
            ..Default::default()
        };
        s.save(&path).unwrap();
        let loaded = AppSettings::load(&path);
        assert_eq!(loaded.speech_mode, "smart");
        assert_eq!(loaded.theme, ThemeMode::Dark);
        let _ = fs::remove_dir_all(&dir);
    }
}

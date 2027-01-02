pub mod db;
pub mod languages;
pub mod models;
pub mod settings;
pub mod single_instance;
pub mod updates;

use std::env;
use std::path::PathBuf;

/// Returns the platform-specific Shuno data directory:
/// - Windows: `%LOCALAPPDATA%\Shuno`
/// - macOS: `~/Library/Application Support/Shuno`
/// - Linux: `$XDG_DATA_HOME/shuno` (default `~/.local/share/shuno`)
pub fn app_data_dir() -> PathBuf {
    if let Ok(custom) = env::var("SHUNO_DATA_DIR")
        && !custom.trim().is_empty()
    {
        return PathBuf::from(custom);
    }

    #[cfg(target_os = "windows")]
    {
        if let Ok(local) = env::var("LOCALAPPDATA") {
            return PathBuf::from(local).join(crate::brand::NAME_EN);
        }
    }

    #[cfg(target_os = "macos")]
    {
        if let Ok(home) = env::var("HOME") {
            return PathBuf::from(home)
                .join("Library")
                .join("Application Support")
                .join(crate::brand::NAME_EN);
        }
    }

    #[cfg(target_os = "linux")]
    {
        if let Ok(xdg) = env::var("XDG_DATA_HOME")
            && !xdg.trim().is_empty()
        {
            return PathBuf::from(xdg).join("shuno");
        }
        if let Ok(home) = env::var("HOME") {
            return PathBuf::from(home)
                .join(".local")
                .join("share")
                .join("shuno");
        }
    }

    env::temp_dir().join("shuno-data")
}

pub fn models_dir() -> PathBuf {
    if let Ok(custom) = env::var("SHUNO_MODELS_DIR")
        && !custom.trim().is_empty()
    {
        return PathBuf::from(custom);
    }

    #[cfg(target_os = "macos")]
    {
        if let Ok(exe) = env::current_exe()
            && let Some(macos_dir) = exe.parent()
            && let Some(contents_dir) = macos_dir.parent()
        {
            let bundled = contents_dir.join("Resources").join("models");
            if bundled.is_dir() {
                return bundled;
            }
        }
    }

    app_data_dir().join("models")
}

pub fn db_path() -> PathBuf {
    app_data_dir().join("shuno.db")
}

pub fn settings_path() -> PathBuf {
    app_data_dir().join("settings.json")
}

pub fn audio_dir() -> PathBuf {
    app_data_dir().join("audio")
}

pub fn work_dir() -> PathBuf {
    app_data_dir().join("work")
}

pub fn logs_dir() -> PathBuf {
    app_data_dir().join("logs")
}

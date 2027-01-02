//! Linux platform implementation (X11 / XWayland + Wayland fallback),
//! `~/.config/autostart/` integration, and user-level `--install` / `--uninstall`.

use std::env;
use std::fs;
use std::path::PathBuf;

use crate::brand;
use crate::platform::{
    FocusInfo, InsertMode, InsertResult, Permission, PermissionState, Platform, ScreenRect,
    clipboard_paste_with_restore, is_terminal_app,
};

pub struct LinuxPlatform;

impl LinuxPlatform {
    pub fn new() -> Self {
        Self
    }

    pub fn is_wayland_session() -> bool {
        env::var("XDG_SESSION_TYPE")
            .map(|v| v.eq_ignore_ascii_case("wayland"))
            .unwrap_or(false)
    }

    fn send_x11_paste(&self, shift: bool) -> bool {
        // Use xdotool if available on X11/XWayland; otherwise fall back to clipboard-only cleanly.
        let combo = if shift { "ctrl+shift+v" } else { "ctrl+v" };
        std::process::Command::new("xdotool")
            .args(["key", "--clearmodifiers", combo])
            .status()
            .map(|s| s.success())
            .unwrap_or(false)
    }
}

impl Platform for LinuxPlatform {
    fn focus_info(&self) -> FocusInfo {
        let app_id = std::process::Command::new("xdotool")
            .args(["getactivewindow", "getwindowclassname"])
            .output()
            .ok()
            .and_then(|o| String::from_utf8(o.stdout).ok())
            .map(|s| s.trim().to_string())
            .unwrap_or_default();
        FocusInfo {
            app_id,
            is_password_box: false,
            is_elevated: false,
        }
    }

    fn caret_rect(&self) -> Option<ScreenRect> {
        None
    }

    fn insert(&self, text: &str, mode: InsertMode) -> InsertResult {
        let focus = self.focus_info();
        match mode {
            InsertMode::CopyOnly => {
                if let Ok(mut cb) = arboard::Clipboard::new() {
                    let _ = cb.set_text(text.to_string());
                }
                InsertResult::CopiedOnly
            }
            InsertMode::Paste | InsertMode::TypeChars => {
                let shift = is_terminal_app(&focus.app_id);
                clipboard_paste_with_restore(text, || self.send_x11_paste(shift))
            }
        }
    }

    fn undo_last(&self) -> bool {
        std::process::Command::new("xdotool")
            .args(["key", "--clearmodifiers", "ctrl+z"])
            .status()
            .map(|s| s.success())
            .unwrap_or(false)
    }

    fn prepare_overlay(&self, _window: &slint::Window) {}

    fn permissions(&self) -> Vec<PermissionState> {
        vec![
            PermissionState {
                kind: Permission::Microphone,
                granted: true,
                available: true,
            },
            PermissionState {
                kind: Permission::Accessibility,
                granted: !Self::is_wayland_session(),
                available: true,
            },
            PermissionState {
                kind: Permission::SystemAudio,
                granted: true,
                available: true,
            },
        ]
    }

    fn open_permission(&self, _which: Permission) {}

    fn open_url(&self, url: &str) {
        if url.starts_with("https://") || url.starts_with("http://") {
            let _ = std::process::Command::new("xdg-open").arg(url).spawn();
        }
    }

    fn set_start_with_system(&self, on: bool) -> Result<(), String> {
        let home = env::var("HOME").map_err(|_| "HOME not set".to_string())?;
        let dir = PathBuf::from(home).join(".config").join("autostart");
        let desktop_file = dir.join(format!("{}.desktop", brand::APP_ID));
        if !on {
            let _ = fs::remove_file(&desktop_file);
            return Ok(());
        }
        fs::create_dir_all(&dir).map_err(|e| format!("mkdir autostart: {e}"))?;
        let exe = env::current_exe().map_err(|e| e.to_string())?;
        let contents = format!(
            "[Desktop Entry]\nType=Application\nName={}\nExec=\"{}\"\nIcon={}\nX-GNOME-Autostart-enabled=true\n",
            brand::NAME_EN,
            exe.display(),
            brand::APP_ID
        );
        fs::write(&desktop_file, contents).map_err(|e| format!("write autostart: {e}"))
    }

    fn fullscreen_app_active(&self) -> bool {
        false
    }

    fn os_name(&self) -> &'static str {
        "linux"
    }
}

/// User-level Linux installation (`shuno --install`): copies executable to `~/.local/bin/shuno`
/// and writes `.desktop` entry + icon without root privileges.
pub fn install_user_desktop() -> Result<(), String> {
    let home = env::var("HOME").map_err(|_| "HOME not set".to_string())?;
    let home_path = PathBuf::from(home);
    let bin_dir = home_path.join(".local").join("bin");
    let app_dir = home_path
        .join(".local")
        .join("share")
        .join("applications");
    let icon_dir = home_path
        .join(".local")
        .join("share")
        .join("icons")
        .join("hicolor")
        .join("scalable")
        .join("apps");

    fs::create_dir_all(&bin_dir).map_err(|e| e.to_string())?;
    fs::create_dir_all(&app_dir).map_err(|e| e.to_string())?;
    fs::create_dir_all(&icon_dir).map_err(|e| e.to_string())?;

    let current_exe = env::current_exe().map_err(|e| e.to_string())?;
    let target_bin = bin_dir.join("shuno");
    if current_exe != target_bin {
        fs::copy(&current_exe, &target_bin).map_err(|e| format!("copy shuno binary: {e}"))?;
    }

    let desktop_file = app_dir.join(format!("{}.desktop", brand::APP_ID));
    let desktop_entry = format!(
        "[Desktop Entry]\nType=Application\nName={}\nComment=Offline voice-to-text for Bangla and English\nExec=\"{}\" %F\nIcon={}\nTerminal=false\nCategories=AudioVideo;Utility;\nStartupWMClass={}\n",
        brand::NAME_EN,
        target_bin.display(),
        brand::APP_ID,
        brand::APP_ID
    );
    fs::write(&desktop_file, desktop_entry).map_err(|e| format!("write .desktop: {e}"))?;

    let svg_icon = include_bytes!("../../assets/generated/app-icon.svg");
    fs::write(icon_dir.join(format!("{}.svg", brand::APP_ID)), svg_icon)
        .map_err(|e| format!("write icon: {e}"))?;

    println!("Installed {} to {}", brand::NAME_EN, target_bin.display());
    println!("Desktop entry: {}", desktop_file.display());
    Ok(())
}

/// Remove exactly what `shuno --install` created.
pub fn uninstall_user_desktop() -> Result<(), String> {
    let home = env::var("HOME").map_err(|_| "HOME not set".to_string())?;
    let home_path = PathBuf::from(home);
    let paths = [
        home_path.join(".local").join("bin").join("shuno"),
        home_path
            .join(".local")
            .join("share")
            .join("applications")
            .join(format!("{}.desktop", brand::APP_ID)),
        home_path
            .join(".local")
            .join("share")
            .join("icons")
            .join("hicolor")
            .join("scalable")
            .join("apps")
            .join(format!("{}.svg", brand::APP_ID)),
    ];
    for p in paths {
        if p.exists() {
            let _ = fs::remove_file(&p);
        }
    }
    println!("Uninstalled {} desktop integration (recordings kept in {}).", brand::NAME_EN, crate::data::app_data_dir().display());
    Ok(())
}

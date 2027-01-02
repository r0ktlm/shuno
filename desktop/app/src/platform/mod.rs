//! OS-isolated platform layer. Only files under `platform/` may touch OS APIs.

use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};

#[cfg(target_os = "linux")]
pub mod linux;
#[cfg(target_os = "macos")]
pub mod macos;
#[cfg(target_os = "windows")]
pub mod windows;

/// Known terminal applications (or Windows window classes) that expect `Ctrl+Shift+V` instead of `Ctrl+V`.
pub const TERMINAL_APPS: &[&str] = &[
    "windowsterminal",
    "cascadia_hosting_window_class",
    "consolewindowclass",
    "wt",
    "cmd",
    "powershell",
    "pwsh",
    "alacritty",
    "wezterm",
    "kitty",
    "foot",
    "gnome-terminal",
    "konsole",
    "xterm",
    "tilix",
    "terminator",
    "xfce4-terminal",
    "hyper",
    "ghostty",
    "rio",
];

pub fn is_terminal_app(app_id: &str) -> bool {
    let low = app_id.to_lowercase();
    TERMINAL_APPS.iter().any(|t| low.contains(t))
}

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct FocusInfo {
    pub app_id: String,
    pub is_password_box: bool,
    pub is_elevated: bool,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct ScreenRect {
    pub x: i32,
    pub y: i32,
    pub width: i32,
    pub height: i32,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum InsertMode {
    Paste,
    TypeChars,
    CopyOnly,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum InsertResult {
    Inserted,
    CopiedOnly,
    BlockedPassword,
    BlockedElevated,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Permission {
    Microphone,
    Accessibility,
    SystemAudio,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct PermissionState {
    pub kind: Permission,
    pub granted: bool,
    pub available: bool,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum HotkeySignal {
    Down,
    Up,
}

/// Drop guard that stops a background global hotkey listener thread.
pub struct HotkeyGuard {
    stop: Arc<AtomicBool>,
}

impl HotkeyGuard {
    pub fn new(stop: Arc<AtomicBool>) -> Self {
        Self { stop }
    }

    pub fn noop() -> Self {
        Self {
            stop: Arc::new(AtomicBool::new(true)),
        }
    }
}

impl Drop for HotkeyGuard {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::Relaxed);
    }
}

pub trait Platform: Send + Sync {
    fn focus_info(&self) -> FocusInfo;
    fn caret_rect(&self) -> Option<ScreenRect>;
    fn insert(&self, text: &str, mode: InsertMode) -> InsertResult;
    fn undo_last(&self) -> bool;
    fn prepare_overlay(&self, window: &slint::Window);
    fn prepare_overlay_by_title(&self, _title: &str) {}
    fn primary_screen_size(&self) -> ScreenRect {
        ScreenRect {
            x: 0,
            y: 0,
            width: 1920,
            height: 1080,
        }
    }
    fn register_global_hotkey(
        &self,
        _hotkey: &str,
        _on_signal: Box<dyn Fn(HotkeySignal) + Send + Sync>,
    ) -> Result<HotkeyGuard, String> {
        Ok(HotkeyGuard::noop())
    }
    fn permissions(&self) -> Vec<PermissionState>;
    fn open_permission(&self, which: Permission);
    fn open_url(&self, _url: &str) {}
    fn set_start_with_system(&self, on: bool) -> Result<(), String>;
    fn fullscreen_app_active(&self) -> bool;
    fn os_name(&self) -> &'static str;
}

pub fn create_platform() -> Box<dyn Platform> {
    #[cfg(target_os = "windows")]
    {
        Box::new(windows::WindowsPlatform::new())
    }
    #[cfg(target_os = "macos")]
    {
        Box::new(macos::MacosPlatform::new())
    }
    #[cfg(target_os = "linux")]
    {
        Box::new(linux::LinuxPlatform::new())
    }
}

/// Helper: save current clipboard text, set `new_text`, run `send_paste`,
/// wait 400 ms, and restore previous clipboard text if unchanged.
pub fn clipboard_paste_with_restore<F>(new_text: &str, send_paste: F) -> InsertResult
where
    F: FnOnce() -> bool,
{
    let Ok(mut cb) = arboard::Clipboard::new() else {
        return InsertResult::CopiedOnly;
    };
    let previous = cb.get_text().ok();
    if cb.set_text(new_text.to_string()).is_err() {
        return InsertResult::CopiedOnly;
    }

    let pasted = send_paste();
    if !pasted {
        return InsertResult::CopiedOnly;
    }

    // Restore previous clipboard after 400 ms only if nobody else changed it.
    if let Some(prev) = previous {
        let expected = new_text.to_string();
        std::thread::spawn(move || {
            std::thread::sleep(std::time::Duration::from_millis(400));
            if let Ok(mut cb2) = arboard::Clipboard::new()
                && cb2.get_text().ok().as_deref() == Some(expected.as_str())
            {
                let _ = cb2.set_text(prev);
            }
        });
    }

    InsertResult::Inserted
}

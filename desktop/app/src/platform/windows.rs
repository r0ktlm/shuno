//! Windows platform implementation: caret rect, SendInput paste/Unicode typing,
//! real global hotkey via RegisterHotKey + GetAsyncKeyState, non-activating topmost
//! overlays, browser URL opening, and HKCU Run autostart.

use std::mem::size_of;
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::Duration;

use windows::Win32::Foundation::{HWND, POINT};
use windows::Win32::Graphics::Gdi::ClientToScreen;
use windows::Win32::System::Registry::{
    HKEY_CURRENT_USER, KEY_SET_VALUE, REG_SZ, RegCloseKey, RegDeleteValueW, RegOpenKeyExW,
    RegSetValueExW,
};
use windows::Win32::UI::Input::KeyboardAndMouse::{
    GetAsyncKeyState, HOT_KEY_MODIFIERS, INPUT, INPUT_0, INPUT_KEYBOARD, KEYBDINPUT,
    KEYEVENTF_KEYUP, KEYEVENTF_UNICODE, MOD_ALT, MOD_CONTROL, MOD_NOREPEAT, MOD_SHIFT,
    RegisterHotKey, SendInput, UnregisterHotKey, VIRTUAL_KEY, VK_CONTROL, VK_F1, VK_F2, VK_F3,
    VK_F4, VK_F5, VK_F6, VK_F7, VK_F8, VK_F9, VK_F10, VK_F11, VK_F12, VK_SHIFT, VK_SPACE, VK_TAB,
    VK_V, VK_Z,
};
use windows::Win32::UI::WindowsAndMessaging::{
    FindWindowW, GWL_EXSTYLE, GUITHREADINFO, GetClassNameW, GetForegroundWindow, GetGUIThreadInfo,
    GetSystemMetrics, GetWindowLongW, GetWindowThreadProcessId, HWND_TOPMOST, MSG, PM_REMOVE,
    PeekMessageW, SM_CXSCREEN, SM_CYSCREEN, SWP_NOACTIVATE, SWP_NOMOVE, SWP_NOSIZE, SetWindowLongW,
    SetWindowPos, WM_HOTKEY, WS_EX_APPWINDOW, WS_EX_NOACTIVATE, WS_EX_TOOLWINDOW, WS_EX_TOPMOST,
};
use windows::core::PCWSTR;

use crate::brand;
use crate::platform::{
    FocusInfo, HotkeyGuard, HotkeySignal, InsertMode, InsertResult, Permission, PermissionState,
    Platform, ScreenRect, clipboard_paste_with_restore, is_terminal_app,
};

pub struct WindowsPlatform;

impl WindowsPlatform {
    pub fn new() -> Self {
        Self
    }

    fn send_combo(&self, ctrl: bool, shift: bool, vk: VIRTUAL_KEY) -> bool {
        let mut inputs: Vec<INPUT> = Vec::new();
        let make_key = |vk: VIRTUAL_KEY, up: bool| INPUT {
            r#type: INPUT_KEYBOARD,
            Anonymous: INPUT_0 {
                ki: KEYBDINPUT {
                    wVk: vk,
                    wScan: 0,
                    dwFlags: if up { KEYEVENTF_KEYUP } else { Default::default() },
                    time: 0,
                    dwExtraInfo: 0,
                },
            },
        };
        if ctrl {
            inputs.push(make_key(VK_CONTROL, false));
        }
        if shift {
            inputs.push(make_key(VK_SHIFT, false));
        }
        inputs.push(make_key(vk, false));
        inputs.push(make_key(vk, true));
        if shift {
            inputs.push(make_key(VK_SHIFT, true));
        }
        if ctrl {
            inputs.push(make_key(VK_CONTROL, true));
        }
        unsafe { SendInput(&inputs, size_of::<INPUT>() as i32) == inputs.len() as u32 }
    }

    fn type_unicode(&self, text: &str) -> bool {
        let mut inputs: Vec<INPUT> = Vec::new();
        for unit in text.encode_utf16() {
            inputs.push(INPUT {
                r#type: INPUT_KEYBOARD,
                Anonymous: INPUT_0 {
                    ki: KEYBDINPUT {
                        wVk: VIRTUAL_KEY(0),
                        wScan: unit,
                        dwFlags: KEYEVENTF_UNICODE,
                        time: 0,
                        dwExtraInfo: 0,
                    },
                },
            });
            inputs.push(INPUT {
                r#type: INPUT_KEYBOARD,
                Anonymous: INPUT_0 {
                    ki: KEYBDINPUT {
                        wVk: VIRTUAL_KEY(0),
                        wScan: unit,
                        dwFlags: KEYEVENTF_UNICODE | KEYEVENTF_KEYUP,
                        time: 0,
                        dwExtraInfo: 0,
                    },
                },
            });
        }
        if inputs.is_empty() {
            return true;
        }
        unsafe { SendInput(&inputs, size_of::<INPUT>() as i32) == inputs.len() as u32 }
    }
}

fn parse_windows_hotkey(hotkey: &str) -> (HOT_KEY_MODIFIERS, u32) {
    let mut mods = MOD_NOREPEAT;
    let mut vk = VK_SPACE.0 as u32;

    for raw in hotkey.split(['+', ' ']) {
        let tok = raw.trim().to_ascii_lowercase();
        match tok.as_str() {
            "" => {}
            "ctrl" | "control" => mods |= MOD_CONTROL,
            "alt" => mods |= MOD_ALT,
            "shift" => mods |= MOD_SHIFT,
            "space" => vk = VK_SPACE.0 as u32,
            "tab" => vk = VK_TAB.0 as u32,
            "f1" => vk = VK_F1.0 as u32,
            "f2" => vk = VK_F2.0 as u32,
            "f3" => vk = VK_F3.0 as u32,
            "f4" => vk = VK_F4.0 as u32,
            "f5" => vk = VK_F5.0 as u32,
            "f6" => vk = VK_F6.0 as u32,
            "f7" => vk = VK_F7.0 as u32,
            "f8" => vk = VK_F8.0 as u32,
            "f9" => vk = VK_F9.0 as u32,
            "f10" => vk = VK_F10.0 as u32,
            "f11" => vk = VK_F11.0 as u32,
            "f12" => vk = VK_F12.0 as u32,
            s if s.len() == 1 => {
                let b = s.as_bytes()[0].to_ascii_uppercase();
                if b.is_ascii_alphanumeric() {
                    vk = b as u32;
                }
            }
            _ => {}
        }
    }
    (mods, vk)
}

impl Platform for WindowsPlatform {
    fn focus_info(&self) -> FocusInfo {
        let hwnd: HWND = unsafe { GetForegroundWindow() };
        let mut class_buf = [0u16; 128];
        let class_name = unsafe {
            let n = GetClassNameW(hwnd, &mut class_buf);
            if n > 0 {
                String::from_utf16_lossy(&class_buf[..n as usize])
            } else {
                String::new()
            }
        };
        FocusInfo {
            app_id: format!("hwnd:{:?}:{class_name}", hwnd.0),
            is_password_box: false,
            is_elevated: false,
        }
    }

    fn caret_rect(&self) -> Option<ScreenRect> {
        unsafe {
            let hwnd = GetForegroundWindow();
            if hwnd.0.is_null() {
                return None;
            }
            let tid = GetWindowThreadProcessId(hwnd, None);
            let mut info = GUITHREADINFO {
                cbSize: size_of::<GUITHREADINFO>() as u32,
                ..Default::default()
            };
            if GetGUIThreadInfo(tid, &mut info).is_err() || info.hwndCaret.0.is_null() {
                return None;
            }
            let mut pt = POINT {
                x: info.rcCaret.left,
                y: info.rcCaret.top,
            };
            let _ = ClientToScreen(info.hwndCaret, &mut pt);
            Some(ScreenRect {
                x: pt.x,
                y: pt.y,
                width: (info.rcCaret.right - info.rcCaret.left).max(2),
                height: (info.rcCaret.bottom - info.rcCaret.top).max(16),
            })
        }
    }

    fn insert(&self, text: &str, mode: InsertMode) -> InsertResult {
        let focus = self.focus_info();
        if focus.is_password_box {
            return InsertResult::BlockedPassword;
        }
        if focus.is_elevated {
            if let Ok(mut cb) = arboard::Clipboard::new() {
                let _ = cb.set_text(text.to_string());
            }
            return InsertResult::BlockedElevated;
        }

        // Wait briefly for user to release Alt/Ctrl/Shift modifiers before sending Ctrl+V.
        for _ in 0..40 {
            let ctrl_down = unsafe { GetAsyncKeyState(VK_CONTROL.0 as i32) < 0 };
            let shift_down = unsafe { GetAsyncKeyState(VK_SHIFT.0 as i32) < 0 };
            let alt_down = unsafe { GetAsyncKeyState(0x12) < 0 }; // VK_MENU
            if !ctrl_down && !shift_down && !alt_down {
                break;
            }
            std::thread::sleep(Duration::from_millis(20));
        }

        match mode {
            InsertMode::CopyOnly => {
                if let Ok(mut cb) = arboard::Clipboard::new() {
                    let _ = cb.set_text(text.to_string());
                }
                InsertResult::CopiedOnly
            }
            InsertMode::TypeChars => {
                if self.type_unicode(text) {
                    InsertResult::Inserted
                } else {
                    InsertResult::CopiedOnly
                }
            }
            InsertMode::Paste => {
                let shift = is_terminal_app(&focus.app_id);
                clipboard_paste_with_restore(text, || self.send_combo(true, shift, VK_V))
            }
        }
    }

    fn undo_last(&self) -> bool {
        self.send_combo(true, false, VK_Z)
    }

    fn prepare_overlay(&self, _window: &slint::Window) {}

    fn prepare_overlay_by_title(&self, title: &str) {
        let wide: Vec<u16> = title.encode_utf16().chain(std::iter::once(0)).collect();
        unsafe {
            if let Ok(hwnd) = FindWindowW(PCWSTR::null(), PCWSTR(wide.as_ptr()))
                && !hwnd.0.is_null()
            {
                let cur = GetWindowLongW(hwnd, GWL_EXSTYLE);
                let extra = (WS_EX_NOACTIVATE | WS_EX_TOOLWINDOW | WS_EX_TOPMOST).0 as i32;
                let cleaned = (cur & !(WS_EX_APPWINDOW.0 as i32)) | extra;
                let _ = SetWindowLongW(hwnd, GWL_EXSTYLE, cleaned);
                let _ = SetWindowPos(
                    hwnd,
                    Some(HWND_TOPMOST),
                    0,
                    0,
                    0,
                    0,
                    SWP_NOMOVE | SWP_NOSIZE | SWP_NOACTIVATE,
                );
            }
        }
    }

    fn primary_screen_size(&self) -> ScreenRect {
        unsafe {
            let w = GetSystemMetrics(SM_CXSCREEN).max(800);
            let h = GetSystemMetrics(SM_CYSCREEN).max(600);
            ScreenRect {
                x: 0,
                y: 0,
                width: w,
                height: h,
            }
        }
    }

    fn register_global_hotkey(
        &self,
        hotkey: &str,
        on_signal: Box<dyn Fn(HotkeySignal) + Send + Sync>,
    ) -> Result<HotkeyGuard, String> {
        let (mods, vk) = parse_windows_hotkey(hotkey);
        let stop = Arc::new(AtomicBool::new(false));
        let stop_t = Arc::clone(&stop);
        let (ready_tx, ready_rx) = std::sync::mpsc::channel::<Result<(), String>>();

        std::thread::Builder::new()
            .name("shuno-hotkey".into())
            .spawn(move || {
                const HOTKEY_ID: i32 = 1;
                let reg_res = unsafe { RegisterHotKey(None, HOTKEY_ID, mods, vk) };
                if let Err(e) = reg_res {
                    let _ = ready_tx.send(Err(format!("Hotkey already in use ({e})")));
                    return;
                }
                let _ = ready_tx.send(Ok(()));

                let mut msg = MSG::default();
                let mut key_held = false;
                while !stop_t.load(Ordering::Relaxed) {
                    unsafe {
                        while PeekMessageW(&mut msg, None, 0, 0, PM_REMOVE).as_bool() {
                            if msg.message == WM_HOTKEY && msg.wParam.0 == HOTKEY_ID as usize {
                                key_held = true;
                                on_signal(HotkeySignal::Down);
                            }
                        }
                        if key_held && GetAsyncKeyState(vk as i32) >= 0 {
                            key_held = false;
                            on_signal(HotkeySignal::Up);
                        }
                    }
                    std::thread::sleep(Duration::from_millis(15));
                }

                unsafe {
                    let _ = UnregisterHotKey(None, HOTKEY_ID);
                }
            })
            .map_err(|e| format!("spawn hotkey thread: {e}"))?;

        match ready_rx.recv_timeout(Duration::from_secs(2)) {
            Ok(Ok(())) => Ok(HotkeyGuard::new(stop)),
            Ok(Err(e)) => Err(e),
            Err(_) => Err("Hotkey registration timed out".into()),
        }
    }

    fn permissions(&self) -> Vec<PermissionState> {
        vec![
            PermissionState {
                kind: Permission::Microphone,
                granted: true,
                available: true,
            },
            PermissionState {
                kind: Permission::Accessibility,
                granted: true,
                available: true,
            },
            PermissionState {
                kind: Permission::SystemAudio,
                granted: true,
                available: true,
            },
        ]
    }

    fn open_permission(&self, which: Permission) {
        if which == Permission::Microphone {
            let _ = std::process::Command::new("cmd")
                .args(["/C", "start", "ms-settings:privacy-microphone"])
                .spawn();
        }
    }

    fn open_url(&self, url: &str) {
        if url.starts_with("https://") || url.starts_with("http://") {
            let _ = std::process::Command::new("cmd")
                .args(["/C", "start", "", url])
                .spawn();
        }
    }

    fn set_start_with_system(&self, on: bool) -> Result<(), String> {
        let subkey: Vec<u16> = "Software\\Microsoft\\Windows\\CurrentVersion\\Run\0"
            .encode_utf16()
            .collect();
        let value_name: Vec<u16> = format!("{}\0", brand::NAME_EN).encode_utf16().collect();
        unsafe {
            let mut hkey = Default::default();
            if RegOpenKeyExW(
                HKEY_CURRENT_USER,
                PCWSTR(subkey.as_ptr()),
                Some(0),
                KEY_SET_VALUE,
                &mut hkey,
            )
            .is_err()
            {
                return Err("Could not open Run registry key".into());
            }
            let res = if on {
                let exe = std::env::current_exe().map_err(|e| e.to_string())?;
                let quoted = format!("\"{}\"\0", exe.display());
                let utf16: Vec<u16> = quoted.encode_utf16().collect();
                let bytes = std::slice::from_raw_parts(utf16.as_ptr() as *const u8, utf16.len() * 2);
                RegSetValueExW(hkey, PCWSTR(value_name.as_ptr()), Some(0), REG_SZ, Some(bytes))
                    .ok()
                    .map_err(|e| format!("RegSetValueExW: {e}"))
            } else {
                let _ = RegDeleteValueW(hkey, PCWSTR(value_name.as_ptr()));
                Ok(())
            };
            let _ = RegCloseKey(hkey);
            res
        }
    }

    fn fullscreen_app_active(&self) -> bool {
        false
    }

    fn os_name(&self) -> &'static str {
        "windows"
    }
}

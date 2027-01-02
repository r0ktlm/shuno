//! Voice typing state machine and guaranteed zero-or-one-time text insertion.
//!
//! State machine (DESKTOP_PLAN.md §7 + owner UX decisions):
//! `Resting -> Starting -> Listening -> Writing -> Done(4s Undo) -> Resting`
//! with `Cancelled` (Esc) and `Problem(3s)`.
//! Single-language modes (`bn`/`en`) use fast-path live finish; Smart mode runs the final pass.

use std::time::{Duration, Instant};

use crate::data::settings::{InsertPreference, TriggerMode};
use crate::platform::{FocusInfo, InsertMode, InsertResult, Platform};

pub const HOLD_THRESHOLD: Duration = Duration::from_millis(350);
pub const MAX_DICTATION_DURATION: Duration = Duration::from_secs(10 * 60);
pub const DONE_UNDO_DURATION: Duration = Duration::from_secs(4);
pub const PROBLEM_BANNER_DURATION: Duration = Duration::from_secs(3);

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum DictationState {
    Resting,
    Starting,
    Listening { latched_press_mode: bool },
    Writing,
    Done,
    Cancelled,
    Problem,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum DictationEvent {
    HotkeyDown,
    HotkeyUp,
    EscapePressed,
    SilenceTimeout,
    FinalTextReady,
    EngineError,
    TimerExpired,
    OtherAppInputDetected,
}

pub struct DictationMachine {
    pub state: DictationState,
    pub trigger_mode: TriggerMode,
    pub pressed_at: Option<Instant>,
    pub state_entered_at: Instant,
    pub captured_focus: Option<FocusInfo>,
    pub live_draft: String,
    pub last_inserted_app: Option<String>,
    pub undo_available: bool,
    pub inserted_this_session: bool,
}

impl DictationMachine {
    pub fn new(trigger_mode: TriggerMode) -> Self {
        Self {
            state: DictationState::Resting,
            trigger_mode,
            pressed_at: None,
            state_entered_at: Instant::now(),
            captured_focus: None,
            live_draft: String::new(),
            last_inserted_app: None,
            undo_available: false,
            inserted_this_session: false,
        }
    }

    /// Process a state-machine event at timestamp `now`.
    pub fn handle(&mut self, event: DictationEvent, now: Instant, current_focus: Option<FocusInfo>) {
        match (self.state, event) {
            (DictationState::Resting | DictationState::Done | DictationState::Problem | DictationState::Cancelled, DictationEvent::HotkeyDown) => {
                self.state = DictationState::Listening {
                    latched_press_mode: self.trigger_mode == TriggerMode::PressOnly,
                };
                self.pressed_at = Some(now);
                self.state_entered_at = now;
                self.captured_focus = current_focus;
                self.live_draft.clear();
                self.undo_available = false;
                self.inserted_this_session = false;
            }
            (DictationState::Listening { latched_press_mode }, DictationEvent::HotkeyUp) => {
                let held = self
                    .pressed_at
                    .map(|t| now.saturating_duration_since(t))
                    .unwrap_or(Duration::ZERO);
                match self.trigger_mode {
                    TriggerMode::HoldOnly => {
                        self.state = DictationState::Writing;
                        self.state_entered_at = now;
                    }
                    TriggerMode::PressOnly => {
                        // Ignore key up in press-only mode; next press stops.
                    }
                    TriggerMode::HoldAndPress => {
                        if !latched_press_mode && held > HOLD_THRESHOLD {
                            self.state = DictationState::Writing;
                            self.state_entered_at = now;
                        } else if !latched_press_mode {
                            self.state = DictationState::Listening {
                                latched_press_mode: true,
                            };
                        }
                    }
                }
            }
            (DictationState::Listening { latched_press_mode: true }, DictationEvent::HotkeyDown) => {
                self.state = DictationState::Writing;
                self.state_entered_at = now;
            }
            (DictationState::Listening { latched_press_mode: true }, DictationEvent::SilenceTimeout) => {
                self.state = DictationState::Writing;
                self.state_entered_at = now;
            }
            (DictationState::Starting | DictationState::Listening { .. } | DictationState::Writing, DictationEvent::EscapePressed) => {
                self.state = DictationState::Cancelled;
                self.state_entered_at = now;
                self.live_draft.clear();
                self.undo_available = false;
            }
            (DictationState::Writing, DictationEvent::FinalTextReady) => {
                self.state = DictationState::Done;
                self.state_entered_at = now;
                self.undo_available = true;
            }
            (_, DictationEvent::EngineError) => {
                self.state = DictationState::Problem;
                self.state_entered_at = now;
                self.undo_available = false;
            }
            (DictationState::Done, DictationEvent::OtherAppInputDetected | DictationEvent::TimerExpired) => {
                self.state = DictationState::Resting;
                self.undo_available = false;
            }
            (DictationState::Problem | DictationState::Cancelled, DictationEvent::TimerExpired) => {
                self.state = DictationState::Resting;
            }
            _ => {}
        }
    }

    /// Insert final text into the originally focused app at most once.
    /// If the user switched to a different app, copies to clipboard instead of typing there.
    pub fn finish_and_insert(
        &mut self,
        platform: &dyn Platform,
        text: &str,
        pref: InsertPreference,
    ) -> InsertResult {
        if self.inserted_this_session || text.trim().is_empty() {
            return InsertResult::CopiedOnly;
        }
        self.inserted_this_session = true;

        let now_focus = platform.focus_info();
        if now_focus.is_password_box {
            self.state = DictationState::Problem;
            self.undo_available = false;
            return InsertResult::BlockedPassword;
        }

        // If the user switched apps while waiting, never type into the wrong app.
        let same_app = self
            .captured_focus
            .as_ref()
            .map(|f| f.app_id == now_focus.app_id)
            .unwrap_or(true);

        let mode = if !same_app {
            InsertMode::CopyOnly
        } else {
            match pref {
                InsertPreference::Paste => InsertMode::Paste,
                InsertPreference::TypeChars => InsertMode::TypeChars,
                InsertPreference::CopyOnly => InsertMode::CopyOnly,
            }
        };

        let res = platform.insert(text, mode);
        match res {
            InsertResult::Inserted => {
                self.last_inserted_app = Some(now_focus.app_id);
                self.state = DictationState::Done;
                self.undo_available = true;
            }
            InsertResult::CopiedOnly | InsertResult::BlockedElevated | InsertResult::BlockedPassword => {
                self.state = DictationState::Problem;
                self.undo_available = false;
            }
        }
        res
    }

    /// Trigger Undo (`Ctrl+Z` / `Cmd+Z`) only if the same app is still focused.
    pub fn trigger_undo(&mut self, platform: &dyn Platform) -> bool {
        if !self.undo_available {
            return false;
        }
        let now_focus = platform.focus_info();
        if self.last_inserted_app.as_deref() == Some(now_focus.app_id.as_str()) {
            self.undo_available = false;
            self.state = DictationState::Resting;
            platform.undo_last()
        } else {
            self.undo_available = false;
            false
        }
    }
}

/// Whether to use the fast-path `LiveSession::finish()` (single-language `bn`/`en`)
/// vs full final WAV pass (`smart` mixed mode).
pub fn should_use_fast_path(speech_mode: &str) -> bool {
    !speech_mode.eq_ignore_ascii_case("smart")
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::{AtomicUsize, Ordering};

    struct FakePlatform {
        focus: FocusInfo,
        insert_calls: AtomicUsize,
        undo_calls: AtomicUsize,
        last_mode: std::sync::Mutex<Option<InsertMode>>,
    }

    impl FakePlatform {
        fn new(app_id: &str, password: bool) -> Self {
            Self {
                focus: FocusInfo {
                    app_id: app_id.into(),
                    is_password_box: password,
                    is_elevated: false,
                },
                insert_calls: AtomicUsize::new(0),
                undo_calls: AtomicUsize::new(0),
                last_mode: std::sync::Mutex::new(None),
            }
        }
    }

    impl Platform for FakePlatform {
        fn focus_info(&self) -> FocusInfo {
            self.focus.clone()
        }
        fn caret_rect(&self) -> Option<crate::platform::ScreenRect> {
            None
        }
        fn insert(&self, _text: &str, mode: InsertMode) -> InsertResult {
            self.insert_calls.fetch_add(1, Ordering::SeqCst);
            *self.last_mode.lock().unwrap() = Some(mode);
            if mode == InsertMode::CopyOnly {
                InsertResult::CopiedOnly
            } else {
                InsertResult::Inserted
            }
        }
        fn undo_last(&self) -> bool {
            self.undo_calls.fetch_add(1, Ordering::SeqCst);
            true
        }
        fn prepare_overlay(&self, _w: &slint::Window) {}
        fn permissions(&self) -> Vec<crate::platform::PermissionState> {
            vec![]
        }
        fn open_permission(&self, _w: crate::platform::Permission) {}
        fn set_start_with_system(&self, _on: bool) -> Result<(), String> {
            Ok(())
        }
        fn fullscreen_app_active(&self) -> bool {
            false
        }
        fn os_name(&self) -> &'static str {
            "test"
        }
    }

    #[test]
    fn hold_vs_short_press_and_esc() {
        let t0 = Instant::now();
        let mut m = DictationMachine::new(TriggerMode::HoldAndPress);
        let focus = FocusInfo {
            app_id: "notepad".into(),
            is_password_box: false,
            is_elevated: false,
        };

        // Hold > 350ms -> stops on key up
        m.handle(DictationEvent::HotkeyDown, t0, Some(focus.clone()));
        m.handle(DictationEvent::HotkeyUp, t0 + Duration::from_millis(500), Some(focus.clone()));
        assert_eq!(m.state, DictationState::Writing);

        // Esc cancels
        m.handle(DictationEvent::EscapePressed, t0 + Duration::from_millis(520), None);
        assert_eq!(m.state, DictationState::Cancelled);

        // Short press (< 350ms) stays listening until second press
        m.handle(DictationEvent::HotkeyDown, t0 + Duration::from_secs(1), Some(focus.clone()));
        m.handle(DictationEvent::HotkeyUp, t0 + Duration::from_millis(1150), Some(focus.clone()));
        assert_eq!(
            m.state,
            DictationState::Listening {
                latched_press_mode: true
            }
        );
        m.handle(DictationEvent::HotkeyDown, t0 + Duration::from_secs(3), Some(focus));
        assert_eq!(m.state, DictationState::Writing);
    }

    #[test]
    fn never_inserts_twice_or_in_password_box_or_wrong_app() {
        let t0 = Instant::now();
        let mut m = DictationMachine::new(TriggerMode::HoldAndPress);
        let notepad = FakePlatform::new("notepad", false);
        m.handle(DictationEvent::HotkeyDown, t0, Some(notepad.focus_info()));

        // First insert succeeds, second call in same session is ignored
        assert_eq!(
            m.finish_and_insert(&notepad, "হ্যালো", InsertPreference::Paste),
            InsertResult::Inserted
        );
        let _ = m.finish_and_insert(&notepad, "হ্যালো", InsertPreference::Paste);
        assert_eq!(notepad.insert_calls.load(Ordering::SeqCst), 1);

        // Undo works on same app
        assert!(m.trigger_undo(&notepad));
        assert_eq!(notepad.undo_calls.load(Ordering::SeqCst), 1);

        // Password box blocks insertion
        let pw = FakePlatform::new("chrome", true);
        m.handle(DictationEvent::HotkeyDown, t0 + Duration::from_secs(2), Some(pw.focus_info()));
        assert_eq!(
            m.finish_and_insert(&pw, "secret", InsertPreference::Paste),
            InsertResult::BlockedPassword
        );
        assert_eq!(pw.insert_calls.load(Ordering::SeqCst), 0);

        // App focus switch downgrades to CopyOnly
        let other = FakePlatform::new("slack", false);
        m.handle(DictationEvent::HotkeyDown, t0 + Duration::from_secs(4), Some(notepad.focus_info()));
        assert_eq!(
            m.finish_and_insert(&other, "hello", InsertPreference::Paste),
            InsertResult::CopiedOnly
        );
        assert_eq!(*other.last_mode.lock().unwrap(), Some(InsertMode::CopyOnly));
    }

    #[test]
    fn fast_path_for_single_language_only() {
        assert!(should_use_fast_path("bn"));
        assert!(should_use_fast_path("en"));
        assert!(!should_use_fast_path("smart"));
    }
}

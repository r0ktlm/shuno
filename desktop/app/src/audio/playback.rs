//! Playback state controller for single or dual-track transcript audio.

#[derive(Clone, Debug)]
pub struct PlaybackState {
    pub playing: bool,
    pub position_ms: u32,
    pub duration_ms: u32,
    pub speed: f32,
}

impl PlaybackState {
    pub fn new(duration_ms: u32) -> Self {
        Self {
            playing: false,
            position_ms: 0,
            duration_ms,
            speed: 1.0,
        }
    }

    pub fn seek_ms(&mut self, ms: u32) {
        self.position_ms = ms.min(self.duration_ms);
    }

    pub fn skip_by_secs(&mut self, delta_secs: i32) {
        let next = self.position_ms as i64 + delta_secs as i64 * 1000;
        self.position_ms = next.clamp(0, self.duration_ms as i64) as u32;
    }

    pub fn cycle_speed(&mut self) {
        self.speed = match self.speed {
            s if (s - 1.0).abs() < 0.05 => 1.25,
            s if (s - 1.25).abs() < 0.05 => 1.5,
            s if (s - 1.5).abs() < 0.05 => 2.0,
            s if (s - 2.0).abs() < 0.05 => 0.75,
            _ => 1.0,
        };
    }
}

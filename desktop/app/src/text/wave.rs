//! SVG path generators for Shuno's signature hanging-line (মাত্রা) waves:
//! `live`, `settle`, `duo`, and `flat`, plus reduced-motion thickness mode (2..6 px).

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum WaveMode {
    Flat,
    Live,
    Settle,
    Duo,
}

/// Convert raw RMS sample level to normalized 0.0..1.0 (-50 dB to -10 dB).
pub fn rms_to_level(rms: f32) -> f32 {
    if rms <= 1e-6 {
        return 0.0;
    }
    let db = 20.0 * rms.log10();
    ((db + 50.0) / 40.0).clamp(0.0, 1.0)
}

/// Exponential rise (40 ms) / fall (180 ms) envelope smoother for 30 fps updates.
pub fn smooth_level(prev: f32, target: f32, dt_ms: f32) -> f32 {
    let tau = if target > prev { 40.0 } else { 180.0 };
    let alpha = 1.0 - (-dt_ms / tau).exp();
    (prev + (target - prev) * alpha).clamp(0.0, 1.0)
}

/// Reduced-motion stroke thickness (2.0..6.0 px) when OS "Less motion" is enabled.
pub fn reduced_motion_thickness(level: f32) -> f32 {
    2.0 + level.clamp(0.0, 1.0) * 4.0
}

/// Generate an SVG path string matching `design/desktop/DESIGN.html`.
#[allow(clippy::too_many_arguments)]
pub fn generate_wave_path(
    width: f32,
    height: f32,
    amplitude: f32,
    mode: WaveMode,
    progress: f32,
    time_s: f32,
    me_level: f32,
    other_level: f32,
) -> String {
    let mid_y = height * 0.5;
    if mode == WaveMode::Flat || amplitude <= 0.05 {
        return format!("M0 {mid_y:.1} L{width:.1} {mid_y:.1}");
    }

    let steps = ((width / 3.0) as usize).clamp(32, 240);
    let mut path = String::with_capacity(steps * 14);

    for i in 0..=steps {
        let u = i as f32 / steps as f32;
        let x = u * width;
        let mut y = mid_y;

        match mode {
            WaveMode::Flat => {}
            WaveMode::Live => {
                let env = (std::f32::consts::PI * u).sin().max(0.0).powf(1.4);
                let osc = 0.6 * (x * 0.085 - time_s * 4.0).sin()
                    + 0.4 * (x * 0.143 + time_s * 2.7 + 1.0).sin();
                y += env * amplitude * osc;
            }
            WaveMode::Settle => {
                if u > progress {
                    let v = (u - progress) / (1.0 - progress).max(0.001);
                    let env = (v * 5.0).min(1.0) * ((1.0 - v) * 6.0 + 0.05).min(1.0);
                    let osc = 0.6 * (x * 0.085 - time_s * 4.0).sin()
                        + 0.4 * (x * 0.143 + time_s * 2.7 + 1.0).sin();
                    y += env * amplitude * osc;
                }
            }
            WaveMode::Duo => {
                let k = (0.62 * (x * 0.16 - time_s * 3.0).sin()
                    + 0.38 * (x * 0.31 + time_s * 2.0).sin())
                .abs();
                let up = me_level * ((u * 3.0 * std::f32::consts::PI).sin().max(0.0));
                let dn = other_level * (((u * 3.0 + 0.5) * std::f32::consts::PI).sin().max(0.0));
                y += amplitude * (dn - up) * (0.25 + 0.75 * k);
            }
        }

        if i == 0 {
            path.push_str(&format!("M{x:.1} {y:.1}"));
        } else {
            path.push_str(&format!(" L{x:.1} {y:.1}"));
        }
    }

    path
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn wave_paths_are_valid_svg() {
        let flat = generate_wave_path(400.0, 40.0, 12.0, WaveMode::Flat, 0.0, 0.0, 0.0, 0.0);
        assert!(flat.starts_with("M0 "));
        let live = generate_wave_path(400.0, 40.0, 12.0, WaveMode::Live, 0.0, 1.2, 0.5, 0.0);
        assert!(live.contains('L'));
        assert!((reduced_motion_thickness(0.0) - 2.0).abs() < 1e-4);
        assert!((reduced_motion_thickness(1.0) - 6.0).abs() < 1e-4);
    }
}

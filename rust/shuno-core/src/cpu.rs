//! Big-core CPU affinity pinning and thread count selection for TinyASR.
//!
//! Mirrors the C helper in `tinyasr/include/tinyasr.h`: reads
//! `/sys/devices/system/cpu/cpuN/cpu_capacity`, keeps cores with at least 90%
//! of the maximum capacity, pins the current thread via `sched_setaffinity`,
//! and returns the thread count clamped to `1..=4`.

/// Maximum number of threads we ever hand to TinyASR.
pub const MAX_THREADS: usize = 4;

#[cfg(any(target_os = "android", target_os = "linux"))]
pub fn pin_to_big_cores() -> usize {
    let mut caps: Vec<(usize, u32)> = Vec::new();
    let mut max_cap: u32 = 0;

    for cpu in 0..128 {
        let path = format!("/sys/devices/system/cpu/cpu{cpu}/cpu_capacity");
        let Ok(raw) = std::fs::read_to_string(&path) else {
            break;
        };
        let cap = raw.trim().parse::<u32>().unwrap_or(0);
        if cap > max_cap {
            max_cap = cap;
        }
        caps.push((cpu, cap));
    }

    if caps.is_empty() || max_cap == 0 {
        return 1;
    }

    let threshold = max_cap.saturating_mul(9);
    let mut big_cpus: Vec<usize> = Vec::new();
    for (cpu, cap) in caps {
        if cap.saturating_mul(10) >= threshold {
            big_cpus.push(cpu);
        }
    }

    if big_cpus.is_empty() {
        return 1;
    }

    // Safety: standard Linux/Android libc `cpu_set_t` and `sched_setaffinity` on current thread (pid 0).
    unsafe {
        let mut set: libc::cpu_set_t = std::mem::zeroed();
        libc::CPU_ZERO(&mut set);
        for &cpu in &big_cpus {
            if cpu < libc::CPU_SETSIZE as usize {
                libc::CPU_SET(cpu, &mut set);
            }
        }
        let _ = libc::sched_setaffinity(0, std::mem::size_of::<libc::cpu_set_t>(), &set);
    }

    big_cpus.len().clamp(1, MAX_THREADS)
}

#[cfg(not(any(target_os = "android", target_os = "linux")))]
pub fn pin_to_big_cores() -> usize {
    1
}

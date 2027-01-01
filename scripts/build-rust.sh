#!/usr/bin/env bash
set -euo pipefail

# Build libshuno.so for Android ABIs, generate UniFFI Kotlin bindings,
# and verify 16 KB ELF LOAD page alignment.

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
RUST_DIR="$ROOT_DIR/rust"
JNILIBS_DIR="$ROOT_DIR/android/app/src/main/jniLibs"
KOTLIN_OUT="$ROOT_DIR/android/app/src/main/java"

export CARGO_NDK_PLATFORM=29
# Ensure 16 KB page alignment on Android 15+ devices
export RUSTFLAGS="${RUSTFLAGS:-} -C link-arg=-Wl,-z,max-page-size=16384"

cd "$RUST_DIR"

echo "[build-rust] Building libshuno.so for arm64-v8a and x86_64..."
cargo ndk -t arm64-v8a -t x86_64 -o "$JNILIBS_DIR" build --release -p shuno-ffi

echo "[build-rust] Generating UniFFI Kotlin bindings..."
cargo run --release -p uniffi-bindgen -- generate \
  --library target/aarch64-linux-android/release/libshuno.so \
  --language kotlin \
  --no-format \
  --config shuno-ffi/uniffi.toml \
  --out-dir "$KOTLIN_OUT"

echo "[build-rust] Generated Kotlin files:"
find "$KOTLIN_OUT/app/shuno/voice/ffi" -name '*.kt' -print

# Find NDK llvm-readelf (may be a symlink to llvm-readobj in NDK 28+)
READELF=""
if [[ -n "${ANDROID_NDK_HOME:-}" && -x "$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf" ]]; then
  READELF="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf"
elif [[ -n "${ANDROID_NDK_HOME:-}" ]]; then
  READELF="$(find "$ANDROID_NDK_HOME/toolchains/llvm/prebuilt" -name llvm-readelf \( -type f -o -type l \) | head -n 1 || true)"
elif command -v readelf >/dev/null 2>&1; then
  READELF="$(command -v readelf)"
fi

if [[ -z "$READELF" ]]; then
  echo "ERROR: llvm-readelf not found in ANDROID_NDK_HOME or ANDROID_HOME" >&2
  exit 1
fi

check_align() {
  local so_file="$1"
  echo "[align] Checking 16 KB LOAD alignment: $so_file"
  python3 - "$READELF" "$so_file" <<'PYEOF'
import re, subprocess, sys
readelf, so_file = sys.argv[1], sys.argv[2]
out = subprocess.check_output([readelf, "-l", so_file], text=True)
loads = [line.strip() for line in out.splitlines() if line.strip().startswith("LOAD")]
if not loads:
    raise SystemExit(f"ERROR: no LOAD segments found in {so_file}")
for line in loads:
    m = re.search(r"0x([0-9a-fA-F]+)\s*$", line)
    if not m:
        raise SystemExit(f"ERROR: cannot parse alignment in: {line}")
    align = int(m.group(1), 16)
    print(f"  {line}")
    if align < 0x4000:
        raise SystemExit(f"FAIL: {so_file} LOAD align 0x{align:x} < 0x4000 (16 KB)")
print(f"  OK: all LOAD segments aligned >= 16 KB")
PYEOF
}

check_align "$JNILIBS_DIR/arm64-v8a/libshuno.so"
check_align "$JNILIBS_DIR/x86_64/libshuno.so"

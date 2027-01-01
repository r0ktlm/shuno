#!/usr/bin/env bash
set -euo pipefail

# Download and verify the four built-in TinyASR model files.
# Never silently accept a hash mismatch: if upstream changed a file, fail immediately.

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
BASE_URL="https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models"

CACHE_DIR="${SHUNO_MODELS_CACHE:-$ROOT_DIR/models/cache}"
ASSETS_DIR="$ROOT_DIR/android/app/src/main/assets/models"
WRITE_ASSETS=0
UNPACK_DIR=""

while [[ $# -gt 0 ]]; do
  case "$1" in
    --cache-dir)
      CACHE_DIR="$2"
      shift 2
      ;;
    --assets)
      WRITE_ASSETS=1
      shift
      ;;
    --assets-dir)
      ASSETS_DIR="$2"
      WRITE_ASSETS=1
      shift 2
      ;;
    --unpack)
      UNPACK_DIR="$2"
      shift 2
      ;;
    -h|--help)
      echo "Usage: $0 [--cache-dir DIR] [--assets] [--assets-dir DIR] [--unpack DIR]"
      exit 0
      ;;
    *)
      echo "Unknown argument: $1" >&2
      exit 1
      ;;
  esac
done

# Default behavior when neither --assets nor --unpack is given: populate Android assets
if [[ "$WRITE_ASSETS" -eq 0 && -z "$UNPACK_DIR" ]]; then
  WRITE_ASSETS=1
fi

mkdir -p "$CACHE_DIR"
if [[ "$WRITE_ASSETS" -eq 1 ]]; then
  mkdir -p "$ASSETS_DIR"
fi
if [[ -n "$UNPACK_DIR" ]]; then
  mkdir -p "$UNPACK_DIR"
fi

# Format: filename|download_bytes|unpacked_bytes|sha256_of_gz
MODELS=(
  "bn.tzf.gz|35834382|40115488|acf676cdf33b97072f83224a5af7af105f1a4d86d7e448b6a4afc5d387cba791"
  "en-ru-uk.tzf.gz|33400935|38257705|5215d4e6c90b9c119f1267862d83833ba5b6ea9c28c5df4ebefe4265e26f2f53"
  "tinylid.bin.gz|3877996|4443098|40237963d6012b31ac8a62a3efe887f0a1a1a07ed6dd99bf0b3e48b739029876"
  "silero_vad.onnx.gz|1936861|2204103|4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13"
)

file_size() {
  wc -c < "$1" | tr -d '[:space:]'
}

sha256_of() {
  sha256sum "$1" | awk '{print $1}'
}

SUMMARY_LINES=()
SUMMARY_LINES+=("## Built-in Model Verification")
SUMMARY_LINES+=("")
SUMMARY_LINES+=("| File | Download bytes | Unpacked bytes | SHA-256 (.gz) | Status |")
SUMMARY_LINES+=("|---|---:|---:|---|---|")

for entry in "${MODELS[@]}"; do
  IFS='|' read -r filename expected_dl expected_unpacked expected_sha <<< "$entry"
  cached="$CACHE_DIR/$filename"

  need_download=1
  if [[ -f "$cached" ]]; then
    actual_sha="$(sha256_of "$cached")"
    actual_size="$(file_size "$cached")"
    if [[ "$actual_sha" == "$expected_sha" && "$actual_size" == "$expected_dl" ]]; then
      echo "[ok] cached $filename ($actual_size bytes)"
      need_download=0
    else
      echo "[warn] cached $filename mismatch (size=$actual_size sha=$actual_sha); re-downloading..."
      rm -f "$cached"
    fi
  fi

  if [[ "$need_download" -eq 1 ]]; then
    tmp="$cached.tmp.$$"
    echo "[download] $BASE_URL/$filename"
    curl -fsSL --retry 3 --retry-delay 2 -o "$tmp" "$BASE_URL/$filename"
    actual_sha="$(sha256_of "$tmp")"
    actual_size="$(file_size "$tmp")"
    if [[ "$actual_sha" != "$expected_sha" ]]; then
      rm -f "$tmp"
      echo "ERROR: SHA-256 mismatch for $filename!" >&2
      echo "  expected: $expected_sha" >&2
      echo "  actual:   $actual_sha" >&2
      echo "Upstream file may have changed. Stopping." >&2
      exit 1
    fi
    if [[ "$actual_size" != "$expected_dl" ]]; then
      rm -f "$tmp"
      echo "ERROR: Size mismatch for $filename! expected=$expected_dl actual=$actual_size" >&2
      exit 1
    fi
    mv "$tmp" "$cached"
    echo "[verified] $filename ($actual_size bytes, sha256=$actual_sha)"
  fi

  base_name="${filename%.gz}"

  if [[ "$WRITE_ASSETS" -eq 1 ]]; then
    pack_dest="$ASSETS_DIR/${base_name}.pack"
    cp "$cached" "$pack_dest"
  fi

  unpacked_status="skipped"
  if [[ -n "$UNPACK_DIR" ]]; then
    unpack_dest="$UNPACK_DIR/$base_name"
    if [[ ! -f "$unpack_dest" || "$(file_size "$unpack_dest")" != "$expected_unpacked" ]]; then
      tmp_unpack="$unpack_dest.tmp.$$"
      gzip -dc "$cached" > "$tmp_unpack"
      actual_unpacked="$(file_size "$tmp_unpack")"
      if [[ "$actual_unpacked" != "$expected_unpacked" ]]; then
        rm -f "$tmp_unpack"
        echo "ERROR: Unpacked size mismatch for $base_name! expected=$expected_unpacked actual=$actual_unpacked" >&2
        exit 1
      fi
      mv "$tmp_unpack" "$unpack_dest"
    fi
    unpacked_status="$expected_unpacked"
  fi

  SUMMARY_LINES+=("| \`$filename\` | $expected_dl | $unpacked_status | \`${expected_sha:0:16}…\` | Verified |")
done

if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then
  printf '%s\n' "${SUMMARY_LINES[@]}" >> "$GITHUB_STEP_SUMMARY"
fi

echo "All 4 built-in models verified successfully."

#!/usr/bin/env bash
set -euo pipefail

# Fetch a small set of real CC BY 4.0 Google FLEURS clips (Bangla + English)
# and build a mixed Bangla+English+Bangla test clip with 0.8s pauses.
# Attribution: Google FLEURS dataset (Conneau et al., 2022), CC BY 4.0.

OUT_DIR="${1:-models/testdata}"
mkdir -p "$OUT_DIR/bn" "$OUT_DIR/en" "$OUT_DIR/mixed"

if [[ -f "$OUT_DIR/.ready_v1" ]]; then
  echo "[ok] FLEURS test audio already present in $OUT_DIR"
  exit 0
fi

python3 - "$OUT_DIR" <<'PYEOF'
import io
import os
import struct
import subprocess
import sys
import tarfile
import urllib.request
import wave

out_dir = sys.argv[1]
BASE = "https://huggingface.co/datasets/google/fleurs/resolve/main/data"

def load_tsv(lang_cfg):
    url = f"{BASE}/{lang_cfg}/test.tsv"
    req = urllib.request.Request(url, headers={"User-Agent": "shuno-ci"})
    with urllib.request.urlopen(req, timeout=60) as resp:
        text = resp.read().decode("utf-8")
    mapping = {}
    for line in text.splitlines():
        parts = line.split("\t")
        if len(parts) >= 3:
            # col 1 = filename, col 2 = raw transcription (with punctuation)
            mapping[parts[1].strip()] = parts[2].strip()
    return mapping

def stream_extract_clips(lang_cfg, target_dir, tsv_map, want=3):
    url = f"{BASE}/{lang_cfg}/audio/test.tar.gz"
    proc = subprocess.Popen(
        ["curl", "-fsSL", url],
        stdout=subprocess.PIPE,
        stderr=subprocess.DEVNULL,
    )
    saved = []
    try:
        with tarfile.open(fileobj=proc.stdout, mode="r|gz") as tf:
            for member in tf:
                if not member.isfile() or not member.name.endswith(".wav"):
                    continue
                fname = os.path.basename(member.name)
                if fname not in tsv_map:
                    continue
                f = tf.extractfile(member)
                if f is None:
                    continue
                raw = f.read()
                # Keep clips between 3s and 12s (96 KB .. 400 KB at 16 kHz mono 16-bit)
                if not (96_000 <= len(raw) <= 420_000):
                    continue
                idx = len(saved) + 1
                wav_path = os.path.join(target_dir, f"{lang_cfg}_{idx:02d}.wav")
                txt_path = os.path.join(target_dir, f"{lang_cfg}_{idx:02d}.txt")
                with open(wav_path, "wb") as wf:
                    wf.write(raw)
                with open(txt_path, "w", encoding="utf-8") as tf_out:
                    tf_out.write(tsv_map[fname] + "\n")
                saved.append((wav_path, tsv_map[fname]))
                print(f"[fleurs] saved {wav_path} ({len(raw)} bytes)")
                if len(saved) >= want:
                    break
    finally:
        proc.terminate()
        try:
            proc.wait(timeout=5)
        except Exception:
            proc.kill()
    if len(saved) < want:
        raise RuntimeError(f"Only extracted {len(saved)}/{want} clips for {lang_cfg}")
    return saved

def read_pcm16(path):
    with open(path, "rb") as f:
        data = f.read()
    assert data[:4] == b"RIFF" and data[8:12] == b"WAVE", "not a WAV"
    pos = 12
    fmt_tag = ch = sr = bits = 0
    raw = b""
    while pos + 8 <= len(data):
        cid = data[pos:pos+4]
        csz = struct.unpack_from("<I", data, pos + 4)[0]
        pos += 8
        chunk = data[pos:pos+csz]
        pos += csz + (csz & 1)
        if cid == b"fmt ":
            fmt_tag, ch, sr, _, _, bits = struct.unpack_from("<HHIIHH", chunk, 0)
        elif cid == b"data":
            raw = chunk
    assert sr == 16000 and ch == 1, f"expected 16kHz mono, got {sr}Hz {ch}ch"
    if fmt_tag == 1 and bits == 16:
        n = len(raw) // 2
        return list(struct.unpack(f"<{n}h", raw[:n*2]))
    elif fmt_tag == 3 and bits == 32:
        n = len(raw) // 4
        floats = struct.unpack(f"<{n}f", raw[:n*4])
        return [max(-32768, min(32767, int(round(x * 32767.0)))) for x in floats]
    else:
        raise ValueError(f"unsupported WAV fmt={fmt_tag} bits={bits}")

def normalize_pcm16(samples, target_rms=3200.0):
    if not samples:
        return samples
    rms = (sum(s * s for s in samples) / len(samples)) ** 0.5
    if rms < 1.0:
        return samples
    gain = min(max(target_rms / rms, 0.3), 10.0)
    return [max(-32768, min(32767, int(round(s * gain)))) for s in samples]

def write_pcm16(path, samples):
    with wave.open(path, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(16000)
        w.writeframes(struct.pack(f"<{len(samples)}h", *samples))

bn_tsv = load_tsv("bn_in")
en_tsv = load_tsv("en_us")
bn_clips = stream_extract_clips("bn_in", os.path.join(out_dir, "bn"), bn_tsv, want=3)
en_clips = stream_extract_clips("en_us", os.path.join(out_dir, "en"), en_tsv, want=3)

# Build mixed test clip: bn_01 + 0.8s silence + en_01 + 0.8s silence + bn_02 + 0.8s silence + en_02
silence = [0] * int(0.8 * 16000)
mixed_samples = []
mixed_texts = []
for wav_p, ref in [bn_clips[0], en_clips[0], bn_clips[1], en_clips[1]]:
    if mixed_samples:
        mixed_samples.extend(silence)
    mixed_samples.extend(normalize_pcm16(read_pcm16(wav_p)))
    mixed_texts.append(ref)

mixed_wav = os.path.join(out_dir, "mixed", "mixed_bn_en.wav")
mixed_txt = os.path.join(out_dir, "mixed", "mixed_bn_en.txt")
write_pcm16(mixed_wav, mixed_samples)
with open(mixed_txt, "w", encoding="utf-8") as f:
    f.write(" ".join(mixed_texts) + "\n")
print(f"[fleurs] built {mixed_wav} ({len(mixed_samples)/16000:.1f}s)")

with open(os.path.join(out_dir, ".ready_v1"), "w") as f:
    f.write("ok\n")
PYEOF

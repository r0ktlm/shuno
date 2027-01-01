# Shuno — Testing & Device Benchmarks

## Step 3 — Desktop Rust Core (Google FLEURS, CC BY 4.0)

GitHub Actions (`ubuntu-latest`, `run 53141609980`):

| Test set | Mode | WER | CER | Speed |
|---|---|---:|---:|---:|
| Bangla (`bn_in`, 3 clips, 18.3 s) | `bn` | 13.64% | 3.80% | 36.9× |
| English (`en_us`, 3 clips, 14.9 s) | `en` | 4.44% | 4.25% | 53.2× |
| Mixed Bangla + English (24.8 s) | `smart` | **8.89%** | **3.23%** | 36.7× |
| Mixed Bangla + English (24.8 s) | `bn` only | 35.56% | 22.58% | 40.9× |

## Step 4 — Real Phone Verification (`0.1.0-step4`, minified `qa` APK)

- **Device:** OnePlus CPH2621 (Android API 36, 7362 MB RAM, `keepTwoModels=true`)
- **TinyASR engine version:** 10
- **16 KB page alignment (`libshuno.so` + `libjnidispatch.so`):** Verified in CI
- **Model unpack time (first launch):** 1,820 ms
- **Engine init time:** 23 ms
- **Offline mixed Bangla + English WAV (24.8 s):** **9.54× real time** (44 words, Bangla + English accurately separated)
- **Native heap allocated:** 124 MB
- **Crashes:** None

# OpticRec

True AMOLED pixel-black (`#000000`) pro-camera screen & studio audio recorder exclusively engineered for **Android 15+ (API 35+)**, **480 DPI OLED panels**, and **`arm64-v8a`** devices.

## Engines & Studio Capabilities

- **Multi-Codec Hardware VPU Engine**: Native 1:1 resolution capture supporting **AV1 HW**, **H.265 (HEVC) HW**, and **H.264 (AVC) HW** up to **120 FPS**.
- **OpenGL ES 3.0 GPU Compositor**: Zero-copy direct surface mode plus **CFR Sync Lock** (constant frame rate for desktop editors) and **5-tap GPU Text Clarity** tuned for 480 DPI screens.
- **Unified Studio Audio Engine**: 48 kHz 16-bit Stereo internal audio + mono-safe microphone mixer with independent **0%–150% gain sliders**, **Tanh soft-knee studio limiter**, stereo L/R VU metering, **AAC-LC M4A (192/256/320 kbps)**, and **Lossless PCM WAV (1536 kbps)**.
- **Built-in Clip Studio & Player**: Hardware `TextureView` variable-speed player (`0.5×–2.0×`), real decoded audio waveforms, **Lossless MP4 Video Trimmer** (zero re-encoding), **1-Tap M4A Audio Stem Extractor**, instant library search, sort, and batch multi-select delete.
- **1-Tap Studio Presets**: `Pro 120`, `Cinema`, `Creator`, and `WAV Studio`.

## Automatic GitHub APK Builds

Every push to `main` / `master`, pull request, manual dispatch, or `v*` tag automatically runs unit tests and builds a signed **`arm64-v8a`** APK via `.github/workflows/build-apk.yml`.

1. Push this repository to GitHub.
2. Open the **Actions** tab → select the latest **Build OpticRec APK** run.
3. Download the APK from **Artifacts** (or from **Releases** when pushing a `v*` tag).

## Seamless In-Place Updates (No Uninstall Required)

- **Persistent Signing Certificate**: GitHub Actions decodes `.github/signing/opticrec-debug.b64` (or an optional `DEBUG_KEYSTORE_BASE64` secret) on every run so every APK shares the exact same signing key.
- **Stable Application ID**: `com.aistudio.opticrec.vxkqzm` is preserved across all updates.
- **Monotonic Version Code**: Every run strictly increments `versionCode` (`300 + GITHUB_RUN_NUMBER`, `v7.0.<run>`).

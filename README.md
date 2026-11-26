# OpticRec

True AMOLED pixel-black (`#000000`), full-resolution **H.265 (HEVC)** screen recorder with mastering-grade **320 kbps 48 kHz internal audio**, exclusively engineered for **Android 15**, **Samsung One UI 7**, **480 DPI**, and **`arm64-v8a`** devices.

## Automatic GitHub APK Builds

Every push to `main` / `master`, pull request, manual dispatch, or `v*` tag automatically builds an **`arm64-v8a`** APK via `.github/workflows/build-apk.yml` using modern Node 24 actions (`actions/checkout@v5`, `actions/setup-java@v5`, `gradle/actions/setup-gradle@v6`, `actions/upload-artifact@v4`).

1. Push this repository to GitHub.
2. Open the **Actions** tab → select the latest **Build OpticRec APK** run.
3. Download the APK from **Artifacts** (or from **Releases** when pushing a `v*` tag).

## Seamless In-Place Updates (No Uninstall Required)

- **Persistent Signing Certificate**: GitHub Actions decodes `.github/signing/opticrec-debug.b64` (or an optional `DEBUG_KEYSTORE_BASE64` GitHub Secret) on every run so every APK carries the exact same signature.
- **Stable Application ID**: `com.aistudio.opticrec.vxkqzm` never changes.
- **Monotonic Version Code**: Every run increments `versionCode` (`100 + GITHUB_RUN_NUMBER`).

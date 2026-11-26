# OpticRec

High-FPS, AMOLED pitch-black screen recorder engineered for **Android 15**, **Samsung One UI 7**, **480 DPI**, and **ARMv8 (`arm64-v8a`)** hardware encoders.

## Automatic GitHub APK Builds

Every push to `main` / `master`, pull request, manual workflow dispatch, or `v*` git tag automatically builds a ready-to-install APK via `.github/workflows/build-apk.yml`.

1. Push this repository to GitHub.
2. Open the **Actions** tab → select the latest **Build OpticRec APK** run.
3. Download the APK from the **Artifacts** section (or from **Releases** when pushing a tag like `v2.0.0`).

## Seamless In-Place Updates (No Uninstall Needed)

OpticRec is configured so every new build installs directly over the previous version without uninstalling:

- **Persistent Signing Certificate**: GitHub Actions decodes the repository's `debug.keystore.base64` before building, guaranteeing the exact same cryptographic signature across all CI builds and AI Studio builds.
- **Stable Application ID**: `com.aistudio.opticrec.vxkqzm` remains fixed across releases.
- **Monotonic Version Code**: Each GitHub Actions run automatically increments `versionCode` (`100 + GITHUB_RUN_NUMBER`).

### Optional: Custom Release Keystore Signing

To also build a Google Play release-signed APK automatically on GitHub Actions, add these three secrets in **Settings → Secrets and variables → Actions**:

- `RELEASE_KEYSTORE_BASE64`: Base64-encoded `.jks` keystore (`base64 -w 0 my-upload-key.jks`)
- `STORE_PASSWORD`: Keystore password
- `KEY_PASSWORD`: Key password for alias `upload`

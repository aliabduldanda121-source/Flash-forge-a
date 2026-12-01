red and write# FlashForge

Universal Android ROM and firmware flashing utility featuring USB OTG Fastboot host flashing, `.tgz` / `.tar.gz` Fastboot archive extraction, cryptographic package verification, device compatibility checks, and pre-flash Nandroid rescue support.

## Automatic Debug APK Builds & Direct Phone Download

This repository is configured with GitHub Actions (`.github/workflows/android-debug-release.yml`) to automatically run unit tests, build the signed debug APK (`com.aistudio.flashforge.rtxmnp`), and publish direct-download APK assets to **GitHub Releases**.

### How to Set Up & Download on Your Phone

1. Push this project to GitHub (to `main` or `master`, or push a `v*` version tag).
2. GitHub Actions will automatically run the **Build Debug APK & Publish GitHub Release** workflow (you can also trigger it anytime from **Actions → Build Debug APK & Publish GitHub Release → Run workflow**).
3. On your Android phone, open your repository's [Releases page](https://github.com/afamous65-hue/Flash-forge-app/releases) or tap the direct APK download link:
   `https://github.com/afamous65-hue/Flash-forge-app/releases/latest/download/FlashForge-latest-debug.apk`
4. Open the downloaded `.apk` file and tap **Allow** when Android asks permission to install unknown apps.

Check build progress anytime under [GitHub Actions](https://github.com/afamous65-hue/Flash-forge-app/actions).

### What the CI Workflow Does Automatically

- Restores `debug.keystore` from the tracked `debug.keystore.base64` file so debug signing matches across AI Studio and GitHub Actions.
- Installs Gradle `9.3.1` cleanly via `gradle/actions/setup-gradle@v4` without requiring binary wrapper jars in git.
- Runs `:app:testDebugUnitTest` and `:app:assembleDebug`.
- Uploads versioned (`FlashForge-v*-debug.apk`), stable-named (`FlashForge-latest-debug.apk`), and `SHA256SUMS.txt` assets to both GitHub Actions artifacts and GitHub Releases.

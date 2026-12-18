# REA for Android

Native Android app for REA. It runs a bundled REA engine and a Linux analysis workspace on the phone. Use it with your own OpenAI-compatible model key. No terminal, no web app, and no Play Store requirements.

## What is in the APK

- Native Kotlin UI with classic Android views and Material components. It does not use a WebView.
- Termux `proot` arm64 in `jniLibs`, with the PRoot loader staged as a native library so guest programs can run without root.
- A Debian 12 (bookworm) arm64 Linux workspace in `assets/rea-runtime.zip`. It includes:
  - OpenJDK 17 full JDK with `jdk.compiler`.
  - JADX headless MCP 0.8.0 and Apktool 3.0.3.
  - Node.js 24.24.0 for Linux arm64.
  - TShark 4.0.17, `capinfos`, `prlimit`, YARA 4.2.3, `sigrok-cli` 0.7.2.
  - `procps`, `binutils`, `file`, `zip`, `unzip`, and CA certificates.
- The built REA JavaScript runtime, production dependencies, and the Node bridge in `assets/rea-runtime.zip`.
- Your files copied into the app workspace, your provider settings, and the chat screen.

The app starts the bridge and REA MCP server inside PRoot with Linux Node. REA sees Linux paths and real analysis tools. Your app data folder is bound into the workspace at the same absolute path, so file paths stay valid on both sides.

## Android policy workaround

The app sets `targetSdk = 28` so Android keeps the legacy app-data execution policy. This lets PRoot run binaries stored in app data without root. The build is not Play Store compliant by design. It is a debug-signed test APK for `arm64-v8a` only.

## Build with GitHub Actions

1. Push this repository to GitHub.
2. Open **Actions** and select **Android arm64 APK**.
3. Click **Run workflow** on the branch you want to build.
4. Wait for the run to finish.
5. Download the `rea-android-arm64-debug` artifact. It contains `rea-android-arm64-debug.apk` and its SHA-256 file.

The workflow builds the REA runtime, downloads pinned Debian and Termux packages, builds the workspace rootfs, runs the bridge check and workspace tool checks, and builds the APK.

## Build locally

Requirements: Linux, Node.js 24, npm, JDK 17 or 21, Android SDK platform 35 and build-tools 35.0.0, Gradle 8.9, `patchelf`, `zstd`, `zip`, `tar`, `dpkg-deb`, and `apt-get`.

```bash
npm ci
npm run build:direct
node android/scripts/prepare-runtime.mjs
gradle -p android :app:assembleDebug
```

Generated files:

- `android/app/src/main/assets/rea-runtime.zip`: REA runtime plus Linux workspace rootfs.
- `android/app/src/main/jniLibs/arm64-v8a/`: PRoot binary, loader, and libraries.
- `android/app/build/outputs/apk/debug/app-debug.apk`.

Pinned versions and SHA-256 values are in `android/runtime.lock.json` and `android/workspace.lock.json`.

## Install and use

1. Install the APK on a 64-bit ARM Android phone (Android 8 or newer).
2. Open the app and enter your model provider, Base URL, model ID, and API key.
3. Wait for the first launch to unpack the runtime and Linux workspace. It needs about 2 GB of free space and can take a few minutes.
4. Add an APK, PCAP, firmware image, signal capture, or other file.
5. Ask a question. The model chooses REA tools such as JADX decompilation, Apktool resource decoding, packet analysis, YARA scans, or signal decoding.

## Workspace limits

- JADX and Apktool Java analysis run inside the Linux workspace on the phone. Large APKs can be slow and need free RAM.
- The Linux workspace runs without root. It cannot mount filesystems or use raw network capture devices. PCAP files in the workspace can still be analyzed.
- Firmware region inspection needs Binwalk 3.1.x and extraction needs Unblob 26.6.x. Those versions are not in Debian bookworm and are not bundled. Firmware signature and string tools still work, and tools report a missing prerequisite when needed.
- Ghidra, Hopper, IDA, JEB, Kuna, Frida, desktop browsers, and desktop build computers are not bundled.
- First launch writes the Linux workspace symlinks and file modes from `rootfs-symlinks.tsv`. A failed or cancelled unpack starts over on the next launch.

## Files

- `android/app`: native Android app and resources.
- `android/bridge`: Node bridge between the UI, REA MCP server, and model API.
- `android/scripts/prepare-runtime.mjs`: builds the PRoot libraries and runtime asset zip.
- `android/scripts/prepare-workspace.mjs`: builds the Debian arm64 workspace rootfs.
- `android/scripts/verify-bridge.mjs`: mock model check for the bridge.
- `android/runtime.lock.json`: pinned Termux PRoot packages and SHA-256 values.
- `android/workspace.lock.json`: pinned Debian base layer, packages, Node, JADX, and Apktool.
- `android/app/src/main/java/tools/rea/android/ReaEngine.kt`: starts PRoot and exchanges events with the bridge.
- `android/app/src/main/java/tools/rea/android/RuntimeInstaller.kt`: unpacks the runtime, restores workspace links, and sets modes.

## Legal

REA is MIT licensed. Bundled third-party licenses and Debian copyright notices are collected into `assets/licenses.txt` and shown in the app.

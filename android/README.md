# REA for Android

Native Android app for REA. It runs a bundled REA engine on the phone and lets you use it with your own OpenAI-compatible model key. No terminal, no web app, and no Play Store requirements.

## What is in the APK

- Native Kotlin UI with classic Android views and Material components. It does not use a WebView.
- Bundled ARM64 Node.js 24.24.0 from pinned Termux packages, plus the built REA JavaScript runtime and production dependencies in `assets/rea-runtime.zip`.
- A long-lived Node bridge (`bridge/bridge.mjs`) that talks to the REA MCP server and to your model provider.
- Your files copied into the app workspace, your provider settings, and the chat screen.

The build only targets `arm64-v8a`. It is a debug-signed test APK and is not a Play Store release.

## Build with GitHub Actions

1. Push this repository to GitHub.
2. Open **Actions** and select **Android arm64 APK**.
3. Click **Run workflow** on the branch you want to build.
4. Wait for the run to finish.
5. Download the `rea-android-arm64-debug` artifact. It contains `rea-android-arm64-debug.apk` and its SHA-256 file.

Pushing changes under `android/`, `src/`, `scripts/`, `package.json`, `package-lock.json`, or the workflow file to any branch also starts a build.

The workflow does these steps:

1. Installs dependencies and runs `npm run build:direct`.
2. Installs `patchelf`, `zstd`, Android platform 35, and build-tools 35.0.0.
3. Runs `node android/scripts/prepare-runtime.mjs`.
   - Downloads the pinned Termux packages from `runtime.lock.json` and checks their SHA-256 values.
   - Renames shared libraries for Android's `lib*.so` rule, patches ELF `NEEDED` and `SONAME` entries, sets `$ORIGIN` RPATH, and checks 16 KB load alignment.
   - Prunes x64-only optional native add-ons.
   - Packs the runtime into `android/app/src/main/assets/rea-runtime.zip` and generates `licenses.txt`.
4. Runs `node android/scripts/verify-bridge.mjs` against the real REA MCP server and a mock OpenAI-compatible server.
5. Builds with Gradle 8.9 and `:app:assembleDebug`.
6. Checks that the APK only has `lib/arm64-v8a/` native libraries, contains `libnode.so` and the runtime asset, then uploads the APK.

## Build locally

Requirements: Linux, Node.js 24, JDK 17 or newer, Android SDK platform 35 with build-tools 35.0.0, `patchelf`, and `zstd`.

```bash
npm ci
npm run build:direct
node android/scripts/prepare-runtime.mjs
node android/scripts/verify-bridge.mjs
gradle -p android :app:assembleDebug --no-daemon
```

The APK is written to `android/app/build/outputs/apk/debug/app-debug.apk`.

`prepare-runtime.mjs` uses `patchelf` from `PATH`. Set `PATCHELF=/path/to/patchelf` to use another copy. Generated files are ignored by Git.

## Install and set up

1. Copy the APK to an arm64 Android phone (Android 8.0 or newer).
2. Allow installing apps from the file manager or browser you use, then open the APK.
3. On first launch, the app unpacks the engine and shows the setup screen.
4. Pick a provider, or use **Custom** for any OpenAI-compatible endpoint:
   - OpenRouter, OpenAI, DeepSeek, Groq, xAI: enter your API key. Check the model ID and pick one that supports tool calling.
   - Ollama: change the Base URL to the LAN address of the computer that runs Ollama, for example `http://192.168.1.20:11434/v1`. The phone and computer must be on the same network.
5. Tap **Save and start**.

The API key is stored only in the app's private settings. The app has backup disabled. File analysis runs on the phone and files stay in the app workspace. Only model requests go to the provider you configure.

## Use

- Tap the paperclip, the **Add a file** suggestion, or **+ Add file** to add an APK, binary, archive, image, document, or other file. Files are copied into the private workspace.
- Type a question and tap send. The engine shows each tool step and its result, then streams the answer.
- Tap a file chip to fill the composer with a question about that file. Tap its close icon to remove it from the workspace.
- Use the **Settings** icon to change provider, model, or key. Use the new chat icon to clear the conversation. Workspace files stay.
- Tap stop to cancel a running turn.
- Tap **Open source licenses** on the setup or settings screen to read bundled license texts.

## Tool scope and limits

- The bridge starts REA with the `hot-cold` tool catalog profile and the tool families `artifact,managed,android,flutter,apktool,firmware,uefi,pcap,application,session,direct,enhanced`.
- The engine starts with a small hot tool set (`close_binary`, `binary_session`, `open_binary`, `get_evidence_bundle`, `discover_tools`, and occasionally `inspect_artifact`). The model calls `discover_tools` to load others from the 182-tool inventory in this scope.
- Tools that need desktop software, a JDK, ADB, Frida, a browser, Electron, a desktop build computer, or desktop screen capture are not available on the phone. The bridge also blocks desktop capture, process scenario, analysis settings, and desktop computer tools.
- The build is `arm64-v8a` only. It will not install on x86 or 32-bit ARM phones.
- The APK is debug signed for testing. Do not treat it as a production release.
- Reviewed tool results are shown in the chat, but very large results are shortened before they reach the model. Ask a narrower question if a result is cut off.
- Android may stop background work when the app leaves the foreground. Keep the app open during long analysis.

## Debugging a build

- If the engine does not start, the error screen shows the message and the last engine log lines. Tap **Retry** after fixing the cause.
- `node android/scripts/verify-bridge.mjs` checks the bridge, MCP startup, hot/cold tool discovery, a real `inspect_artifact` call, and streaming without a phone.
- Engine errors from the bridge use plain-language messages. Provider HTTP errors, missing keys, and model names are mapped to actions you can take.

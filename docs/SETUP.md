# Setup

## 1. Get the code into your Work folder

The project is meant to live at `Desktop/Work/7 Tools and Automations/Spillway`. Use the exact name of your
category-7 folder; the one below is a placeholder.

```bash
cd ~/Desktop/Work/"7 - Tools and Automations"
git clone https://github.com/Nikolas-Stepan/Task-auto-app.git Spillway
cd Spillway
```

## 2. Requirements

| Tool | Version | Notes |
|---|---|---|
| JDK | 17 or newer | Android Studio ships one. |
| Android SDK | Platform 36, Build-Tools 36 | Through Android Studio's SDK Manager. |
| Android NDK | r27 or newer | Only for the on-device models (`spillway.native`, on by default). |
| CMake | 3.22.1 | SDK Manager → SDK Tools → CMake. |
| git | any | The native build downloads llama.cpp `b13119` and whisper.cpp `v1.9.6`. |

Versions pinned in the build: Gradle 8.14.3 (wrapper), Android Gradle Plugin 8.13.0, Kotlin 2.2.20,
KSP 2.2.20-2.0.4, Compose BOM 2025.09.00, Room 2.7.2, WorkManager 2.10.1. minSdk 31, targetSdk 36.

Create `local.properties` (Android Studio does this for you):

```properties
sdk.dir=/path/to/Android/Sdk
```

## 3. Build

```bash
./gradlew :app:assembleDebug                      # with whisper.cpp + llama.cpp (arm64-v8a)
./gradlew :app:assembleDebug -Pspillway.native=false   # no native code; local models show "not supported by this build"
```

The APK is at `app/build/outputs/apk/debug/app-debug.apk`. The debug build installs as `app.spillway.debug`, next to
any release build.

Useful flags:

| Flag | Effect |
|---|---|
| `-Pspillway.native=false` | Skip the NDK build. |
| `-Pspillway.llamaDir=/path` / `-Pspillway.whisperDir=/path` | Use local checkouts instead of downloading. |
| `-Pspillway.armArch=armv8.2-a+dotprod+i8mm+fp16` | Opt into i8mm kernels. The Galaxy S24 FE's CPU supports i8mm. The default leaves it out so the APK also runs on older arm64 phones. |
| `-Pspillway.emulator=true` | Also build x86_64, for the emulator. |

Install it on the phone with USB debugging on:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## 4. First run on the phone

1. **Notifications**: allow them when asked. Without them, reminders can't be shown.
2. **Settings → Notifications and timing**: check the status rows.
   - *Exact alarms*: allow them for on-time reminders.
   - *Battery*: on Samsung, if reminders arrive late, open the battery settings and set Spillway to
     **Unrestricted**. Also make sure it isn't on the "Sleeping apps" or "Deep sleeping apps" list
     (Settings → Battery → Background usage limits).
3. **Settings → Models**:
   - Download **Whisper base** (142 MB) for speech.
   - Download **Qwen3 1.7B Q4_K_M** (about 1.1 GB) for task splitting.
   - Use Wi-Fi. Downloads resume if they're interrupted, and are verified against a checksum before use.
4. **Settings → AI providers** (optional): add a provider with your API key. Keys are encrypted with the Android
   Keystore. Then review **AI permissions**.
5. Add widgets from the home screen's widget picker: Spillway → Quick capture, Next task, Today.

## 5. Tests

```bash
./gradlew -PcoreOnly=true :core:test        # 72 tests; the 5 native ones are skipped unless configured (below)
```

### Native bridge tests on a Linux/macOS host

These build the same JNI sources for the host and run them through the Kotlin wrappers. A tiny random-weight model
is used, so they check plumbing, grammar enforcement, cancellation and errors. They say nothing about model
quality or phone speed.

```bash
git clone --depth 1 --branch b13119 https://github.com/ggml-org/llama.cpp deps/llama.cpp
git clone --depth 1 --branch v1.9.6 https://github.com/ggml-org/whisper.cpp deps/whisper.cpp
pip install numpy        # the gguf package is read from the llama.cpp checkout
mkdir -p build
python3 tools/make_test_gguf.py deps/llama.cpp build/tiny-qwen3.gguf

cmake -S app/src/main/cpp -B build/native -G Ninja -DCMAKE_BUILD_TYPE=Release \
      -DSPILLWAY_LLAMA_DIR=$PWD/deps/llama.cpp -DSPILLWAY_WHISPER_DIR=$PWD/deps/whisper.cpp
cmake --build build/native

./gradlew -PcoreOnly=true :core:test --tests '*NativeBridgeTest*' \
  -Pspillway.nativeDir=$PWD/build/native \
  -Pspillway.testGguf=$PWD/build/tiny-qwen3.gguf \
  -Pspillway.testWhisper=$PWD/deps/whisper.cpp/models/for-tests-ggml-tiny.bin \
  -Pspillway.testWav=$PWD/deps/whisper.cpp/samples/jfk.wav
```

The host CMake build needs a JDK for the JNI headers (`JAVA_HOME`).

## 6. Example configuration

[`config/spillway-config.example.json`](../config/spillway-config.example.json) shows the full settings structure
with no secrets. The app doesn't import it: everything is set from the Settings screens, and API keys are only
ever entered in the app. It's there as a reference for what can be configured.

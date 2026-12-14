# Build Spillway

The [main README](../README.md) has the signed APK and installation steps for Android users.

## Android

Install JDK 17 or 21 and Android Studio. In SDK Manager install Android SDK Platform 36, Build-Tools 36, NDK 28.2.13676358, and CMake 3.22.1. Set `ANDROID_HOME` and `JAVA_HOME` or use the corresponding Android Studio settings.

```sh
./gradlew :core:test :app:lintDebug
./gradlew :app:assembleDebug
```

On Windows use `gradlew.bat`. The output is `app/build/outputs/apk/debug/app-debug.apk` and the app ID is `app.spillway.debug`. Choose an ARM64 Android 12+ phone or add `-Pspillway.emulator=true` to include x86_64 for an emulator. When iterating on UI or parser behavior, `-Pspillway.native=false` skips the native inference build. Typing and the basic parser still work. In PowerShell, quote each argument such as `"-Pspillway.native=false"`.

The full native build fetches pinned source revisions. For local clones you can supply `-Pspillway.llamaDir=/path/to/llama.cpp` and `-Pspillway.whisperDir=/path/to/whisper.cpp`. If paths are too long for Ninja on Windows, set a short staging directory with `-Pspillway.cxxDir=...`. See the [native build file](../app/src/main/cpp/CMakeLists.txt) for pinned revisions.

See [release instructions](RELEASE.md) for signing, packaging, and verification.

## iPhone

On a Mac with Xcode 26, install XcodeGen and CMake. Run the following from the repository root.

```sh
brew install xcodegen cmake
bash ios/scripts/fetch-llama.sh ios-sim ios-device
cd ios
xcodegen generate
open Spillway.xcodeproj
```

Select the **Spillway** scheme and an available iPhone or iPad Simulator. The app deployment target is iOS and iPadOS 17.0. For a physical device select your Apple development team for the app, share extension, and widgets. Configure and provision the corresponding bundle identifiers and App Group. See [the store checklist](RELEASE.md) for distribution.

The shared Swift logic tests also run by themselves.

```sh
swift test --package-path ios/Packages/SpillwayCore
```

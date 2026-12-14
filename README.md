<p align="center">
  <img src="store/Play-icon.png" alt="Spillway icon" width="96">
</p>

<h1 align="center">Spillway</h1>

<p align="center">
  <b>Say or type everything on your mind at once. Spillway turns it into separate tasks, checklists and reminders you can check before you save them.</b><br>
  Local-first · works offline · optional on-device speech and AI models · no account
</p>

<p align="center">
  <a href="https://github.com/Nikolas-Stepan/spillway/releases/tag/v0.2.0"><img alt="Release" src="https://img.shields.io/github/v/release/Nikolas-Stepan/spillway?label=release&color=f0b429"></a>
  <a href="https://github.com/Nikolas-Stepan/spillway/actions/workflows/android-apk.yml"><img alt="Android build" src="https://github.com/Nikolas-Stepan/spillway/actions/workflows/android-apk.yml/badge.svg"></a>
  <a href="https://github.com/Nikolas-Stepan/spillway/actions/workflows/ios.yml"><img alt="iOS build" src="https://github.com/Nikolas-Stepan/spillway/actions/workflows/ios.yml/badge.svg"></a>
  <img alt="Android 12+" src="https://img.shields.io/badge/Android-12%2B%20ARM64-3ddc84?logo=android&logoColor=white">
  <img alt="iOS 17+" src="https://img.shields.io/badge/iOS-17%2B-000000?logo=apple&logoColor=white">
  <img alt="Kotlin" src="https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7f52ff?logo=kotlin&logoColor=white">
  <img alt="Swift" src="https://img.shields.io/badge/Swift-SwiftUI-f05138?logo=swift&logoColor=white">
  <img alt="On-device AI" src="https://img.shields.io/badge/AI-whisper.cpp%20%C2%B7%20llama.cpp-555">
  <img alt="Languages" src="https://img.shields.io/badge/UI-19%20languages-2b7489">
</p>

<p align="center">
  <a href="https://github.com/Nikolas-Stepan/spillway/releases/download/v0.2.0/Spillway-0.2.0.apk"><b>⬇ Download Spillway 0.2.0 for Android</b></a>
  &nbsp;·&nbsp; <a href="docs/SETUP.md#iphone">Build for iPhone</a>
  &nbsp;·&nbsp; <a href="PRIVACY.md">Privacy</a>
</p>

<p align="center">
  <img src="docs/media/spillway-demo.gif" alt="Spillway demo: type a list, review the slips, see them on the Desk, search" width="360">
</p>

---

## Why Spillway

Most to-do apps want one task at a time, with a title, a date and a list picked in advance. That's not how thoughts arrive. Spillway lets you write or dictate a whole stream in one go:

> *"Buy milk, eggs and bread at Lidl, call mum tomorrow at 6pm, set an alarm to pay the rent on Friday at 9am, ask Peter for the invoice, text Anna that I will be late."*

and turns it into five **slips**: a shopping checklist, a call with a deadline, a rent reminder, two messages. Every slip shows what **you said** and what Spillway only **suggested**, so nothing gets filed with a date you never gave it.

## Features

| | |
|---|---|
| 📝 **Capture** | Type a list or dictate it, edit the transcript, then split it into slips, or keep it as one note. |
| ✅ **Review before filing** | Each slip marks fields as *You said* or *Suggested*. Edit the title, notes, checklist, date and reminders before anything is saved. |
| 🗂 **Desk, Schedule, Archive** | Work in hand and what's coming up, a timeline view, and completed slips with the original capture receipts. |
| 🔎 **Search** | Tasks, notes and checklist items, including finished work. |
| ⏰ **Reminders** | One-time and recurring reminders, kept around your waking hours. Deadlines, recurrence and reminders are separate settings. |
| 🎙 **On-device speech** | The system speech recognizer, or a downloaded Whisper model (tiny / base / small) running locally through whisper.cpp. |
| 🧠 **On-device extraction** | An offline rule-based parser by default. Optionally a local Qwen3 model through llama.cpp, plus a bundled 0.5 MB decision model for category, urgency and reminder frequency. |
| 🔐 **Encrypted backups** | Export an encrypted backup and restore it with a recovery code. |
| 📤 **Dispatch (optional)** | Send one selected task to an AI provider with your own API key, after previewing exactly what will be shared. |
| 🌍 **19 UI languages** | English, Czech, Slovak, French, Spanish, German, Italian, Portuguese, Dutch, Polish, Swedish, Ukrainian, Russian, Turkish, Arabic, Hindi, Japanese, Korean and Chinese. |
| 📸 **Share to capture** | Share text or a screenshot into Spillway. On Android, on-device text recognition reads screenshots. |
| 📅 **Calendar-aware (optional)** | Reminders can move out of the way of calendar events. |
| 📱 **iPhone extras** | Home Screen widgets and a share extension. |

## Screenshots

<p align="center">
  <img src="store/screenshots/android/welcome.png" alt="Desk with Type a list and Dictate" width="180">
  <img src="store/screenshots/android/capture.png" alt="Writing a list" width="180">
  <img src="store/screenshots/android/review.png" alt="Reviewing slips before filing" width="180">
  <img src="store/screenshots/android/desk.png" alt="Desk with upcoming slips" width="180">
  <img src="store/screenshots/android/search.png" alt="Search across tasks and checklists" width="180">
</p>

<p align="center">
  <img src="store/screenshots/ios-large/welcome.png" alt="iPhone: welcome" width="160">
  <img src="store/screenshots/ios-large/review.png" alt="iPhone: review" width="160">
  <img src="store/screenshots/ios-large/desk.png" alt="iPhone: desk" width="160">
  <img src="store/screenshots/ios-large/schedule.png" alt="iPhone: schedule" width="160">
</p>

More screenshots, light/dark and large-font designs are in [store/](store/) and [docs/design/](docs/design/).

## Install on Android

1. On an **Android 12+ ARM64** phone, open the [download link](https://github.com/Nikolas-Stepan/spillway/releases/download/v0.2.0/Spillway-0.2.0.apk) and save **Spillway-0.2.0.apk**. A GitHub account is not needed. The APK is signed, and a SHA-256 checksum is on the [release page](https://github.com/Nikolas-Stepan/spillway/releases/tag/v0.2.0).
2. Open the file. If Android asks, allow installs from that app for now, go back and tap **Install**. You can switch the permission off afterwards.
3. Open Spillway, tap **Type a list** or the example, review the slips and file them. Allow notifications if you want reminders.

**Updating:** install the new APK over the old one. The older **apk-latest** debug build is a separate app with its own data. To move from it, export a backup in **Settings → Backups**, note the recovery code, restore it in the preview, and check your tasks before removing the old app.

If Android says the app is incompatible or blocks the install, check your OS version and whether your device or region allows APK installs ([Android developer verification](https://developer.android.com/developer-verification)).

## Try it in 30 seconds

1. Tap **Type a list** and paste: `Buy milk, call Sam tomorrow at 6pm, pay rent on Friday`
2. Tap **Make slips**. You get three slips, each showing what you said and what was suggested.
3. Edit anything, then **File 3 slips**. They appear on your **Desk**, and reminders are scheduled.

The basic parser works offline and handles English phrasing best. Check suggestions before relying on deadlines or alarms.

## How it works

```
 type / dictate ──► transcript ──► split into slips ──► extract fields ──► review ──► file
                    (system ASR      (rule parser or      (dates, amounts,    (you said vs.
                     or Whisper)      local Qwen3)          checklist,          suggested)
                                                            decision model)
```

- **One model at a time.** The capture pipeline loads a model, uses it and releases it before the next step. Whisper small and Qwen3 1.7B together would need ~2.3 GB of RAM, so running them in sequence keeps the peak at the larger of the two. Details: [docs/MODELS.md](docs/MODELS.md).
- **Shared core.** Parsing, reminders and decisions are in a Kotlin `core/` module with unit tests. The iPhone app (SwiftUI) mirrors it in `ios/Packages/SpillwayCore`.
- **Native inference.** whisper.cpp and llama.cpp are built through JNI on Android and linked natively on iOS. Model downloads are checked against pinned checksums.

## Project layout

```
app/        Android app (Kotlin, Jetpack Compose, Room)
core/       Shared logic: extraction, temporal parsing, reminders, decision model
design/     Design system and components
ios/        iPhone and iPad app (SwiftUI), widgets, share extension, tests
shared/     Translations (19 languages) and font/engine licences
store/      Play Store and App Store listing copy, icons and screenshots
docs/       Setup, models, reminders, release checklist, design references
tools/      i18n, release and native-alignment scripts
testing/    Tester brief and test runner
```

## Build from source

**Android** (JDK 17+):

```bash
./gradlew :core:test :app:lintDebug
./gradlew :app:assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
```

Add `-Pspillway.emulator=true` to include x86_64 for an emulator, or `-Pspillway.native=false` to skip the native inference build while working on UI or the parser.

**iPhone** (macOS, Xcode 26):

```bash
brew install xcodegen cmake
cd ios && xcodegen generate
```

The full guide is in [docs/SETUP.md](docs/SETUP.md).

## Status

| Platform | Distribution | Requirements |
|---|---|---|
| Android | Signed 0.2.0 preview on GitHub | Android 12+, ARM64 |
| iPhone / iPad | Source and GitHub Actions builds | iOS / iPadOS 17 |
| Google Play / App Store | Submission in preparation | n/a |

See [docs/STATUS.md](docs/STATUS.md), [docs/RELEASE.md](docs/RELEASE.md) and [release notes](docs/releases/0.2.0.md).

## Privacy

Spillway is local-first. Tasks, transcripts and backups are stored on your device, and Spillway has no account service or first-party servers. Network access is used for model downloads you start yourself and for Dispatch. Dispatch is optional and sends the task you preview to a provider you configure. On Android, reading text from a shared screenshot uses Google ML Kit on the phone, and ML Kit may send Google device and diagnostic data. Full policy: [PRIVACY.md](PRIVACY.md).

## Help and feedback

- [Report an issue](https://github.com/Nikolas-Stepan/spillway/issues/new). Please leave transcripts, API keys and recovery codes out of public issues. Include the app version, device, OS version and steps to reproduce.
- [Reminders not firing?](docs/REMINDERS.md)

## Author

Built by **[Nikolas Stepan](https://github.com/Nikolas-Stepan)**. More open-source tools: [Plumbnote](https://github.com/plumbnote).

<img src="store/Play-icon.png" alt="Spillway icon" width="72" align="right">

# Spillway

Spillway turns a quick note or a spoken list into tasks you can check, organize, and remember. Start by typing. Dictation and optional on-device models are available when you need them.

**[Download Spillway 0.2.0 for Android](https://github.com/Nikolas-Stepan/Task-auto-app/releases/download/v0.2.0/Spillway-0.2.0.apk)** · [Release notes and checksum](https://github.com/Nikolas-Stepan/Task-auto-app/releases/tag/v0.2.0)

This preview supports Android 12 and newer on 64-bit ARM phones. The iPhone app is available to build from source on a Mac. [iPhone setup](docs/SETUP.md#iphone)

## Install on Android

1. Open the download link on your phone and save **Spillway-0.2.0.apk**. A GitHub account is optional.
2. Open the downloaded file. If Android asks, temporarily allow installs from the app that opened it, then return to the installer and tap **Install**. You can turn that permission back off after installation.
3. Open Spillway and choose **Type a list** or tap the example. Review the slips, then file them. Allow notifications when you want reminders.

For updates, install the new APK over the existing installation. The older **apk-latest** debug build appears as a separate app. If you have data there, use **Settings → Backups** in the debug build to export a backup and write down its recovery code. Restore the file from Settings in the preview and verify your tasks before removing the old app. Each version has its own settings, models, and AI connections. Keep the recovery code from the installation that created the backup.

If Android reports that the app is incompatible or blocks the install, check your OS version and whether your device or region permits APK installs. [Android developer verification](https://developer.android.com/developer-verification)

## Use it

- **Capture** a list, edit the transcript, or choose **Keep as one** to file a longer note as a single slip on Android. Try “Buy milk, call Sam tomorrow at 6pm, pay rent on Friday.”
- **Review** matches what you said against suggestions. Edit the title, notes, checklist, date, and reminders before filing. The basic parser works offline and handles English task phrasing best.
- **Desk** shows work in hand and upcoming slips. **Schedule** shows what’s next. **Search** finds tasks, notes, and checklist items, including completed work.
- **Archive** keeps completed slips and capture receipts. **Settings → Backups** lets you save an encrypted copy and restore it using your recovery code.
- **Dictation** can use a supported on-device speech recognizer or a downloaded Whisper model. If the device has no speech engine, typing still works. Review suggestions before relying on deadlines or alarms.
- **Dispatch** is optional. Configure a provider with your own API key if you want to share a selected task with that service. The provider may charge for use.

A deadline, a recurring task, and a reminder are separate. Android may delay or suppress alerts based on system settings, quiet hours, or battery restrictions. [Troubleshooting reminders](docs/REMINDERS.md)

## Preview

<img src="store/screenshots/android/welcome.png" alt="Spillway Desk with typing and dictation options" width="220"> <img src="store/screenshots/android/review.png" alt="Reviewing a checklist and a task with a deadline" width="220">

[More screenshots and store materials](store/)

## Build or get help

- [Build Android and iPhone](docs/SETUP.md)
- [Privacy and data handling](PRIVACY.md)
- [Release and store checklist](docs/RELEASE.md)
- [Report an issue](https://github.com/Nikolas-Stepan/Task-auto-app/issues/new)

Please omit transcripts, API keys, and recovery codes from public issues. Include your app version, device and OS version, and a few steps that reproduce the problem.

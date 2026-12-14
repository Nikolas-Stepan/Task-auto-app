# Platform status

The [README](../README.md) tracks the public download and day-to-day usage. [GitHub Actions](https://github.com/Nikolas-Stepan/Task-auto-app/actions) lists checks against individual commits.

| Platform | Distribution | Requirements |
| --- | --- | --- |
| Android | Signed 0.2.0 GitHub preview | Android 12+, ARM64 |
| iPhone and iPad | Source and GitHub Actions builds | iOS and iPadOS 17 deployment target. Xcode 26 for building. |
| Google Play and the App Store | Submission preparation | Store accounts, signing, review, and listing details |

The project is local-first. Speech support depends on the device or a downloaded model. The basic offline parser works best with English task phrasing. Background reminders depend on the OS and can be affected by notification settings, battery policy, and focus modes. Optional model downloads and dispatch jobs require a connection.

See the [build guide](SETUP.md) and [release checklist](RELEASE.md).

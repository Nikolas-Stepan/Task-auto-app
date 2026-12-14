# Spillway privacy policy

Effective for Spillway 0.2.0

## Data on your device

Spillway stores the tasks, notes, reminders, transcripts, preferences, and AI job history you create on your device. Spillway has no account service or first-party servers. Typing, basic task parsing, search, and task management work offline.

Recording requires microphone permission. Spillway processes voice with an on-device recognizer or a Whisper model and stores the transcript. The recording is used for transcription and is discarded by Spillway. Device speech support and availability depend on Android or iOS. Spillway checks for on-device recognition before offering the system recognizer.

If you share a screenshot on Android, the bundled Google ML Kit text recognizer processes it on your phone. ML Kit can send Google app and device information, installation identifiers, and SDK performance and diagnostic data. Shared text goes into capture for your review. [Google ML Kit data disclosure](https://developers.google.com/ml-kit/android-data-disclosure)

Downloaded speech and language models come from the hosts shown in the app. Those hosts receive normal request information such as your IP address. Model downloads contain model files only.

## Optional services

When you choose to forward a task, Spillway shows the initial task details and the selected AI provider. That provider receives the details along with your follow-up answers and relevant tool results. The service applies its own privacy and retention policy and may bill your account. Your API key authenticates to the configured endpoint and is stored in protected device storage. Web research can also send queries to your chosen search provider and open web pages from your device.

Calendar access is optional. It can be used locally to postpone reminders during events. When you allow calendar tools in AI permissions, AI jobs may receive calendar information and propose or perform actions according to those settings. Spillway does not read your contacts. Message and purchase handoffs open other apps or sites, where you can review and complete the action.

## Backups and removal

A Spillway backup is a separate encrypted file holding task data and capture history. It requires the recovery code shown in Settings. Copy it to storage you control for recovery on another device. This also means the copy is subject to that storage provider’s policies. Backups exclude provider keys, model downloads, and AI job history. Removing Spillway or clearing its storage removes app data from the device. Delete exported backup files and copies separately. On iOS, Keychain entries may persist after uninstall. Remove configured keys in Settings before uninstalling if you want to delete those credentials.

Manage microphone, notification, and calendar permissions in system settings. You can remove a provider key in Spillway and use the provider’s tools to manage data already sent to it.

## Contact

For privacy questions, use the repository’s issue tracker and leave any personal information out of your post. [Spillway support](https://github.com/Nikolas-Stepan/Task-auto-app/issues)

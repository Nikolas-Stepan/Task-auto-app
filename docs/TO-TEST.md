# Device test checklist

Use the signed APK on a spare Android 12+ ARM64 phone and a signed build on a physical iPhone before submitting. Test without granting optional permissions first, then grant what each feature needs. Use sample data and test provider accounts.

## Capture and review

- Type or paste “buy milk, eggs and bread at Lidl, call mum tomorrow at 6pm, set an alarm to pay the rent on Friday at 9am, ask Peter for the invoice, text Anna that I will be late.” Expect all words and five slips, including a three-item shopping list.
- Edit the last checklist item and add one. Close and reopen the saved task. Complete the list, tap Undo, and verify the last item is unchecked.
- On Android, keep a multi-line note as one slip. Share text while editing and cancel the replacement prompt. The existing note should still be there.
- Deny microphone access and keep using typed capture. Try on-device speech with a short recording, a cancellation, and a model download interrupted by an offline connection.
- Check dark mode, the largest text size and TalkBack or VoiceOver. File the review with the keyboard open. On iPhone, try scrolling slip details after Later and Undo at the largest text size.

## Schedule and restore

- Test a short reminder, a one-time override, a recurring task, and a quiet-hours boundary. Test delivery after backgrounding, reboot, and time-zone change. Check lock-screen and notification actions.
- Export a backup and write down the recovery code. Restore into a clean test install. Try an incorrect code first and verify it changes nothing. Verify the recovered tasks and archive, then install an update over the same package and check that data stays present.
- Try each widget, the share sheet, and quick capture from a shortcut. Confirm recording starts with explicit interaction and that Stop and Cancel remain visible.
- Exercise the Android build on an actual 16 KB environment. Inspect notification behavior on at least one device with manufacturer-specific background restrictions.

## Optional AI tools

- Review the data preview before forwarding. Confirm the selected task is the only one in the preview when it came from a multi-task capture.
- Try canceling the job and using an invalid key. Confirm the task returns to ordinary use and the app keeps the configured provider.
- Verify message handoff with a test address and inspect the draft on screen. Confirm calendar access is optional and respects the selected AI permissions.

Record the build, device, OS, steps, and result. Keep recovery codes, API keys and private data out of reports.

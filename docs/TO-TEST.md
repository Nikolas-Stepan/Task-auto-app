# Still to test on a real device

Things the automated testers could not settle. Each needs a person with a real phone.

## Android: typed text arrives garbled in "Dictate by typing"

- **Seen by:** malik, grace, felipe, olga, mehmet (test rounds 1–3, December 2026), all on emulators,
  all typing through the testers' `scripts/android/type.py` (adb input).
- **Symptom:** characters dropped or reordered ("eggsand", "alar", "tomorro"), text cut off after
  about 80 characters, clearing the field is slow. Result: 3–4 slips instead of 5.
- **What was tried:** the capture field now keeps its own copy of the text instead of reading it
  back from the view model's flow (`TranscriptEditor` in `CaptureScreen.kt`). Round 3 showed no change.
- **Possible causes still open:**
  1. The test tool: `adb shell input text` is known to drop characters on slow emulators.
  2. The field: recomposition while typing (the timer/waveform above it) fighting the keyboard.
  3. The emulator keyboard's autocorrect rewriting words mid-stream.
- **How to check:** on a real phone, open Capture › Type instead and type or paste
  "buy milk, eggs and bread at Lidl, call mum tomorrow at 6pm, set an alarm to pay the rent on
  Friday at 9am, ask Peter for the invoice, text Anna that I will be late". Expect the exact text
  and five slips. Repeat with a fast hardware keyboard and with paste.
- **If it reproduces:** cause 2 – move the field to `TextFieldValue`/`rememberTextFieldState`.
  If it does not: cause 1 or 3 – slow the testers' typing tool down instead.

## iPhone: slip detail froze once

- **Seen by:** sven (round 2), at the largest text size, after Later → Undo opened a slip.
- **Symptom:** screen did not scroll, Back did nothing until relaunch. Not seen in round 3.
- **How to check:** largest accessibility text size, Desk › Later on a slip, open the slip, scroll.

## iPhone: `TypeToSiriWidgetExtension` crash reports

- Reported by several testers. It is part of iOS, not Spillway; confirm it also appears on a
  simulator with Spillway not installed.

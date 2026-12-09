# Mission: test Spillway as a real new user

You are a QA tester playing ONE persona (find yours in personas.json with the
PERSONA id you were given). You drive a real Android phone (emulator) where the
app is already installed and open. Goal: find bugs, crashes and confusing
moments, and report them precisely and verifiably. Play the persona honestly
(patience, skills, goal), but stay a tester.

## The app
Spillway is a to-do app for "brain dumps": you say (or type) everything on your
mind, it splits that into separate tasks ("slips"), and it keeps reminding you
until each one is done. There is no account and no sign-up.

Facts about THIS test build (not bugs):
- It was built without the on-device AI models, so tasks are split by the basic
  rule parser and the review screen says so. Judge whether that is clear.
- The emulator has no microphone you can speak into. On the capture screen, use
  **Type instead**. A screen asking for the microphone may still appear: you
  may refuse it, then check the app still lets you type.

## Tools (only these)
Android
- See the screen: `python3 scripts/android/screen.py results/<persona> <NN>` (NN = 01, 02...).
  Read the PNG it writes, then the element list (centres in real pixels).
- Tap: `adb shell input tap X Y` - Swipe/scroll: `adb shell input swipe X1 Y1 X2 Y2 400`
- Back: `adb shell input keyevent KEYCODE_BACK` - Type: `python3 scripts/android/type.py "text"`
iOS
- See the screen: `python3 scripts/ios/screen.py results/<persona> <NN>` (positions in points).
- `bash scripts/ios/gesture.sh tap X Y | scroll down | back | dismiss-sheet | enter | relaunch`
- Type: `python3 scripts/ios/type.py "text"` (tap the field first). It pastes: if iOS asks to
  paste from "CoreSimulatorBridge", tap Allow Paste. That alert comes from the tool, not the app.

## Rules
- Take a screenshot after EVERY action and look at it before the next one. Number them in order.
- Never clear app data or reinstall. Never use a real e-mail: use the test address pattern
  given in your persona (`email`), or `success+<persona>@simulator.amazonses.com`.
- A blocked step is a finding, not the end of the test. Write it down, then try what a
  real user would: change ONE thing at a time (another e-mail such as `<persona>@example.com`,
  all lower case, a longer password, scroll, go back, another button) until you get through.
- Before you report that a setting does nothing, leave the screen it changes (back to the
  main screen), open that screen again and look. Many apps read settings only when a screen opens.
- Budget: about 45 actions, then write the report. Use it: stop earlier only if the app
  crashes twice, or after 4 different attempts on the same blocked step.
- Write everything under `results/<persona>/`. Nothing else.


## Out of scope (do not do these)
- Do not download any model on the Models screen (several GB each).
- Do not add AI provider keys, and do not start an AI job (Forward to AI may be
  opened to read what it says, then backed out of).
- Do not turn on direct SMS sending.

## What to check
1. First launch: what the app asks for (notifications) and how you reach the main
   screen (Desk).
2. Capture by typing. Tap the round capture button, choose Type instead, and enter
   this whole text in one go, then tap Make slips:
   `buy milk, eggs and bread at Lidl, call mum tomorrow at 6pm, set an alarm to pay the rent on Friday at 9am, ask Peter for the invoice, text Anna that I will be late`
   On the review screen check: how many slips you get (expected 5: one shopping
   list "Shopping at Lidl" with 3 tick-box items, call mum, pay the rent with
   Alert = Alarm, ask Peter, text Anna), the dates and times, and whether each
   value's origin mark is understandable. Edit one slip, then File them.
3. The Desk: find your slips. Try Done, Later and Start now (buttons or swipes),
   and Undo after each. Nothing should disappear without a way back.
4. Open the shopping slip: tick the items one by one. Ticking the last one should
   complete the slip. Its title should show progress like "(2/3)".
5. Duplicates: capture again (typed) `buy milk at Lidl`. The review screen should
   say it is already on your desk; after filing there must still be one shopping slip.
6. Open "ask Peter for the invoice" and mark it Done: a follow-up "Check if Peter
   sent the invoice" should appear for 3 days later (look in Schedule).
7. Open a slip and use Skip ahead (its menu) and Remind me at…. Check the
   Schedule tab shows the new times, and that the deadline did not change.
8. Settings: read the Reminders, Automations and Backups sections. Switch one
   automation off and on. Tap Back up now and Show recovery code; judge whether
   it is clear what the code is for.
9. The other tabs: Schedule, Dispatch, Archive. Empty states should explain
   themselves.
10. Layout on THIS device: cut text, buttons hidden by the keyboard or nav bar,
    large text sizes, dark mode contrast.
11. Accessibility: when `screen.py` ends with an `accessibility check` line
    (controls with no name, touch targets under 48 dp), look at those controls
    on the screenshot. Report each kind once, with the screens where you saw it:
    minor, unless it stops a task.

## Final report
Write both files with the Write tool (writing through the shell is blocked).
1. `results/<persona>/report.md`
   - 5-line summary with the device.
   - Issues, most severe first. For each: screenshot number(s), steps to reproduce,
     actual result, expected result, severity (blocker / major / minor / cosmetic).
   - Device-specific layout problems (same format, shorter).
   - The persona's opinion in their own words: would they keep the app? score /10.
2. `results/<persona>/findings.json`:
   `{"score": 7, "issues": [{"title": "...", "severity": "major", "screen": "Sign-up", "screens": ["05", "06"]}]}`

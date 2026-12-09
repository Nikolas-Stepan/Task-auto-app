# Status report

Last updated: 9 December 2026. This report separates what has been **built and run** from what is **written but
unverified**.

## Built and tested

| Part | Evidence |
|---|---|
| `:core` (pure Kotlin/JVM) | Compiles. **73 tests: 68 run and pass; the 5 native tests skip** unless host libraries are given. `./gradlew -PcoreOnly=true :core:test` |
| Relay design system (`:design` sources) | Compiled and **rendered on the desktop** through `:design-preview` (Compose Desktop 1.8.2): 15 sheets in light, dark, 2× font scale and high contrast, in [docs/design/](design/). **7 contrast and palette tests pass.** The Android build of `:design` itself has not been compiled (same Google Maven block as the app). See [DESIGN.md](DESIGN.md). |
| Native JNI bridge (`app/src/main/cpp`) | Built **for the host** (Linux x86-64) against llama.cpp b13119 and whisper.cpp v1.9.6. **All 5 native tests pass** through the real Kotlin wrappers: grammar-forced output, grounded-or-rejected extraction, cancellation with the model staying usable, explicit errors, and whisper transcribing `jfk.wav` (with a random-weight test model). |

What the tests cover, by area:

- **Extraction**: splitting a five-task brain dump; no invented deadlines; gift-card amount kept with the merchant
  asked for; people only from the transcript; "every Friday" vs "next Friday" (the latter asks); times, relative
  dates and filler words; LLM output with hallucinated deadlines, people or merchants dropped; unreadable LLM
  output falls back to the labelled parser.
- **Reminders**: snoozing keeps the deadline; snoozing into quiet hours; skip-ahead presets; skipping past the
  deadline; recurring completion creates only the next occurrence; no duplicate dates; missed occurrences roll
  forward to a single occurrence; keep-until-done; timed and future-dated first reminders; DST spring and fall
  (Central Europe); waking hours across midnight; a zone change (to Tokyo) realigns reminders; a late alarm gives
  one reminder, not a flood; in-progress and AI pauses; undo with a newer version; the override is one-shot;
  notification caps and rate limits.
- **Model downloads**: HF LFS SHA-256 verification; resume with Range; a server ignoring Range; a checksum
  mismatch deletes the file; insufficient storage; refusing unverifiable files; cancel keeps the partial file;
  delete.
- **AI jobs**: approval with the exact text and a single send; decline; the model can't grant itself permission;
  a changed message needs a new approval; allow-list; duplicate tool calls; process death after the write-ahead
  record, then reconciliation; unknown results ask the user; purchase hand-off and confirmation; "did not happen"
  isn't re-triggered; order limits; evidence-required completion; research plan; retryable errors resume;
  refusals and stalls; cancel; ask_user; secrets in the brief never reach the provider; a missing provider has
  no fallback; idempotency-key canonicalisation; redaction of keys, tokens, cards and redemption codes.
- **Provider adapters** (MockWebServer): the Anthropic SDK request and response, tool-use round trip, refusal
  fallback header and error mapping; the OpenAI Responses and xAI / compatible chat wire formats (tool calls,
  stateless replay, native search on or off).
- **Decision classifier**: 23/24 held-out (one miss); preset rules; clarification; asserts it isn't an LLM.

## Written but not compiled: the Android app (`:app`)

**The Android module has never been compiled.** It needs the Android Gradle Plugin and AndroidX from Google's
Maven repository (`dl.google.com`), and the build environment's network policy blocks that host. A request to
widen the environment's network access was declined, so the app couldn't be built.

What was done instead:
- The app sources were run through the Kotlin 2.2.20 compiler and the Compose compiler plugin, with the JVM
  libraries that were available: core, coroutines, serialization, OkHttp, the compiled Relay design classes, and
  the desktop builds of Compose UI, Foundation and Material3. There were **no syntax errors**. After the Relay
  redesign, every remaining error in the screens was a missing Android or AndroidX symbol (`android.*`, Navigation,
  Lifecycle, Room, Activity) or a knock-on effect of one. Compose and Relay calls resolved. That rules out syntax mistakes and misuse of the core API in many
  places, but it is **not** a substitute for a real build.
- APIs were written against the pinned library versions, but expect some compile fixes on the first real build
  (most likely Compose or Material3 signature details).

Consequently, **there is no APK**, and none of these have been tried on a device:
- UI behaviour, gestures, accessibility actions, themes. The Relay screens have been rendered only through the
  desktop gallery, not on Android;
- widget and notification styling: custom fonts in RemoteViews and the tear-line drawable are unverified on
  One UI;
- notification delivery, timing on a Galaxy S24 FE, Samsung battery behaviour;
- widgets; Room migrations (schema v1 only);
- the calendar, contacts and SMS tools;
- real model downloads; Whisper or Qwen speed and quality on the phone; peak RAM.

### Automations added later (not yet tried on a device)

The 15 automations listed in the README (escalation, spoken alert cues, briefing, evening sweep, weekly review,
stuck prompt, duplicate merge, shopping lists, repeat offers, follow-ups, calendar hold, message drafts, share
target, Quick Settings tile / side key / shortcut, encrypted backup). The decision logic lives in core
(`core/automation`, `ReminderSettings.alertFor`, `NotificationPlanner`, `ReminderEngine.holdUntil` /
`carryToTomorrow`) and is unit-tested (`AutomationsTest`, `MergingTest`, `MessageDrafterTest`, `ReminderEngineTest`).
The Android side passed the same static compile check as the rest of the app but has not been built since:

- **ML Kit text recognition** (`com.google.mlkit:text-recognition:16.0.1`) is a new dependency for screenshot
  sharing. The model is bundled (no download, images never uploaded), but Google's ML Kit libraries may send
  anonymous usage metrics; the recognised text and images are not sent.
- The Quick Settings tile, side-key entry and lock-screen dictation start the microphone service through a
  transparent activity; whether One UI allows that from the lock screen without unlocking needs checking.
- Backups are written through MediaStore; after a reinstall, old backups are no longer "owned" by the app, so
  automatic pruning won't remove them (restoring through the file picker still works).

## Not done or blocked

| Item | Status |
|---|---|
| **Laya decision model** | Blocked: the documentation and model hosts were unreachable, and there's no verified Android runtime path. The labelled linear classifier ships instead. See [MODELS.md](MODELS.md). |
| **Debug APK** | Blocked: Google Maven is unreachable from the build environment. Build it locally with [SETUP.md](SETUP.md). |
| **Model files** | Not downloaded or measured here. The app downloads them on the phone. |
| **Subscription sign-in** (ChatGPT, SuperGrok) | Not implemented; see [AGENT.md](AGENT.md). Claude subscriptions can't be used by third-party apps. |
| **Folder on your Desktop** | The cloud build environment can't see your computer. Clone the repository into `Desktop/Work/7 …/Spillway` (see SETUP step 1). |
| **Licence for Spillway's own code** | Not chosen. |

## Suggested next steps

1. On your computer, run `./gradlew :app:assembleDebug` and fix whatever the first real compile reports.
   Then check the Relay screens against `docs/design/*.png` with TalkBack, at the largest font size, and with
   animations off.
2. Install on the S24 FE. Download Whisper base and Qwen3 1.7B Q4_K_M. Record a few real brain dumps and check
   the extraction quality.
3. Measure transcription and extraction time and peak RAM (Android Studio profiler), and replace the estimates in
   MODELS.md with the measured numbers.
4. Leave a few reminders overnight with exact alarms on and off, and with battery set to Optimised and to
   Unrestricted, to see real delivery delays.
5. If you want Laya: get the model repository, check for an ONNX export, and implement `DecisionModel` with ONNX
   Runtime Android.

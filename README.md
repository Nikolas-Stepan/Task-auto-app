# Spillway

*Let it all out. Spillway catches it.*

Spillway is an Android app for spoken brain dumps. You talk; it splits what you said into separate tasks, lets
you check each one, and then reminds you about them persistently but calmly until they're done. You can also
hand a task to an AI that works on it with your own API key, under rules you set.

Speech recognition, task splitting and reminder suggestions run **on the phone**. Nothing leaves the device
unless you hand a task to an AI provider you configured.

> **Status: written but not yet built into an APK.** See [docs/STATUS.md](docs/STATUS.md) for exactly what has
> been compiled and tested and what hasn't. In short: the pure-Kotlin core and the native inference bridge are
> built and tested. The Android module is complete source, but it could not be compiled in the environment it
> was written in.

**Design: Relay.** The interface is modelled on a mid-century postal dispatch office: spoken thoughts arrive as
*incoming dispatches*, tasks are *dispatch slips*, reminders are *redelivery notices*, and AI work is *forwarded*
and tracked step by step until a *confirmation receipt* comes back. Navigation has four destinations: Desk,
Schedule, Dispatch and Archive. See [docs/DESIGN.md](docs/DESIGN.md) and the rendered sheets in
[docs/design/](docs/design/).

## What it does

**Capture**
- One big button in the app, or the capture widget (records and files without opening the app). Start, stop or cancel recording.
- Whisper (whisper.cpp) transcribes on the device. Without a Whisper model, Android's on-device recogniser can be
  used (labelled), or you can just type.
- You can edit the transcript. The original is kept with the tasks.
- Qwen3 1.7B (llama.cpp) splits the dump into tasks with grammar-constrained JSON. Every value must be backed by your
  words, or it is dropped. Without the model, a rule-based parser is used, and the screen says so.
- A separate small decision model suggests category, urgency and reminder frequency. This build ships a built-in
  linear classifier as the labelled fallback for Laya. See [docs/MODELS.md](docs/MODELS.md).
- Review cards show where each value came from: **you said**, **suggested**, **default** or **you set**. Gaps
  stay empty, and ambiguities become questions.

**Tasks**
- **Desk** (redelivered, in hand, today) · **Schedule** (upcoming, deferred, standing orders) · **Dispatch** (AI
  jobs) · **Archive** (filed slips, receipts, transcripts). The capture key is in the middle of the bar.
- Swipe right means **Start now**: the slip moves to in hand. Swipe left means **Later**: the slip is stamped
  with its redelivery time and moves back into the queue. Done stamps the slip before it is filed. Every gesture
  also has a button, an accessibility action and Undo.
- **Skip ahead** uses presets you can change: by default, short intervals go to tomorrow morning, daily ones to
  3 days later and weekly ones to 1 week later.
- Each card shows the next reminder, the deadline, the Later and Skip-ahead counts (kept separately), time since
  the first reminder, the recurrence and who it's assigned to. The task screen shows the combined history.

**Reminders** ([docs/REMINDERS.md](docs/REMINDERS.md))
- The deadline, the reminder frequency, the recurrence and a one-off "remind me at…" override are four separate
  things. Postponing never moves the deadline.
- Each occurrence of a recurring task is independent. Missed ones never pile up into a backlog.
- Reminders respect quiet hours, time zones and DST, survive reboots and process death, and are honest about
  Android's timing limits.
- Notifications are grouped, with four actions: Done / Later / Skip ahead / Start now, and the slip's reference
  number. Tapping one opens the slip.

**Widgets** (all work without opening the app; all are buttons, no fake swipes):
- **Capture**: tap the key, speak your list, tap again. It is transcribed and split on the phone and the slips
  are filed straight onto the desk (marked "filed from the widget without review"); the widget lists what was
  filed, with **Undo**. Needs the microphone permission granted once in the app; until then the key opens the app.
- **Next slip**: Done / Later / Skip / Start, and › to page through everything waiting.
- **Desk**: today's slips, each with a tick box (Done) and a clock (Later); tapping a slip opens it.

**Automations** (each can be switched off in Settings → Automations; none adds buttons to the main screens)
- **Louder near the deadline**: a timed task becomes a pop-up 3 hours before it is due and an alarm in the last
  hour. Saying "set an alarm to…" or "urgent" while dictating sets the alert style for that task.
- **Morning briefing** when your waking hours start, an **evening sweep** that moves today's unfinished reminders
  to tomorrow morning (deadlines stay put), and a **weekly review** on Sunday evening.
- **Stuck tasks**: after a slip has been pushed back 5 times, the notice asks once: split it, drop it or hand it to
  the AI.
- **No duplicates**: saying something that's already on your desk adds to that slip instead of making a second
  one. The review screen shows it beforehand.
- **Shopping lists**: "buy milk, eggs and bread" becomes one *Shopping* slip with tick boxes (one per shop when
  you name the shop). Ticking the last item completes it.
- **Repeats**: add the same thing a few weeks running and Spillway offers to make it repeat.
- **Waiting on someone**: completing "ask Peter for the invoice" creates "Check if Peter sent the invoice" three
  days later. Undo removes it too.
- **Calendar-aware**: ordinary reminders wait until a meeting in your phone's calendar ends. Alarms still ring.
- **Message drafts**: for "text Anna that…" / "email the landlord about…", the on-device model writes a draft in
  the background. It is never sent for you and never written by a paid service; you open it in your own
  Messages or Email app.
- **Share to Spillway** from any app: text, links and screenshots (read on the phone by ML Kit's bundled text
  recogniser). The words open in the capture screen for a look before anything is filed.
- **Dictate from anywhere**: a Quick Settings tile, a long-press "Dictate" shortcut on the app icon, and a
  *Spillway Dictate* launcher entry you can put on Samsung's side key (Settings → Advanced features → Side
  button → Double press → Open app). All work from the lock screen and file the same way as the capture widget.
- **Encrypted daily backup** to *Download/Spillway Backups* (AES-256-GCM, newest 7 kept). The key comes from a
  recovery code shown in Settings → Backups; write it down. Restore from the same screen.

**AI jobs** ([docs/AGENT.md](docs/AGENT.md))
- Anthropic (Claude), OpenAI, xAI or any OpenAI-compatible endpoint, with **your API key** stored in the Android
  Keystore.
- Every delegation shows the provider and how it's billed. There is never a silent fallback to another provider.
- Before the first use of each provider, a notice explains exactly what leaves the phone.
- Tools: web search and fetch, calendar (read, and create with verification), contacts, message drafts and
  hand-off, optional SMS, and order preparation with checkout handed to you.
- Per-connection rules decide what may happen without asking. Anything else shows an approval card with the exact
  details. Model output can never grant permissions.
- Jobs are durable: Queued → Working → Needs input / Completed / Failed / Cancelled. A write-ahead ledger plus
  idempotency keys mean a crash can't send a message twice. A job completes only with verified evidence.
- **No backend.** The phone talks to the provider directly.

## Repository layout

```
core/      Pure Kotlin/JVM: domain model, reminder engine, extraction, decision model, model
           downloader, agent runner, providers, policy. 73 unit tests.
design/    Relay design system: tokens, fonts, icons and Compose components (no app logic).
design-preview/  JVM-only renderer and contrast tests for the design system (built with -PdesignPreview=true).
app/       Android app: Compose UI, Room, alarms, notifications, widgets, model manager, platform tools.
app/src/main/cpp/  JNI bridges for whisper.cpp and llama.cpp (built with the NDK via CMake).
tools/     make_test_gguf.py – builds a tiny random-weight Qwen3 GGUF for native tests;
           androidx-collection/ – builds androidx.collection from source for the desktop preview.
docs/      Setup, reminder semantics, models, AI agent and security, status.
config/    spillway-config.example.json – the settings structure, with no secrets.
```

## Quick start

See [docs/SETUP.md](docs/SETUP.md). The short version, with Android Studio or the Android SDK and NDK installed:

```bash
./gradlew :app:assembleDebug                            # includes whisper.cpp + llama.cpp for arm64 (needs NDK, CMake, git)
./gradlew :app:assembleDebug -Pspillway.native=false    # quicker APK without on-device models
adb install app/build/outputs/apk/debug/app-debug.apk
```

Core tests run without Android:

```bash
./gradlew -PcoreOnly=true :core:test
```

## Licence

Spillway's own code has no licence file yet. Add one before sharing the repository. Model licences are shown in
the app's Models screen and in [docs/MODELS.md](docs/MODELS.md).

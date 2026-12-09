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

## What it does

**Capture**
- One big button in the app, or the Quick capture widget. Start, stop or cancel recording.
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
- Tabs: Today · Upcoming · Recurring · In progress · AI jobs · Completed, plus a "waiting for you" queue.
- Swipe right means **I'll do it now**: the task moves to in progress, with Done and Undo. Swipe left means
  **Later**, with Undo. Every gesture also has a button and an accessibility action.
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
- Notifications are grouped, with four actions: Doing now / Later / Skip ahead / Done. Tapping one opens the
  task.

**Widgets**: Quick capture · Next task (Done / Later) · Today count with upcoming tasks. All are buttons; there
are no fake swipes.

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
           downloader, agent runner, providers, policy. 72 unit tests.
app/       Android app: Compose UI, Room, alarms, notifications, widgets, model manager, platform tools.
app/src/main/cpp/  JNI bridges for whisper.cpp and llama.cpp (built with the NDK via CMake).
tools/     make_test_gguf.py – builds a tiny random-weight Qwen3 GGUF for native tests.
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

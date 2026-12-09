# Relay: Spillway's design system

Relay borrows from mid-century European postal dispatch: telegraph offices, dictation machines, Swiss
typography and Braun's industrial design. The app should feel like a personal dispatch instrument rather than a
to-do list or a chat window. The metaphor is there to make the real distinctions clearer. It never replaces
them: deadline, reminder, recurrence, owner, authorisation and verified completion each keep their own label,
field and colour rule.

![Desk, light](design/1-desk-light.png)

Rendered sheets are in [`docs/design/`](design/), in light, dark, 2× font scale and high contrast. They are
rendered from the real components (see [Previewing without a phone](#previewing-without-a-phone)); none are
mock-ups.

## Where it lives

| Part | Path | Notes |
|---|---|---|
| Tokens: colour, type, grid, radii, motion, haptics | `design/src/main/kotlin/app/spillway/design/tokens/` | Pure Compose with no `android.*` imports, so it also compiles on the desktop |
| Theme | `design/…/RelayTheme.kt` | `RelayTheme(dark, fonts, highContrast, reduceMotion, haptics)`. It wraps `MaterialTheme`, mapped from the Relay tokens |
| Components | `design/…/components/` | Slips, fields, stamps, swipe, dictation deck, tracking, navigation, rows, buttons |
| Icons | `design/…/icons/RelayIcons.kt` | 24-unit geometric strokes with square caps |
| Fonts (OFL) | `design/src/main/res/font/`, licences in `design/fonts-licences/` | Space Grotesk, Inter, IBM Plex Mono |
| Android binding | `design/src/android/kotlin/…/RelayAndroidFonts.kt` | Loads the fonts from `R.font` |
| App screens | `app/src/main/java/app/spillway/ui/` | Use only Relay components and tokens. No colours are hard-coded in screens |
| Widgets and notifications | `app/src/main/res/` | XML mirrors of the palette (`values/colors.xml`, `values-night/colors.xml`) |

The app depends on `:design`, but `:design` knows nothing about the app: no tasks, jobs or Room. Every component
takes plain values and callbacks.

## Metaphor map

| App concept | Relay name | Where |
|---|---|---|
| Spoken thoughts | Incoming dispatch | Capture screen, Archive › Transcripts |
| Extracted tasks | Dispatch slips | Review, Desk, Schedule |
| Reminders | Redelivery notices | Notifications; "Nth notice" tag; the Redelivered section on Desk |
| Snoozed tasks | Deferred dispatches | Schedule › Deferred; "Redeliver 16:00" stamp; "Deferred ×N" tag |
| Recurring tasks | Standing orders | Schedule › Standing; slip kind "Standing order" |
| AI delegation | Forwarding | Forward key on a slip; "Forwarded" stamp; the slip moves to Dispatch |
| AI execution | Tracking timeline | Dispatch › job tracking |
| Approvals | Authorisation slips | Job detail; "Authorise exactly this" |
| Verified completion | Confirmation receipt | Job detail, Archive › Receipts |
| Completed work | Dispatch archive | Archive › Filed |

Plain words are kept wherever the metaphor would be unclear. For example, notifications say "Done", "Later" and
"Skip ahead", and fields are labelled "Due", "Reminds", "Repeats" and "Owner".

## Colour rules

| Token | Light | Charcoal | Use |
|---|---|---|---|
| paper / paperRaised / paperSunken | `#F2EFE6` / `#FAF8F2` / `#EBE7DC` | `#1C1D1B` / `#262724` / `#141513` | Surfaces. Flat, with no shadows |
| ink / inkMuted | `#222521` / `#55584F` | `#ECE8DD` / `#A8A59B` | Text |
| rule | `#C8C2B2` | `#3D3E39` | Decorative hairlines only |
| edge | `#7A766B` | `#8C897F` | Boundaries of interactive controls (≥ 3:1) |
| **signal** | `#EDB735` | `#F0C04F` | **A fill only**: recording, "needs you", the capture key. Text on it is ink. It is never used as text colour |
| **completion** | `#38684C` | `#7DBB95` | **Only** for things that are done or verified |
| **delegation** | `#2956A3` | `#8FB0EC` | Forwarded work and its tracking |
| **exception** | `#B84639` | `#EE9384` | **Only** for real problems: a failed job, an unknown result. **Never** for "overdue", or for a task that has been reminded or deferred many times |

High contrast (Settings › High contrast) sets muted ink to ink, hairlines to edge, and edges to ink. The
contrast tests in `design-preview/src/test/…/ContrastTest.kt` check every text pair at ≥ 4.5:1 and every control
edge at ≥ 3:1, in both themes.

Deferral is shown in a neutral "deferred" tone. Being reminded again isn't a failure, so there's no red, no
streaks, and nothing like "you missed this". Overdue slips say when they were due and nothing more.

## Typography

- **Space Grotesk**: headings, slip titles, the stamp.
- **Inter**: body text, labels and buttons.
- **IBM Plex Mono**: references (`D-4F2A-91`), timestamps, counters and metadata labels.

Every size is in `sp`, so it scales with the system font size. At ≥ 1.3× (`largeText()`), field rows stack their
label above the value, slip actions wrap, and navigation labels are capped at 1.3× so the bar still fits. See
`docs/design/7-*-fontscale2.png`.

## Reading a slip: where each value came from

Every field on a review slip and a task slip shows its origin with the same mark, both as a tag and as a leading
bar on the value:

| Mark | Meaning |
|---|---|
| **Solid outline**: "You said" | Taken from your words, with the transcript quoted on the slip |
| **Solid fill**: "Set by you" | You changed it |
| **Dashed**: "Suggested" | A guess by the model or decision engine. Check it |
| **Plain**: "Default" | A standard setting |

Gaps are never filled in by guessing. They appear as "No deadline" or "Once – nothing said about repeating", or as
a Question on the slip.

## Signature interactions

- **Dictation deck** (`DictationDeck`): a recording lamp (steady with reduced motion), an oversized mono
  counter, a live waveform from the real input level, and large Record and Stop keys. Cancel discards the
  audio. "Type instead" is always available.
- **Swipe slips** (`SwipeSlip`): swipe right for Start now and left for Later. Past a third of the width the slip
  arms with a tick, and on release it slides off and the action runs. Every swipe has an equivalent: buttons in
  the slip's stub (Done, Later, Forward, More), accessibility custom actions, and Undo in the snackbar.
- **Stamps** (`ConfirmationStamp`):
  - "Done" lands on a slip before it leaves the list. The slip stays as a "ghost" until the stamp has been seen.
  - A deferred slip carries "Redeliver 16:00" while it moves to its new place in the queue.
  - A forwarded slip is stamped "Forwarded" and the Dispatch tab flashes.
- **Haptics** are optional (Settings), with three kinds only: tick (arming, deferral), confirm (done, recording
  starts, authorise) and reject (a conflict, decline).
- **Reduced motion** (Settings, or the system animator scale set to 0): every animation snaps, and the lamp and
  tracking nodes stop pulsing.

## Navigation

Four destinations plus a capture key in the middle of the bar, on every primary screen:

- **Desk**: what's on your plate now, grouped as Redelivered (a notice is waiting), In hand, and Today. A
  notice links to Dispatch when a job needs you.
- **Schedule**: Upcoming (by day), Deferred (moved by Later, Skip ahead or "remind me at") and Standing orders.
- **Dispatch**: forwarded work, grouped as Needs you, In transit, Blocked, and Returned this week.
- **Archive**: Filed (completed slips), Receipts (results of forwarded work, plus stopped and failed dispatches)
  and Transcripts (what you dictated, word for word).

Badges show the number of redelivered slips (Desk) and jobs that need you (Dispatch).

## AI execution is a tracking timeline, not a chat

A job's detail screen is a chronological list of what was recorded:

1. "Forwarded to <provider>".
2. Each recorded step:
   - information, tool and result steps are shown as done;
   - blockers are shown as blocked;
   - errors are shown as failed;
   - your answers are shown as "You".
3. One final node for where the job stands now:
   - In progress;
   - Needs you (authorisation, a question, or confirming a hand-off);
   - **Verified** (green; only if the result carries evidence the app checked, `result.verified == true`);
   - **Finished – not verified** (dashed; the model said it was done, but nothing confirmed it);
   - Couldn't finish;
   - Stopped.

The receipt follows the same rule: a verified receipt has a green frame and a VERIFIED stamp. An unverified one
has a dashed frame headed "Result · not verified". Notifications say "Returned · verified" or "Returned · not
verified" in the same way. Authorisation slips show the exact fields from the tool call, which the model can't
change after you approve, and the key reads "Authorise exactly this".

## Android surfaces

- **Notifications** (`notifications/Notifier.kt`, `res/layout/notif_actions.xml`):
  - Redelivery notices carry the slip reference and notice count ("D-4F2A-91 · 2nd notice") as sub-text, and in
    Plex Mono in the expanded view.
  - The expanded view has a tear line, then Done, Later, Skip ahead and Start now, with 48 dp keys.
  - Dispatch notifications are tinted with the delegation colour and carry the job reference.
  - The channels are called "Redelivery notices" and "Dispatch – needs you / in transit".
- **Widgets** (`res/layout/widget_*.xml`):
  - Flat raised paper with a hairline rule and a 4 dp radius. Launchers may clip it further.
  - Capture widget: a signal-yellow capture key.
  - Next slip widget: the reference in mono, a perforated stub, and Done (ink) and Later (outline) at 48 dp.
  - Desk widget: today's count, the capture key, and a ruled list.
  - Dark versions come from `values-night`.
- **Recording**: capture happens only in the app, while the deck is open. Android's own privacy indicator shows
  the mic is in use, and the deck lamp and counter show it in the app. No background recording service exists.
- **Settings**: High contrast, Reduce motion, Haptics, and the theme (System, Light, Dark – the charcoal palette).

## Previewing without a phone

`:design-preview` is a JVM-only module. It compiles the same `design/src/main/kotlin` sources with Compose
Desktop 1.8.2 and renders the gallery sheets to PNG:

```bash
./gradlew -PdesignPreview=true :design-preview:test      # contrast and palette tests
./gradlew -PdesignPreview=true :design-preview:render    # → design-preview/build/gallery/*.png
```

The sample data in `design-preview/…/Gallery.kt` is for the gallery only and is never used by the app.

**If Google Maven (`dl.google.com`) is unreachable**: Compose Desktop needs `androidx.collection`, which is
published only there. `tools/androidx-collection/build.sh` compiles it from the official AndroidX sources on
GitHub (Apache-2.0), with two small source-only stand-ins (annotation stubs and a `floatFromBits` shim). Pass
the result to the build:

```bash
tools/androidx-collection/build.sh /tmp/axcol
./gradlew -PdesignPreview=true -Prelay.collectionJar=/tmp/axcol/androidx-collection-local.jar :design-preview:render
```

This jar is used for the desktop preview only. The Android app always uses the published AndroidX artifacts.

## Rules for new UI

1. Use Relay components and `Relay.colors` / `Relay.type`. Don't add colour literals in screens.
2. Green means done or verified, and nothing else. Red means a real problem, and nothing else. Signal is a fill.
3. Every gesture needs a button and an accessibility action. Every action that changes something offers Undo
   where the core supports it.
4. Minimum touch target is 48 dp (`Grid.touch`). Give headings `heading()` semantics, and use live regions for
   status that changes.
5. Never show a success state before the app holds evidence for it.

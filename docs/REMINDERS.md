# Reminder semantics

All of this lives in `core/.../reminder/ReminderEngine.kt`, a pure function of (task, occurrence, now, zone), and
is covered by `ReminderEngineTest`. The Android layer only persists results and asks the OS to wake it up.

## Four separate things

| Concept | Stored on | Changed by |
|---|---|---|
| **Deadline**: when the task is due | `Task.deadline` (local date, optional time, optional zone) | Only by editing the task. |
| **Reminder frequency**: how often to nag | `Task.reminder` (interval + preset) | Editing, or "Reminders" on the review card. |
| **Recurrence**: the task itself repeats | `Task.recurrence` (daily/weekly/monthly/yearly, interval, weekdays) | Only by editing. |
| **Override**: "remind me at exactly …" | `Occurrence.nextReminderAt` + `nextReminderIsOverride` | "Remind me at…". It's one-shot; the normal cadence resumes afterwards. |

**Postponing never changes the deadline.** *Later* and *Skip ahead* only move `nextReminderAt`.

## Actions

| Action | Effect | Counted as |
|---|---|---|
| **Later** (swipe left, notification, widget) | Next reminder = now + interval (moved out of quiet hours). | `snoozeCount` |
| **Skip ahead** | Next reminder = preset target (if that would be earlier than the reminder already planned: the morning after the planned one, or the planned one itself when that morning would pass the deadline; a target picked on the task screen is used as picked). The presets are chosen by interval bracket: under a day → tomorrow morning; a day up to a week → 3 days; a week or more → 7 days. All three can be changed in Settings, and any target can be picked from the task screen. | `skipAheadCount` |
| **I'll do it now** (swipe right) | Status IN_PROGRESS; reminders pause until a gentle check-in (default after 60 min). | — |
| **Done** | Closes this occurrence. For a recurring task, creates only the **next** occurrence. | — |
| **Remind me at…** | One-shot override. | `OVERRIDE_SET` event |
| **Undo** | Restores the exact previous snapshot with a newer version, and deletes an occurrence the action created. | `UNDONE` event |

Later and Skip ahead are counted separately on the card. The history shows both in one timeline.

Every occurrence carries a `version`. Notification and widget actions include the version they were built from, so
a stale tap (for example "Done" on a notification after you finished the task in the app) is ignored rather than
applied twice.

## First reminder

- A deadline with a time: `leadBeforeTimedDeadline` (15 min) before it.
- Due today with no time: one interval from now.
- Dated in the future: the morning (start of waking hours) of the day before, or of the day itself if that's tomorrow.
- No date: one interval from now.
- "Tonight" and similar phrases set `notBefore` (for example 18:00), so reminders don't start earlier. This is
  not a deadline time.

All of these are moved out of quiet hours, and none is ever in the past.

## Recurring tasks: no backlog

There is **at most one open occurrence per task**. When the next occurrence's date arrives while the current one
is still open, one of two things happens.

- **Move on to the next** (`ROLL_FORWARD`, the default). The open occurrence is closed as MISSED, and **one** new
  occurrence is created for the most recent date. If several dates were skipped (the phone was off for a week),
  they're recorded in a single MISSED event, not as a stack of overdue copies.
- **Keep until done** (`KEEP_UNTIL_DONE`). The open occurrence stays and keeps reminding. The next one is created
  only after it is resolved. This suits tasks that must happen once per cycle but can slip ("pay rent").

This check is idempotent, and it runs on every alarm, app start and boot.

## Quiet hours, time zones, DST

- **Waking hours** default to 08:00–22:00 and may cross midnight (for example 10:00–01:00). A reminder that would land in
  quiet hours is moved to the moment the window opens. A task can opt out by switching "Only during waking
  hours" off.
- **Deadlines without a zone are "floating"**: "call Mum today" means today wherever you are. Deadlines with a zone
  keep it.
- **On a time-zone change**, absolute reminder instants are kept, but any that now fall in quiet hours are pushed
  to the next waking start (`realignForZone`, triggered by `ACTION_TIMEZONE_CHANGED`).
- **DST**: local times are resolved with `ZonedDateTime`. A time that doesn't exist (in the spring-forward gap)
  moves forward. A repeated time (in the autumn overlap) takes the earlier offset. Both are covered by tests
  in the Central European zone (`Europe/Bratislava`, the same rules as Budapest).

## Notifications

- One **group** with a summary. At most 3 individual notifications are shown; the rest are summarised.
- Reminders due within 2 minutes of each other share one alert. Alerts make sound at most once every 10 minutes;
  later ones arrive silently into the group.
- Each notification has a custom expanded layout with **four** actions: Doing now / Later / Skip ahead / Done.
  Android's standard action row allows only three, so all four live in the custom view. Collapsed, a tap opens
  the task.
- Content is `VISIBILITY_PRIVATE`, so task titles are hidden on a secure lock screen.
- The in-app **"waiting for you" queue** lists everything that has been reminded and is still open, oldest first.
  You can work through it there instead of from notifications.

### Alert styles

Settings → Reminders → *How reminders get your attention* sets one style for ordinary tasks and one for urgent
tasks (default: Notification / Pop-up). A task can override it in its reminder settings ("Alert").

| Style | What happens |
|---|---|
| Notification | The behaviour above: grouped, capped at 3, sound at most every 10 minutes. |
| Pop-up | High-importance channel, outside the group: it drops down as a banner over whatever is on screen, with sound, on **every** reminder, and the banner carries the four buttons. |
| Alarm | Rings on the **alarm** volume and repeats until answered (or until the ring time, default 2 min, runs out; then it stays as a silent notice). With the phone locked or the screen off it opens a full-screen slip over the lock screen; while you are using the phone Android shows it as a banner that stays until you press a button. Alarms are never capped or rate-limited. |

Limits: Do Not Disturb still applies unless Spillway is allowed in it. On Android 14+ the user can switch off
full-screen alerts for an app (Settings shows the status and a shortcut); alarms then still ring as a banner.
A swiped-away alarm stops ringing and comes back as a silent notice; it rings again at the next reminder.

### Getting louder near the deadline

With *Get louder as a deadline gets close* on (default), a task that has a **time** on its deadline (or a timed
recurrence) and no alert style of its own escalates: Pop-up from 3 hours before, Alarm in the last hour, Pop-up
again once overdue. Date-only deadlines don't escalate (there's no "last hour" to aim at). A style set on the
task, or spoken while dictating ("set an alarm to…", "pop up…", "urgent"), always wins.

### Held back: meetings and the evening sweep

- **Calendar-aware** (needs calendar access): if a reminder comes due during a busy, timed event in the phone's
  calendars, it waits until the event ends (up to 4 hours). All-day events, events marked *free* and events you
  declined don't count. **Alarm-style reminders are never held.** Calendars are read on the phone only.
- **Evening sweep** (30 minutes before your waking hours end): open reminders still due today move to tomorrow
  morning. Only the *next reminder* moves; deadlines never do. One silent summary says what moved.

Both show up in the slip's delivery record as "Held back" with the reason.

### Stuck slips

When a slip's Later + Skip-ahead count reaches the threshold (Settings → Reminders, default 5), the next notice
asks once: **Split it** (opens the slip to dictate smaller steps), **Drop it**, or **Hand to AI** (opens the
forward sheet; nothing starts without you). It is asked once per occurrence.

## How it survives Android

| Situation | What Spillway does |
|---|---|
| **Normal scheduling** | One alarm for the earliest `nextReminderAt`: `setExactAndAllowWhileIdle` if exact alarms are allowed, otherwise `setAndAllowWhileIdle`. |
| **Safety net** | A periodic WorkManager sweep every 15 minutes (Android's minimum) processes anything due and re-plans. |
| **Reboot / app update** | `BOOT_COMPLETED` and `MY_PACKAGE_REPLACED` re-plan everything. |
| **Clock / zone change** | `TIME_SET` and `TIMEZONE_CHANGED` re-plan. A zone change also realigns quiet hours. |
| **Process death** | All state is in Room. Alarms and WorkManager restart the process; nothing lives only in memory. |
| **Late alarm** (Doze) | Exactly **one** reminder is shown, not one per missed interval. The next is one interval after *now*. |
| **Exact alarms denied** | Inexact alarms plus the sweep. Settings shows the status and a "Fix" button. |
| **Notifications denied** | Nothing can be shown. Settings shows it; tasks remain in the app and the queue. |
| **Battery restricted** | Settings shows it and links to the system page. |

### Honest timing limits

- With exact alarms allowed, a reminder normally fires within about a minute of its time. In Doze,
  `…AllowWhileIdle` alarms are limited by Android to roughly one per 9 minutes per app, so a burst gets spread
  out. Spillway batches reminders so this rarely matters.
- Without exact alarms, Android may deliver them several minutes late (inexact windows), and the 15-minute sweep
  is the backstop.
- **Samsung**: putting an app in *Sleeping apps* or *Deep sleeping apps* can delay or completely block its alarms
  and background work. No app can override this. Keep Spillway out of those lists and set its battery usage to
  *Unrestricted* if reminders are late.
- Force-stopping the app (Settings → Apps → Force stop) cancels its alarms until you open it again. This is
  Android behaviour.

These are design properties and Android's documented behaviour. They haven't been measured on a Galaxy S24 FE
yet; see [STATUS.md](STATUS.md).

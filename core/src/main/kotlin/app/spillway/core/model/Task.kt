package app.spillway.core.model

import kotlinx.serialization.Serializable
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime

/** Where a value came from. The UI shows USER_STATED values plainly and marks AI_SUGGESTED / DEFAULT ones. */
@Serializable
enum class Provenance { USER_STATED, AI_SUGGESTED, DEFAULT, USER_EDITED }

/** A value plus its origin and (for USER_STATED) the transcript words that justify it. */
@Serializable
data class Sourced<T>(
    val value: T,
    val provenance: Provenance,
    val evidence: String? = null,
)

@Serializable
enum class Category { CALL, MESSAGE, ERRAND, PURCHASE, HOME, PLANNING, SOCIAL, WORK, HEALTH, FINANCE, OTHER }

@Serializable
enum class Urgency { LOW, NORMAL, HIGH }

@Serializable
enum class Assignee { USER, AI }

/**
 * A task deadline. Stored as a *local* date (and optional local time).
 * zoneId == null means "floating": the deadline follows the device's current time zone,
 * which is what people mean by "call Mum today" when they travel.
 */
@Serializable
data class Deadline(
    @Serializable(with = LocalDateSerializer::class) val date: LocalDate,
    @Serializable(with = LocalTimeSerializer::class) val time: LocalTime? = null,
    val zoneId: String? = null,
    /** e.g. "tonight", "this weekend" – keeps the user's wording for display. */
    val phrase: String? = null,
    /** For ranges such as "this weekend": the last acceptable day. */
    @Serializable(with = LocalDateSerializer::class) val endDate: LocalDate? = null,
    /** Part-of-day the user named ("tonight" → 18:00): reminders do not start before it. Not a deadline time. */
    @Serializable(with = LocalTimeSerializer::class) val notBefore: LocalTime? = null,
)

@Serializable
data class Money(val amountMinor: Long, val currency: String) {
    override fun toString(): String = "%s %d.%02d".format(currency, amountMinor / 100, amountMinor % 100)
}

@Serializable
data class Purchase(
    val quantity: Int = 1,
    val unitPrice: Money? = null,
    val item: String? = null,
    val merchant: String? = null,
    val recipient: String? = null,
    val country: String? = null,
)

/**
 * The task definition. Actionable state (status, reminders, snoozes) lives on [Occurrence]s so that
 * completing this Friday's occurrence of a recurring task never completes future ones.
 */
@Serializable
data class Task(
    val id: String,
    val title: String,
    val notes: String? = null,
    val category: Sourced<Category>,
    val urgency: Sourced<Urgency> = Sourced(Urgency.NORMAL, Provenance.DEFAULT),
    val deadline: Sourced<Deadline>? = null,
    val recurrence: Sourced<RecurrenceRule>? = null,
    /** True when the user said nothing about repetition: we neither assume one-off nor recurring in the UI copy. */
    val recurrenceUnspecified: Boolean = true,
    val reminder: ReminderPolicy,
    val people: List<Sourced<String>> = emptyList(),
    val purchase: Sourced<Purchase>? = null,
    val clarifications: List<Clarification> = emptyList(),
    @Serializable(with = InstantSerializer::class) val createdAt: Instant,
    val captureId: String? = null,
    val archived: Boolean = false,
    /** Items of a grouped list (e.g. a shopping slip); ticking all of them completes the slip. */
    val checklist: List<CheckItem> = emptyList(),
    /** A message prepared on the phone for "text/email X about Y" tasks. Never sent without the user. */
    val preparedDraft: PreparedDraft? = null,
    /** For an automatic follow-up ("check whether Peter sent the invoice"): the task it follows. */
    val followUpOf: String? = null,
)

@Serializable
data class CheckItem(val text: String, val done: Boolean = false)

@Serializable
data class PreparedDraft(
    val channel: DraftChannel,
    val recipient: String?,
    val body: String,
    /** Which engine wrote it, shown next to the text. */
    val engine: String,
)

@Serializable
enum class DraftChannel { SMS, EMAIL, MESSAGE }

@Serializable
data class Clarification(val field: String, val question: String, val answer: String? = null)

/** How often to nag, independent of deadline and recurrence. */
@Serializable
data class ReminderPolicy(
    @Serializable(with = DurationSerializer::class) val interval: Duration,
    val preset: ReminderPreset,
    val provenance: Provenance = Provenance.DEFAULT,
    /** Only remind inside the user's waking hours (default). */
    val respectQuietHours: Boolean = true,
    /** How this task's reminders interrupt; null = the user's default for its urgency. */
    val alert: AlertStyle? = null,
)

/** How hard a reminder interrupts. */
@Serializable
enum class AlertStyle {
    /** A normal notification, grouped and rate-limited. */
    STANDARD,
    /** A banner that drops over whatever is on screen, with sound, every time. */
    POPUP,
    /** Rings like an alarm clock and fills the screen (also over the lock screen) until answered. */
    ALARM,
}

@Serializable
enum class ReminderPreset(val defaultInterval: Duration) {
    EVERY_30_MIN(Duration.ofMinutes(30)),
    HOURLY(Duration.ofHours(1)),
    EVERY_3_HOURS(Duration.ofHours(3)),
    DAILY(Duration.ofDays(1)),
    EVERY_3_DAYS(Duration.ofDays(3)),
    WEEKLY(Duration.ofDays(7)),
    CUSTOM(Duration.ofHours(1)),
}

@Serializable
enum class Frequency { DAILY, WEEKLY, MONTHLY, YEARLY }

/** Recurrence of the task itself (not of reminders). */
@Serializable
data class RecurrenceRule(
    val frequency: Frequency,
    val interval: Int = 1,
    /** For WEEKLY: ISO day numbers 1=Mon..7=Sun. Empty means "same weekday as the start". */
    val byDays: List<Int> = emptyList(),
    @Serializable(with = LocalTimeSerializer::class) val time: LocalTime? = null,
    @Serializable(with = LocalDateSerializer::class) val startDate: LocalDate,
    val missedPolicy: MissedPolicy = MissedPolicy.ROLL_FORWARD,
    val phrase: String? = null,
)

/**
 * What happens when a recurring occurrence is not done before the next one starts.
 * Either way there is never more than ONE open occurrence per task, so no backlog accumulates.
 */
@Serializable
enum class MissedPolicy {
    /** The old occurrence is closed as MISSED (recorded in history) and the new one takes over. */
    ROLL_FORWARD,
    /** The old occurrence stays open; the next one is only created after it is resolved. */
    KEEP_UNTIL_DONE,
}

@Serializable
enum class OccurrenceStatus { OPEN, IN_PROGRESS, AI_WORKING, DONE, MISSED, CANCELLED }

/**
 * A reminder has been delivered and the user has not acted on it since: the slip is waiting on the desk.
 * Deferring it (Later / Skip ahead / remind me at…) takes it out of this state until the next notice.
 */
val Occurrence.isRedelivered: Boolean
    get() = status == OccurrenceStatus.OPEN && assignee == Assignee.USER && lastRemindedAt != null &&
        (lastDeferredAt == null || lastRemindedAt.isAfter(lastDeferredAt))

val OccurrenceStatus.isTerminal get() = this == OccurrenceStatus.DONE || this == OccurrenceStatus.MISSED || this == OccurrenceStatus.CANCELLED

@Serializable
data class Occurrence(
    val id: String,
    val taskId: String,
    /** Index within the series (0 for one-off tasks). */
    val sequence: Int,
    /** For recurring tasks: the local date this occurrence belongs to. */
    @Serializable(with = LocalDateSerializer::class) val occurrenceDate: LocalDate? = null,
    val status: OccurrenceStatus = OccurrenceStatus.OPEN,
    val assignee: Assignee = Assignee.USER,
    @Serializable(with = InstantSerializer::class) val nextReminderAt: Instant? = null,
    /** True when [nextReminderAt] was set explicitly by the user (one-shot override). */
    val nextReminderIsOverride: Boolean = false,
    @Serializable(with = InstantSerializer::class) val firstReminderAt: Instant? = null,
    @Serializable(with = InstantSerializer::class) val lastRemindedAt: Instant? = null,
    val reminderCount: Int = 0,
    /** "Later" – ordinary snoozes by the normal interval. */
    val snoozeCount: Int = 0,
    /** "Skip ahead" – larger deliberate reschedules. */
    val skipAheadCount: Int = 0,
    /** When the user last moved this occurrence (Later, Skip ahead, an explicit "remind me at"). */
    @Serializable(with = InstantSerializer::class) val lastDeferredAt: Instant? = null,
    @Serializable(with = InstantSerializer::class) val startedAt: Instant? = null,
    @Serializable(with = InstantSerializer::class) val completedAt: Instant? = null,
    val activeJobId: String? = null,
    /** When the "you keep pushing this back" prompt was shown (once per occurrence). */
    @Serializable(with = InstantSerializer::class) val stuckPromptedAt: Instant? = null,
    /** Monotonic version used for optimistic concurrency (notification action vs. UI race). */
    val version: Long = 0,
)

@Serializable
enum class EventType {
    CREATED, REMINDED, SNOOZED, SKIPPED_AHEAD, OVERRIDE_SET, STARTED, COMPLETED, REOPENED,
    MISSED, CANCELLED, UNDONE, DELEGATED_TO_AI, AI_NEEDS_INPUT, AI_FAILED, AI_COMPLETED, AI_CANCELLED,
    EDITED, REMINDER_INTERVAL_CHANGED, DEFERRED_BY_QUIET_HOURS,
}

/** Append-only history. The UI merges SNOOZED and SKIPPED_AHEAD into one readable timeline. */
@Serializable
data class TaskEvent(
    val id: String,
    val taskId: String,
    val occurrenceId: String?,
    val type: EventType,
    @Serializable(with = InstantSerializer::class) val at: Instant,
    val detail: String? = null,
    @Serializable(with = InstantSerializer::class) val newReminderAt: Instant? = null,
)

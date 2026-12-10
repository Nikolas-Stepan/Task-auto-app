// Port of core/model/Task.kt. JSON keys and enum names match the Android app so a backup made on
// one platform restores on the other. The Kotlin `Task` is `SlipTask` here: `Task` is taken by
// Swift concurrency.

extension KeyedDecodingContainer {
    /// Kotlin leaves default values out of the JSON; read them back as the default.
    func value<T: Decodable>(_ key: Key, default fallback: T) throws -> T { try decodeIfPresent(T.self, forKey: key) ?? fallback }
}

/// Where a value came from. The UI shows USER_STATED values plainly and marks AI_SUGGESTED / DEFAULT ones.
public enum Provenance: String, Codable, Sendable { case USER_STATED, AI_SUGGESTED, DEFAULT, USER_EDITED }

/// A value plus its origin and (for USER_STATED) the transcript words that justify it.
public struct Sourced<T: Codable & Hashable & Sendable>: Codable, Hashable, With, Sendable {
    public var value: T
    public var provenance: Provenance
    public var evidence: String?
    public init(_ value: T, _ provenance: Provenance, _ evidence: String? = nil) {
        self.value = value; self.provenance = provenance; self.evidence = evidence
    }
}

public enum Category: String, Codable, CaseIterable, Sendable { case CALL, MESSAGE, ERRAND, PURCHASE, HOME, PLANNING, SOCIAL, WORK, HEALTH, FINANCE, OTHER }
/// `Category` also names an Objective-C runtime type; use this name outside the package.
public typealias TaskCategory = Category
public enum Urgency: String, Codable, CaseIterable, Comparable, Sendable {
    case LOW, NORMAL, HIGH
    public static func < (a: Urgency, b: Urgency) -> Bool { allCases.firstIndex(of: a)! < allCases.firstIndex(of: b)! }
}
public enum Assignee: String, Codable, Sendable { case USER, AI }

/// A task deadline, stored as a local date (and optional local time).
/// zoneId == nil means "floating": the deadline follows the device's current time zone.
public struct Deadline: Codable, Hashable, With, Sendable {
    public var date: LocalDate
    public var time: LocalTime?
    public var zoneId: String?
    /// e.g. "tonight", "this weekend" – keeps the user's wording for display.
    public var phrase: String?
    /// For ranges such as "this weekend": the last acceptable day.
    public var endDate: LocalDate?
    /// Part-of-day the user named ("tonight" → 18:00): reminders do not start before it. Not a deadline time.
    public var notBefore: LocalTime?
    public init(date: LocalDate, time: LocalTime? = nil, zoneId: String? = nil, phrase: String? = nil, endDate: LocalDate? = nil, notBefore: LocalTime? = nil) {
        self.date = date; self.time = time; self.zoneId = zoneId; self.phrase = phrase; self.endDate = endDate; self.notBefore = notBefore
    }
}

public struct Money: Codable, Hashable, CustomStringConvertible, Sendable {
    public var amountMinor: Int64
    public var currency: String
    public init(amountMinor: Int64, currency: String) { self.amountMinor = amountMinor; self.currency = currency }
    public var description: String {
        let cents = amountMinor % 100
        return "\(currency) \(amountMinor / 100).\(cents < 10 ? "0" : "")\(cents)"
    }
}

public struct Purchase: Codable, Hashable, With, Sendable {
    public var quantity: Int
    public var unitPrice: Money?
    public var item: String?
    public var merchant: String?
    public var recipient: String?
    public var country: String?
    public init(quantity: Int = 1, unitPrice: Money? = nil, item: String? = nil, merchant: String? = nil, recipient: String? = nil, country: String? = nil) {
        self.quantity = quantity; self.unitPrice = unitPrice; self.item = item; self.merchant = merchant; self.recipient = recipient; self.country = country
    }
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        quantity = try c.value(.quantity, default: 1)
        unitPrice = try c.decodeIfPresent(Money.self, forKey: .unitPrice)
        item = try c.decodeIfPresent(String.self, forKey: .item)
        merchant = try c.decodeIfPresent(String.self, forKey: .merchant)
        recipient = try c.decodeIfPresent(String.self, forKey: .recipient)
        country = try c.decodeIfPresent(String.self, forKey: .country)
    }
}

public struct CheckItem: Codable, Hashable, With, Sendable {
    public var text: String
    public var done: Bool
    public init(text: String, done: Bool = false) { self.text = text; self.done = done }
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        text = try c.decode(String.self, forKey: .text)
        done = try c.value(.done, default: false)
    }
}

public enum DraftChannel: String, Codable, Sendable { case SMS, EMAIL, MESSAGE }

/// A message prepared on the phone for "text/email X about Y" tasks. Never sent without the user.
public struct PreparedDraft: Codable, Hashable, Sendable {
    public var channel: DraftChannel
    public var recipient: String?
    public var body: String
    /// Which engine wrote it, shown next to the text.
    public var engine: String
    public init(channel: DraftChannel, recipient: String?, body: String, engine: String) {
        self.channel = channel; self.recipient = recipient; self.body = body; self.engine = engine
    }
}

public struct Clarification: Codable, Hashable, With, Sendable {
    public var field: String
    public var question: String
    public var answer: String?
    public init(field: String, question: String, answer: String? = nil) { self.field = field; self.question = question; self.answer = answer }
}

/// How hard a reminder interrupts. Ordered: STANDARD < POPUP < ALARM.
public enum AlertStyle: String, Codable, CaseIterable, Comparable, Sendable {
    /// A normal notification, grouped and rate-limited.
    case STANDARD
    /// A banner that drops over whatever is on screen, with sound, every time.
    case POPUP
    /// Rings like an alarm clock until answered.
    case ALARM
    public static func < (a: AlertStyle, b: AlertStyle) -> Bool { allCases.firstIndex(of: a)! < allCases.firstIndex(of: b)! }
}

public enum ReminderPreset: String, Codable, CaseIterable, Sendable {
    case EVERY_30_MIN, HOURLY, EVERY_3_HOURS, DAILY, EVERY_3_DAYS, WEEKLY, CUSTOM
    public var defaultInterval: Duration {
        switch self {
        case .EVERY_30_MIN: return .ofMinutes(30)
        case .HOURLY, .CUSTOM: return .ofHours(1)
        case .EVERY_3_HOURS: return .ofHours(3)
        case .DAILY: return .ofDays(1)
        case .EVERY_3_DAYS: return .ofDays(3)
        case .WEEKLY: return .ofDays(7)
        }
    }
}

/// How often to nag, independent of deadline and recurrence.
public struct ReminderPolicy: Codable, Hashable, With, Sendable {
    public var interval: Duration
    public var preset: ReminderPreset
    public var provenance: Provenance
    /// Only remind inside the user's waking hours (default).
    public var respectQuietHours: Bool
    /// How this task's reminders interrupt; nil = the user's default for its urgency.
    public var alert: AlertStyle?
    public init(interval: Duration, preset: ReminderPreset, provenance: Provenance = .DEFAULT, respectQuietHours: Bool = true, alert: AlertStyle? = nil) {
        self.interval = interval; self.preset = preset; self.provenance = provenance; self.respectQuietHours = respectQuietHours; self.alert = alert
    }
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        interval = try c.decode(Duration.self, forKey: .interval)
        preset = try c.decode(ReminderPreset.self, forKey: .preset)
        provenance = try c.value(.provenance, default: .DEFAULT)
        respectQuietHours = try c.value(.respectQuietHours, default: true)
        alert = try c.decodeIfPresent(AlertStyle.self, forKey: .alert)
    }
}

public enum Frequency: String, Codable, CaseIterable, Sendable { case DAILY, WEEKLY, MONTHLY, YEARLY }

/// What happens when a recurring occurrence is not done before the next one starts.
/// Either way there is never more than ONE open occurrence per task, so no backlog accumulates.
public enum MissedPolicy: String, Codable, Sendable {
    /// The old occurrence is closed as MISSED (recorded in history) and the new one takes over.
    case ROLL_FORWARD
    /// The old occurrence stays open; the next one is only created after it is resolved.
    case KEEP_UNTIL_DONE
}

/// Recurrence of the task itself (not of reminders).
public struct RecurrenceRule: Codable, Hashable, With, Sendable {
    public var frequency: Frequency
    public var interval: Int
    /// For WEEKLY: ISO day numbers 1=Mon..7=Sun. Empty means "same weekday as the start".
    public var byDays: [Int]
    public var time: LocalTime?
    public var startDate: LocalDate
    public var missedPolicy: MissedPolicy
    public var phrase: String?
    public init(frequency: Frequency, interval: Int = 1, byDays: [Int] = [], time: LocalTime? = nil, startDate: LocalDate, missedPolicy: MissedPolicy = .ROLL_FORWARD, phrase: String? = nil) {
        self.frequency = frequency; self.interval = interval; self.byDays = byDays; self.time = time
        self.startDate = startDate; self.missedPolicy = missedPolicy; self.phrase = phrase
    }
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        frequency = try c.decode(Frequency.self, forKey: .frequency)
        interval = try c.value(.interval, default: 1)
        byDays = try c.value(.byDays, default: [])
        time = try c.decodeIfPresent(LocalTime.self, forKey: .time)
        startDate = try c.decode(LocalDate.self, forKey: .startDate)
        missedPolicy = try c.value(.missedPolicy, default: .ROLL_FORWARD)
        phrase = try c.decodeIfPresent(String.self, forKey: .phrase)
    }
}

/// The task definition. Actionable state (status, reminders, snoozes) lives on `Occurrence`s so that
/// completing this Friday's occurrence of a recurring task never completes future ones.
public struct SlipTask: Codable, Hashable, With, Identifiable, Sendable {
    public var id: String
    public var title: String
    public var notes: String?
    public var category: Sourced<Category>
    public var urgency: Sourced<Urgency>
    public var deadline: Sourced<Deadline>?
    public var recurrence: Sourced<RecurrenceRule>?
    /// True when the user said nothing about repetition: we neither assume one-off nor recurring in the UI copy.
    public var recurrenceUnspecified: Bool
    public var reminder: ReminderPolicy
    public var people: [Sourced<String>]
    public var purchase: Sourced<Purchase>?
    public var clarifications: [Clarification]
    public var createdAt: Instant
    public var captureId: String?
    public var archived: Bool
    /// Items of a grouped list (e.g. a shopping slip); ticking all of them completes the slip.
    public var checklist: [CheckItem]
    public var preparedDraft: PreparedDraft?
    /// For an automatic follow-up ("check whether Peter sent the invoice"): the task it follows.
    public var followUpOf: String?

    public init(
        id: String, title: String, notes: String? = nil, category: Sourced<Category>,
        urgency: Sourced<Urgency> = Sourced(.NORMAL, .DEFAULT), deadline: Sourced<Deadline>? = nil,
        recurrence: Sourced<RecurrenceRule>? = nil, recurrenceUnspecified: Bool = true, reminder: ReminderPolicy,
        people: [Sourced<String>] = [], purchase: Sourced<Purchase>? = nil, clarifications: [Clarification] = [],
        createdAt: Instant, captureId: String? = nil, archived: Bool = false, checklist: [CheckItem] = [],
        preparedDraft: PreparedDraft? = nil, followUpOf: String? = nil
    ) {
        self.id = id; self.title = title; self.notes = notes; self.category = category; self.urgency = urgency
        self.deadline = deadline; self.recurrence = recurrence; self.recurrenceUnspecified = recurrenceUnspecified
        self.reminder = reminder; self.people = people; self.purchase = purchase; self.clarifications = clarifications
        self.createdAt = createdAt; self.captureId = captureId; self.archived = archived; self.checklist = checklist
        self.preparedDraft = preparedDraft; self.followUpOf = followUpOf
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        title = try c.decode(String.self, forKey: .title)
        notes = try c.decodeIfPresent(String.self, forKey: .notes)
        category = try c.decode(Sourced<Category>.self, forKey: .category)
        urgency = try c.value(.urgency, default: Sourced(.NORMAL, .DEFAULT))
        deadline = try c.decodeIfPresent(Sourced<Deadline>.self, forKey: .deadline)
        recurrence = try c.decodeIfPresent(Sourced<RecurrenceRule>.self, forKey: .recurrence)
        recurrenceUnspecified = try c.value(.recurrenceUnspecified, default: true)
        reminder = try c.decode(ReminderPolicy.self, forKey: .reminder)
        people = try c.value(.people, default: [])
        purchase = try c.decodeIfPresent(Sourced<Purchase>.self, forKey: .purchase)
        clarifications = try c.value(.clarifications, default: [])
        createdAt = try c.decode(Instant.self, forKey: .createdAt)
        captureId = try c.decodeIfPresent(String.self, forKey: .captureId)
        archived = try c.value(.archived, default: false)
        checklist = try c.value(.checklist, default: [])
        preparedDraft = try c.decodeIfPresent(PreparedDraft.self, forKey: .preparedDraft)
        followUpOf = try c.decodeIfPresent(String.self, forKey: .followUpOf)
    }
}

public enum OccurrenceStatus: String, Codable, Sendable {
    case OPEN, IN_PROGRESS, AI_WORKING, DONE, MISSED, CANCELLED
    public var isTerminal: Bool { self == .DONE || self == .MISSED || self == .CANCELLED }
}

public struct Occurrence: Codable, Hashable, With, Identifiable, Sendable {
    public var id: String
    public var taskId: String
    /// Index within the series (0 for one-off tasks).
    public var sequence: Int
    /// For recurring tasks: the local date this occurrence belongs to.
    public var occurrenceDate: LocalDate?
    public var status: OccurrenceStatus
    public var assignee: Assignee
    public var nextReminderAt: Instant?
    /// True when `nextReminderAt` was set explicitly by the user (one-shot override).
    public var nextReminderIsOverride: Bool
    public var firstReminderAt: Instant?
    public var lastRemindedAt: Instant?
    public var reminderCount: Int
    /// "Later" – ordinary snoozes by the normal interval.
    public var snoozeCount: Int
    /// "Skip ahead" – larger deliberate reschedules.
    public var skipAheadCount: Int
    /// When the user last moved this occurrence (Later, Skip ahead, an explicit "remind me at").
    public var lastDeferredAt: Instant?
    public var startedAt: Instant?
    public var completedAt: Instant?
    public var activeJobId: String?
    /// When the "you keep pushing this back" prompt was shown (once per occurrence).
    public var stuckPromptedAt: Instant?
    /// Monotonic version used for optimistic concurrency (notification action vs. UI race).
    public var version: Int64

    public init(id: String, taskId: String, sequence: Int, occurrenceDate: LocalDate? = nil, status: OccurrenceStatus = .OPEN,
                assignee: Assignee = .USER, nextReminderAt: Instant? = nil, nextReminderIsOverride: Bool = false,
                firstReminderAt: Instant? = nil, version: Int64 = 0) {
        self.id = id; self.taskId = taskId; self.sequence = sequence; self.occurrenceDate = occurrenceDate
        self.status = status; self.assignee = assignee; self.nextReminderAt = nextReminderAt
        self.nextReminderIsOverride = nextReminderIsOverride; self.firstReminderAt = firstReminderAt
        self.reminderCount = 0; self.snoozeCount = 0; self.skipAheadCount = 0; self.version = version
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        taskId = try c.decode(String.self, forKey: .taskId)
        sequence = try c.decode(Int.self, forKey: .sequence)
        occurrenceDate = try c.decodeIfPresent(LocalDate.self, forKey: .occurrenceDate)
        status = try c.value(.status, default: .OPEN)
        assignee = try c.value(.assignee, default: .USER)
        nextReminderAt = try c.decodeIfPresent(Instant.self, forKey: .nextReminderAt)
        nextReminderIsOverride = try c.value(.nextReminderIsOverride, default: false)
        firstReminderAt = try c.decodeIfPresent(Instant.self, forKey: .firstReminderAt)
        lastRemindedAt = try c.decodeIfPresent(Instant.self, forKey: .lastRemindedAt)
        reminderCount = try c.value(.reminderCount, default: 0)
        snoozeCount = try c.value(.snoozeCount, default: 0)
        skipAheadCount = try c.value(.skipAheadCount, default: 0)
        lastDeferredAt = try c.decodeIfPresent(Instant.self, forKey: .lastDeferredAt)
        startedAt = try c.decodeIfPresent(Instant.self, forKey: .startedAt)
        completedAt = try c.decodeIfPresent(Instant.self, forKey: .completedAt)
        activeJobId = try c.decodeIfPresent(String.self, forKey: .activeJobId)
        stuckPromptedAt = try c.decodeIfPresent(Instant.self, forKey: .stuckPromptedAt)
        version = try c.value(.version, default: 0)
    }

    /// A reminder has been delivered and the user has not acted on it since: the slip is waiting on the desk.
    /// Deferring it (Later / Skip ahead / remind me at…) takes it out of this state until the next notice.
    public var isRedelivered: Bool {
        guard status == .OPEN, assignee == .USER, let reminded = lastRemindedAt else { return false }
        return lastDeferredAt.map { reminded > $0 } ?? true
    }
}

public enum EventType: String, Codable, Sendable {
    case CREATED, REMINDED, SNOOZED, SKIPPED_AHEAD, OVERRIDE_SET, STARTED, COMPLETED, REOPENED,
         MISSED, CANCELLED, UNDONE, DELEGATED_TO_AI, AI_NEEDS_INPUT, AI_FAILED, AI_COMPLETED, AI_CANCELLED,
         EDITED, REMINDER_INTERVAL_CHANGED, DEFERRED_BY_QUIET_HOURS
}

/// Append-only history. The UI merges SNOOZED and SKIPPED_AHEAD into one readable timeline.
public struct TaskEvent: Codable, Hashable, Identifiable, Sendable {
    public var id: String
    public var taskId: String
    public var occurrenceId: String?
    public var type: EventType
    public var at: Instant
    public var detail: String?
    public var newReminderAt: Instant?
    public init(id: String, taskId: String, occurrenceId: String?, type: EventType, at: Instant, detail: String? = nil, newReminderAt: Instant? = nil) {
        self.id = id; self.taskId = taskId; self.occurrenceId = occurrenceId; self.type = type; self.at = at
        self.detail = detail; self.newReminderAt = newReminderAt
    }
}

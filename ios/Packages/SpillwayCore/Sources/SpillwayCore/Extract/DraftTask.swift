// Port of core/extract/DraftTask.kt.

/// A stretch of the transcript, in UTF-16 offsets (the same numbers the Android app stores).
public struct Span: Hashable, Sendable {
    public let start: Int, end: Int, text: String
    public init(_ start: Int, _ end: Int, _ text: String) { self.start = start; self.end = end; self.text = text }
}

/// An editable task card produced from a transcript, before the user saves it.
public struct DraftTask: Codable, Hashable, With, Identifiable, Sendable {
    public var localId: String
    public var title: String
    public var notes: String?
    /// The words of the transcript this task came from.
    public var sourceText: String
    public var deadline: Sourced<Deadline>?
    public var recurrence: Sourced<RecurrenceRule>?
    /// Nothing was said about repetition (we show "one-off unless you say otherwise").
    public var recurrenceUnspecified = true
    public var people: [Sourced<String>] = []
    public var purchase: Sourced<Purchase>?
    public var constraints: [String] = []
    public var clarifications: [Clarification] = []
    // Filled by the decision model (always AI_SUGGESTED unless the user edits them).
    public var category: Sourced<Category>?
    public var urgency: Sourced<Urgency>?
    public var reminder: ReminderPolicy?
    public var needsClarification: Bool
    /// Set when several spoken items were grouped into one list slip (e.g. shopping).
    public var checklist: [CheckItem] = []
    /// Alert style the user asked for out loud ("set an alarm").
    public var alert: AlertStyle?

    public var id: String { localId }

    public init(localId: String, title: String, notes: String? = nil, sourceText: String, deadline: Sourced<Deadline>? = nil,
                recurrence: Sourced<RecurrenceRule>? = nil, recurrenceUnspecified: Bool = true, people: [Sourced<String>] = [],
                purchase: Sourced<Purchase>? = nil, constraints: [String] = [], clarifications: [Clarification] = [],
                needsClarification: Bool? = nil) {
        self.localId = localId; self.title = title; self.notes = notes; self.sourceText = sourceText
        self.deadline = deadline; self.recurrence = recurrence; self.recurrenceUnspecified = recurrenceUnspecified
        self.people = people; self.purchase = purchase; self.constraints = constraints; self.clarifications = clarifications
        self.needsClarification = needsClarification ?? !clarifications.isEmpty
    }
}

public enum ExtractorKind: String, Codable, Sendable { case LOCAL_LLM, RULES }

public struct ExtractorInfo: Codable, Hashable, Sendable {
    public var kind: ExtractorKind
    public var label: String
    public init(_ kind: ExtractorKind, _ label: String) { self.kind = kind; self.label = label }
}

public struct ExtractionResult: Codable, Hashable, With, Sendable {
    public var transcript: String
    public var tasks: [DraftTask]
    public var extractor: ExtractorInfo
    public var warnings: [String]
    public init(transcript: String, tasks: [DraftTask], extractor: ExtractorInfo, warnings: [String] = []) {
        self.transcript = transcript; self.tasks = tasks; self.extractor = extractor; self.warnings = warnings
    }
}

public struct ExtractionContext: Sendable {
    public let now: Instant, zone: ZoneId
    public init(now: Instant, zone: ZoneId) { self.now = now; self.zone = zone }
}

public protocol TaskExtractor: Sendable {
    var info: ExtractorInfo { get }
    func extract(_ transcript: String, _ ctx: ExtractionContext) async throws -> ExtractionResult
}

// Port of core/agent/Job.kt.

public enum JobState: String, Codable, Sendable {
    case QUEUED, WORKING, NEEDS_INPUT, COMPLETED, FAILED, CANCELLED
    public var isTerminal: Bool { self == .COMPLETED || self == .FAILED || self == .CANCELLED }
}

/// What the task must achieve for the job to count as done – decides the evidence the verifier needs.
public enum OutcomeKind: String, Codable, Sendable { case RESEARCH_PLAN, SEND_MESSAGE, CALENDAR_EVENT, PURCHASE, GENERIC }

public enum StepKind: String, Codable, Sendable { case INFO, TOOL, RESULT, BLOCKER, ERROR, USER }

public struct JobStep: Codable, Hashable, Sendable {
    public let atEpochMs: Int64, kind: StepKind, text: String
    public init(_ atEpochMs: Int64, _ kind: StepKind, _ text: String) { self.atEpochMs = atEpochMs; self.kind = kind; self.text = text }
}

public enum PendingInput: Codable, Hashable, Sendable {
    case question(toolCallId: String, question: String)
    case approval(toolCallId: String, actionKey: String, card: ApprovalCard, reason: String)
    /// An external action whose result is unknown and could not be reconciled automatically.
    case confirmOutcome(toolCallId: String, actionKey: String, question: String)
}

public struct Artifact: Codable, Hashable, Sendable {
    public let title: String, content: String, links: [String]
    public init(title: String, content: String, links: [String] = []) { self.title = title; self.content = content; self.links = links }
}

public struct JobResult: Codable, Hashable, Sendable {
    public let summary: String, verified: Bool, evidence: [String], artifacts: [Artifact]
    /// E.g. "Draft prepared – not sent", "Ordered – not yet delivered".
    public let statusNote: String?
    public init(summary: String, verified: Bool, evidence: [String], artifacts: [Artifact] = [], statusNote: String? = nil) {
        self.summary = summary; self.verified = verified; self.evidence = evidence; self.artifacts = artifacts; self.statusNote = statusNote
    }
}

public struct AgentJob: Codable, Hashable, With, Identifiable, Sendable {
    public var id: String, taskId: String, occurrenceId: String, taskTitle: String, taskBrief: String
    public var outcome: OutcomeKind
    public var providerId: String
    public var state = JobState.QUEUED
    public var steps: [JobStep] = []
    public var conversation: [ChatItem] = []
    public var pending: PendingInput?
    /// User decisions on approval cards, keyed by action idempotency key.
    public var approvals: [String: Bool] = [:]
    /// User answers to ask_user calls, keyed by tool-call id.
    public var answers: [String: String] = [:]
    public var result: JobResult?
    public var failure: String?
    public var turns = 0
    public var containerId: String?
    /// Source links returned by provider-native web search.
    public var sources: [String] = []
    public var inputTokens: Int64 = 0
    public var outputTokens: Int64 = 0
    public var createdAtEpochMs: Int64
    public var updatedAtEpochMs: Int64
    public var version: Int64 = 0

    public init(id: String, taskId: String, occurrenceId: String, taskTitle: String, taskBrief: String, outcome: OutcomeKind, providerId: String,
                createdAtEpochMs: Int64, updatedAtEpochMs: Int64) {
        self.id = id; self.taskId = taskId; self.occurrenceId = occurrenceId; self.taskTitle = taskTitle; self.taskBrief = taskBrief
        self.outcome = outcome; self.providerId = providerId; self.createdAtEpochMs = createdAtEpochMs; self.updatedAtEpochMs = updatedAtEpochMs
    }
}

public enum ActionStatus: String, Codable, Sendable { case PENDING, SUCCEEDED, FAILED, UNKNOWN }

public enum EvidenceKind: String, Codable, Sendable {
    case RESEARCH, CALENDAR_EVENT_VERIFIED, MESSAGE_SENT_CONFIRMED, MESSAGE_SENT_USER_CONFIRMED, MESSAGE_DRAFT, ORDER_PREPARED, ORDER_CONFIRMED_BY_USER
}

/// One external side effect, recorded *before* it is attempted (write-ahead) so retries never repeat it blindly.
public struct ActionRecord: Codable, Hashable, With, Sendable {
    public var key: String, jobId: String, tool: String, argumentsJson: String
    public var status: ActionStatus
    public var resultJson: String?
    /// External reference returned by the service (event id, message id, order number).
    public var externalRef: String?
    public var evidenceKind: EvidenceKind?
    /// For actions handed to the user: evidence recorded once they confirm.
    public var confirmEvidence: EvidenceKind?
    public var createdAtEpochMs: Int64
    public var updatedAtEpochMs: Int64

    public init(key: String, jobId: String, tool: String, argumentsJson: String, status: ActionStatus, createdAtEpochMs: Int64, updatedAtEpochMs: Int64) {
        self.key = key; self.jobId = jobId; self.tool = tool; self.argumentsJson = argumentsJson; self.status = status
        self.createdAtEpochMs = createdAtEpochMs; self.updatedAtEpochMs = updatedAtEpochMs
    }
}

public protocol JobStore {
    func load(_ id: String) async throws -> AgentJob?
    /// Optimistic concurrency: fails if the stored version differs from job.version - 1.
    func save(_ job: AgentJob) async throws
    func ledger(_ key: String) async throws -> ActionRecord?
    func putLedger(_ record: ActionRecord) async throws
    func ledgerForJob(_ jobId: String) async throws -> [ActionRecord]
    func successfulPurchases() async throws -> [ActionRecord]
}

public struct ConcurrentModification: Error, CustomStringConvertible {
    public let description: String
    public init(_ message: String) { description = message }
}

public actor InMemoryJobStore: JobStore {
    private var jobs = [String: AgentJob]()
    private var records = [ActionRecord]()
    public init() {}
    public func load(_ id: String) -> AgentJob? { jobs[id] }
    public func save(_ job: AgentJob) throws {
        if let cur = jobs[job.id], cur.version != job.version - 1 {
            throw ConcurrentModification("job \(job.id): stored v\(cur.version), writing v\(job.version)")
        }
        jobs[job.id] = job
    }
    public func ledger(_ key: String) -> ActionRecord? { records.first { $0.key == key } }
    public func putLedger(_ record: ActionRecord) {
        if let i = records.firstIndex(where: { $0.key == record.key }) { records[i] = record } else { records.append(record) }
    }
    public func ledgerForJob(_ jobId: String) -> [ActionRecord] { records.filter { $0.jobId == jobId } }
    public func successfulPurchases() -> [ActionRecord] { records.filter { $0.tool == "checkout_order" && $0.status == .SUCCEEDED } }
}

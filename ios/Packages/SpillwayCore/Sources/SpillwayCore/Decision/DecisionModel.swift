// Port of core/decision/DecisionModel.kt and LinearDecisionClassifier.kt.
// The trainer (DecisionTrainer.kt) is not ported: both apps ship the same weights file, produced by the Android build.
import Foundation

/// Role 3: the small decision model. Separate from `GenerativeLlm` by design.
public protocol DecisionModel: Sendable {
    var info: EngineInfo { get }
    /// Human-readable provenance shown in Settings (e.g. that this is a fallback for Laya).
    var disclosure: String { get }
    func decide(_ input: DecisionInput) -> Decision
}

public enum RecurrenceHint: String, Codable, Sendable { case ONE_OFF, OFTEN_RECURRING }

public struct DecisionInput: Hashable, Sendable {
    public var title: String
    public var sourceText: String
    public var deadlineDaysAway: Int?
    public var hasTime = false
    public var partOfDay = false
    public var isRecurring = false
    public var hasAmount = false
    public var hasNamedMerchant = false
    public var hasPeople = false
    public var openQuestions = 0
    public init(title: String, sourceText: String, deadlineDaysAway: Int? = nil, hasTime: Bool = false, partOfDay: Bool = false, isRecurring: Bool = false,
                hasAmount: Bool = false, hasNamedMerchant: Bool = false, hasPeople: Bool = false, openQuestions: Int = 0) {
        self.title = title; self.sourceText = sourceText; self.deadlineDaysAway = deadlineDaysAway; self.hasTime = hasTime; self.partOfDay = partOfDay
        self.isRecurring = isRecurring; self.hasAmount = hasAmount; self.hasNamedMerchant = hasNamedMerchant; self.hasPeople = hasPeople; self.openQuestions = openQuestions
    }
}

public struct Scored<T: Hashable & Sendable>: Hashable, Sendable {
    public let value: T, confidence: Float
    public init(_ value: T, _ confidence: Float) { self.value = value; self.confidence = confidence }
}

public struct Decision: Hashable, Sendable {
    public let category: Scored<Category>
    public let urgency: Scored<Urgency>
    /// A *suggestion* only – recurrence is never applied unless the user said so or accepts it.
    public let recurrenceHint: Scored<RecurrenceHint>
    public let reminderPreset: Scored<ReminderPreset>
    public let needsClarification: Scored<Bool>
}

/// Hashed bag-of-n-grams + structural features. Must stay byte-for-byte equal to the Android trainer's features.
public enum DecisionFeatures {
    public static let dim = 4096
    static let notWord = Rx("[^\\p{L}\\p{N}€$£ ]")
    static let notLetter = Rx("[^a-z']+")

    public static func tokens(_ input: DecisionInput) -> [String] {
        let words = notWord.replace((input.title + " " + input.sourceText).lowercased(), " ").split(separator: " ").map(String.init).filter { !$0.isBlank }
        var out = words.map { "w:\($0)" }
        for (a, b) in zip(words, words.dropFirst()) { out.append("b:\(a) \(b)") }
        if let first = notLetter.split(input.title.lowercased()).first(where: { !$0.isEmpty }) { out.append("v:\(first)") }
        switch input.deadlineDaysAway {
        case nil: out.append("s:no_deadline")
        case 0?: out.append("s:dl_today")
        case 1?: out.append("s:dl_tomorrow")
        case (2...3)?: out.append("s:dl_2_3")
        case (4...7)?: out.append("s:dl_week")
        default: out.append("s:dl_far")
        }
        if input.hasTime { out.append("s:has_time") }
        if input.partOfDay { out.append("s:part_of_day") }
        if input.isRecurring { out.append("s:recurring") }
        if input.hasAmount { out.append("s:amount") }
        if input.hasNamedMerchant { out.append("s:merchant") }
        if input.hasPeople { out.append("s:people") }
        out.append("s:q_\(min(input.openQuestions, 3))")
        out.append("bias")
        return out
    }

    /// FNV-1a over UTF-8 with 32-bit wrap-around, as on the JVM.
    public static func hash(_ token: String) -> Int {
        var h: UInt32 = 0x811c9dc5
        for b in token.utf8 { h = (h ^ UInt32(b)) &* 0x01000193 }
        return Int(h & 0x7fffffff) % dim
    }

    public static func vector(_ input: DecisionInput) -> [Int] {
        var seen = Set<Int>()
        return tokens(input).map(hash).filter { seen.insert($0).inserted }
    }
}

/// One softmax head: weights[class][feature], little-endian floats in base64.
public struct Head: Codable, Hashable, Sendable {
    public let labels: [String]
    public let weightsB64: String

    func decodeWeights() throws -> [[Float]] {
        guard let data = Data(base64Encoded: weightsB64), data.count == labels.count * DecisionFeatures.dim * 4 else {
            throw ModelUnavailableError(state: "corrupt", "The built-in classifier's weights are damaged")
        }
        let bytes = [UInt8](data)
        return (0..<labels.count).map { c in
            (0..<DecisionFeatures.dim).map { f in
                let i = (c * DecisionFeatures.dim + f) * 4
                return Float(bitPattern: UInt32(bytes[i]) | UInt32(bytes[i + 1]) << 8 | UInt32(bytes[i + 2]) << 16 | UInt32(bytes[i + 3]) << 24)
            }
        }
    }
}

public struct DecisionWeights: Codable, Hashable, Sendable {
    public let version: String
    public let trainedOn: String
    public let heads: [String: Head]
}

/// The shipped decision model: a multinomial logistic-regression classifier over hashed n-grams (~300 KB),
/// trained on templated examples. Runs in microseconds on any device.
/// It is the explicitly-labelled fallback for the Laya decision model.
public struct LinearDecisionClassifier: DecisionModel {
    public let info: EngineInfo
    public let disclosure: String
    let heads: [String: (labels: [String], weights: [[Float]])]

    public init(_ weights: DecisionWeights) throws {
        info = EngineInfo("decision-linear-\(weights.version)", "Built-in task classifier \(weights.version)", .DECISION_CLASSIFIER, "builtin")
        disclosure = "Built-in lightweight classifier (logistic regression on word features, trained on \(weights.trainedOn)). " +
            "Fallback for the Laya decision model, which could not be verified to run on iPhone in this build."
        var decoded = [String: (labels: [String], weights: [[Float]])]()
        for name in ["category", "urgency", "recurrence", "preset", "clarify"] {
            guard let h = weights.heads[name], !h.labels.isEmpty else { throw ModelUnavailableError(state: "corrupt", "The built-in classifier is missing its \(name) part") }
            decoded[name] = (h.labels, try h.decodeWeights())
        }
        heads = decoded
    }

    public init(json: Data) throws { try self.init(try JSONDecoder().decode(DecisionWeights.self, from: json)) }

    /// Loads the weights bundled with the package.
    public static func bundled() throws -> LinearDecisionClassifier {
        guard let url = Bundle.module.url(forResource: "decision-model-v1", withExtension: "json") else {
            throw ModelUnavailableError(state: "missing", "The built-in classifier's weights are missing from the app")
        }
        return try LinearDecisionClassifier(json: try Data(contentsOf: url))
    }

    func predict(_ name: String, _ f: [Int]) -> (label: String, confidence: Float) {
        let h = heads[name]! // every head is checked in init
        let logits = h.weights.map { row in f.reduce(0.0) { $0 + Double(row[$1]) } }
        let top = logits.max()!, exps = logits.map { exp($0 - top) }
        let best = logits.firstIndex(of: top)!
        return (h.labels[best], Float(exps[best] / exps.reduce(0, +)))
    }

    public func decide(_ input: DecisionInput) -> Decision {
        let f = DecisionFeatures.vector(input)
        let category = predict("category", f), urgency = predict("urgency", f), recurrence = predict("recurrence", f)
        let preset = predict("preset", f), clarify = predict("clarify", f)
        return Decision(
            category: Scored(Category(rawValue: category.label) ?? .OTHER, category.confidence),
            urgency: Scored(Urgency(rawValue: urgency.label) ?? .NORMAL, urgency.confidence),
            recurrenceHint: Scored(RecurrenceHint(rawValue: recurrence.label) ?? .ONE_OFF, recurrence.confidence),
            reminderPreset: Scored(ReminderPreset(rawValue: preset.label) ?? .DAILY, preset.confidence),
            // Deterministic open questions always win over the model.
            needsClarification: input.openQuestions > 0 ? Scored(true, 1) : Scored(clarify.label == "true", clarify.confidence)
        )
    }
}

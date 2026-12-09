// Port of core/capture/CapturePipeline.kt.
import Foundation

/// A model that is loaded only while a stage needs it. `acquire` loads it (or says why it cannot: not installed,
/// unsupported, failed to load); `release` frees its memory before the next stage starts.
public struct ModelSlot<T> {
    public let acquire: () async -> Acquired<T>
    public let release: () async -> Void
    public init(acquire: @escaping () async -> Acquired<T>, release: @escaping () async -> Void = {}) { self.acquire = acquire; self.release = release }
}

public enum Acquired<T> {
    case ready(T)
    case unavailable(state: String, reason: String)
}

public enum Stage: String, Sendable { case TRANSCRIBING, EXTRACTING, DECIDING, DONE }

public struct StageReport: Hashable, Sendable {
    public let stage: Stage, engine: String, ms: Int64, note: String?, stats: InferenceStats?
    public init(_ stage: Stage, _ engine: String, _ ms: Int64, note: String? = nil, stats: InferenceStats? = nil) {
        self.stage = stage; self.engine = engine; self.ms = ms; self.note = note; self.stats = stats
    }
}

public struct CaptureOutcome: Hashable, Sendable {
    public let transcript: String
    public let extraction: ExtractionResult
    public let reports: [StageReport]
    /// Shown to the user when something fell back (e.g. "On-device AI not installed – used the basic parser").
    public let notices: [String]
    public let decisionEngine: EngineInfo?
}

/// Speech → tasks, strictly one model at a time (phones cannot hold Whisper and a 1.7B LLM together
/// comfortably next to the UI). Every fallback is reported, never hidden.
public struct CapturePipeline {
    let stt: ModelSlot<any SpeechToText>?
    let llmExtractor: ModelSlot<any TaskExtractor>?
    let decision: ModelSlot<any DecisionModel>?
    let engine: ReminderEngine
    let clock: () -> Int64
    let rules: RuleBasedExtractor
    /// Group plain "buy X" items into one shopping slip with a checklist.
    let groupShopping: Bool
    let newId: () -> String

    public init(stt: ModelSlot<any SpeechToText>?, llmExtractor: ModelSlot<any TaskExtractor>?, decision: ModelSlot<any DecisionModel>?, engine: ReminderEngine,
                clock: @escaping () -> Int64 = { Instant.now().epochMilli }, rules: RuleBasedExtractor = RuleBasedExtractor(), groupShopping: Bool = true,
                newId: @escaping () -> String = { UUID().uuidString.lowercased() }) {
        self.stt = stt; self.llmExtractor = llmExtractor; self.decision = decision; self.engine = engine
        self.clock = clock; self.rules = rules; self.groupShopping = groupShopping; self.newId = newId
    }

    public enum TranscribeResult {
        case text(String, StageReport)
        case noModel(String)
    }

    public func transcribe(_ pcm16k: [Float], languageHint: String? = nil, onStage: (Stage) -> Void = { _ in }) async throws -> TranscribeResult {
        onStage(.TRANSCRIBING)
        guard let slot = stt else { return .noModel("No speech model is set up. Type your thoughts instead, or install one in Models.") }
        let t0 = clock()
        switch await slot.acquire() {
        case .unavailable(let state, let reason):
            await slot.release()
            return .noModel("Speech model \(state): \(reason)")
        case .ready(let model):
            do {
                let r = try await model.transcribe(pcm16k, languageHint: languageHint)
                await slot.release()
                return .text(r.text.trimmed, StageReport(.TRANSCRIBING, model.info.displayName, clock() - t0, stats: r.stats))
            } catch {
                await slot.release()
                throw error
            }
        }
    }

    /// Transcript (spoken or typed, possibly edited) → editable draft cards.
    public func extract(_ transcript: String, _ ctx: ExtractionContext, onStage: (Stage) -> Void = { _ in }) async -> CaptureOutcome {
        var notices = [String](), reports = [StageReport]()
        onStage(.EXTRACTING)
        var t0 = clock()
        var extraction: ExtractionResult
        if let slot = llmExtractor {
            switch await slot.acquire() {
            case .unavailable(let state, let reason):
                notices.append("On-device AI \(state) (\(reason)) – tasks were split by the basic parser.")
                extraction = await rules.extract(transcript, ctx)
            case .ready(let model):
                do { extraction = try await model.extract(transcript, ctx) } catch {
                    notices.append("On-device AI failed (\(error)) – tasks were split by the basic parser.")
                    extraction = await rules.extract(transcript, ctx)
                }
            }
            await slot.release()
        } else {
            notices.append("On-device AI is off – tasks were split by the basic parser.")
            extraction = await rules.extract(transcript, ctx)
        }
        notices += extraction.warnings
        reports.append(StageReport(.EXTRACTING, extraction.extractor.label, clock() - t0))

        onStage(.DECIDING)
        t0 = clock()
        var decisionInfo: EngineInfo?
        var decided: [DraftTask]?
        if let slot = decision {
            switch await slot.acquire() {
            case .unavailable(let state, _): notices.append("Decision model \(state) – categories and reminder suggestions use defaults.")
            case .ready(let model):
                decisionInfo = model.info
                decided = extraction.tasks.map { applyDecision($0, model, ctx) }
            }
            await slot.release()
        }
        // What was said out loud ("urgent", "set an alarm") beats the model's guess.
        let cued = (decided ?? extraction.tasks.map { d in d.with { $0.reminder = engine.defaultPolicy(d.deadline?.value, ctx.now, ctx.zone) } }).map(SpokenCues.apply)
        let final = groupShopping ? ShoppingGrouper.group(cued, newId) : cued
        if final.count < cued.count { notices.append("Grouped \(cued.count - final.count + final.filter { !$0.checklist.isEmpty }.count) items into a shopping list.") }
        reports.append(StageReport(.DECIDING, decisionInfo?.displayName ?? "Defaults", clock() - t0))
        onStage(.DONE)
        var seen = Set<String>()
        return CaptureOutcome(transcript: transcript, extraction: extraction.with { $0.tasks = final }, reports: reports,
                              notices: notices.filter { seen.insert($0).inserted }, decisionEngine: decisionInfo)
    }

    private func applyDecision(_ d: DraftTask, _ model: any DecisionModel, _ ctx: ExtractionContext) -> DraftTask {
        let today = ctx.now.atZone(ctx.zone).toLocalDate(), dl = d.deadline?.value
        let dec = model.decide(DecisionInput(
            title: d.title, sourceText: d.sourceText, deadlineDaysAway: dl.map { today.daysUntil($0.date) },
            hasTime: dl?.time != nil, partOfDay: dl?.notBefore != nil, isRecurring: d.recurrence != nil,
            hasAmount: d.purchase?.value.unitPrice != nil, hasNamedMerchant: d.purchase?.value.merchant != nil,
            hasPeople: !d.people.isEmpty, openQuestions: d.clarifications.count))
        let preset = dec.reminderPreset
        return d.with {
            $0.category = Sourced(dec.category.value, .AI_SUGGESTED, "confidence \(Int(dec.category.confidence * 100))%")
            $0.urgency = Sourced(dec.urgency.value, .AI_SUGGESTED, "confidence \(Int(dec.urgency.confidence * 100))%")
            // A suggested reminder interval only replaces the default when the model is reasonably sure.
            $0.reminder = preset.confidence >= 0.6 && preset.value != .CUSTOM
                ? ReminderPolicy(interval: preset.value.defaultInterval, preset: preset.value, provenance: .AI_SUGGESTED)
                : engine.defaultPolicy(dl, ctx.now, ctx.zone)
            $0.needsClarification = !d.clarifications.isEmpty || (dec.needsClarification.value && dec.needsClarification.confidence >= 0.7)
        }
    }
}

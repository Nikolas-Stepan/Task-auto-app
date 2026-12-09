// Port of core/automation/MessageDrafter.kt.
import Foundation

/// Prepares the text of a message for "text/email X about Y" slips with the ON-DEVICE model only. The draft is
/// stored on the slip; nothing is ever sent from here – the user opens their own messaging app to send it.
public struct MessageDrafter {
    let llm: any GenerativeLlm
    public init(_ llm: any GenerativeLlm) { self.llm = llm }

    static let tail = "\\s+(.+?)(?:\\s+(?:about|that|to say|saying|re|regarding|asking)\\s+(.+))?$"
    static let sms = Rx("^(?:text|sms|send (?:a )?text to|whatsapp|message|send (?:a )?message to)" + tail, ignoreCase: true)
    static let email = Rx("^(?:email|e-mail|mail|send (?:an )?email to|write (?:an email )?to|reply to)" + tail, ignoreCase: true)
    static let think = Rx("(?s)<think>.*?</think>")

    public struct Target: Hashable, Sendable { public let channel: DraftChannel, recipient: String, topic: String? }

    /// Which slips get a draft: a message to someone, said as such.
    public static func targetOf(_ task: SlipTask) -> Target? {
        if task.preparedDraft != nil || !task.checklist.isEmpty { return nil }
        let t = task.title.trimmed.trimEnd([".", "!"]), l = t.lowercased()
        func target(_ m: Rx.Match, _ channel: DraftChannel) -> Target {
            let topic = m.groupValues[2].trimmed
            return Target(channel: channel, recipient: m.groupValues[1].trimmed, topic: topic.isEmpty ? nil : topic)
        }
        if let m = email.matchEntire(t) { return target(m, .EMAIL) }
        if let m = sms.matchEntire(t) {
            return target(m, ["text", "sms", "send a text", "send text"].contains(where: l.hasPrefix) ? .SMS : .MESSAGE)
        }
        return nil
    }

    public static func prompt(_ task: SlipTask, _ target: Target) -> String {
        let kind = target.channel == .EMAIL ? "a short, friendly email (no subject line)" : "a short text message (1–3 sentences)"
        var user = "Write \(kind) to \(target.recipient)"
        if let topic = target.topic { user += " about: \(topic)" }
        user += ".\nTask as the user said it: \"\(task.title)\"\n"
        if let notes = task.notes, !notes.isBlank { user += "Notes: \(notes)\n" }
        user += "Write only the message text, in the user's voice, first person. Do not invent facts, dates, amounts or promises. "
        user += "If a detail is unknown, leave a short [bracketed gap]. No sign-off name.\n/no_think"
        return "<|im_start|>system\nYou draft personal messages for the user to review and send themselves.<|im_end|>\n" +
            "<|im_start|>user\n\(user)<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n"
    }

    /// Trims model chatter; nil when nothing usable came back.
    public static func clean(_ raw: String) -> String? {
        var s = think.replace(raw, "")
        if let end = s.range(of: "<|im_end|>") { s = String(s[..<end.lowerBound]) }
        s = s.trimmed.trimmingCharacters(in: CharacterSet(charactersIn: "\"")).trimmed
        return (3...1200).contains(s.utf16Length) ? s : nil
    }

    public func draft(_ task: SlipTask) async throws -> PreparedDraft? {
        guard let target = Self.targetOf(task) else { return nil }
        let out = try await llm.generate(Self.prompt(task, target), GenerationParams(maxTokens: 220, temperature: 0.4, stop: ["<|im_end|>"]))
        guard let body = Self.clean(out.text) else { return nil }
        return PreparedDraft(channel: target.channel, recipient: target.recipient, body: body, engine: llm.info.displayName)
    }
}

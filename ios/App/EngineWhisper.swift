import Foundation
import SpillwayCore
import SpillwayWhisper

/// whisper.cpp behind the core's `SpeechToText` role. Transcription runs off the main thread.
final class WhisperStt: SpeechToText, @unchecked Sendable {
    let info: EngineInfo
    private let engine: WhisperEngine
    private let prompt: String?
    private let queue = DispatchQueue(label: "app.spillway.whisper")

    init(path: String, spec: ModelSpec, vocabularyHint: String?) throws {
        engine = try WhisperEngine(path: path)
        prompt = vocabularyHint
        info = EngineInfo("whisper.cpp", spec.displayName, .WHISPER_CPP, spec.id)
    }

    func transcribe(_ pcm16k: [Float], languageHint: String?) async throws -> Transcription {
        try await withCheckedThrowingContinuation { done in
            queue.async { [engine, prompt] in
                let started = Date()
                do {
                    // "en-GB" → "en": whisper takes the bare language code.
                    let out = try engine.transcribe(samples: pcm16k, language: languageHint.map { String($0.prefix(2)).lowercased() }, prompt: prompt)
                    var stats = InferenceStats()
                    stats.generateMs = Int64(Date().timeIntervalSince(started) * 1000)
                    stats.audioMs = Int64(pcm16k.count) * 1000 / 16000
                    done.resume(returning: Transcription(text: out.text, language: out.language, stats: stats))
                } catch { done.resume(throwing: error) }
            }
        }
    }
}

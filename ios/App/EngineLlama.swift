import Foundation
import SpillwayCore
import SpillwayLlama

/// llama.cpp behind the core's `GenerativeLlm` role. Generation runs off the main thread.
final class LlamaLlm: GenerativeLlm, @unchecked Sendable {
    let info: EngineInfo
    private let engine: LlamaEngine
    private let queue = DispatchQueue(label: "app.spillway.llama")

    init(path: String, spec: ModelSpec) throws {
        engine = try LlamaEngine(path: path)
        info = EngineInfo("llama.cpp", spec.displayName, .LLAMA_CPP, spec.id)
    }

    func generate(_ prompt: String, _ params: GenerationParams) async throws -> Generation {
        try await withCheckedThrowingContinuation { done in
            queue.async { [engine] in
                let started = Date()
                do {
                    let text = try engine.generate(prompt: prompt, maxTokens: params.maxTokens, temperature: params.temperature, grammar: params.grammar,
                                                   seed: UInt32(truncatingIfNeeded: params.seed), stops: params.stop)
                    var stats = InferenceStats()
                    stats.generateMs = Int64(Date().timeIntervalSince(started) * 1000)
                    done.resume(returning: Generation(text, stats))
                } catch { done.resume(throwing: error) }
            }
        }
    }
}

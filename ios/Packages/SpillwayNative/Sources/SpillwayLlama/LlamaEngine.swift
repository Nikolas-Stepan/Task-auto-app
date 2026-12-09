import Foundation
// Implementation-only: llama and whisper each ship their own copy of the ggml headers, and a module that
// sees both fails to compile. Nothing from the C API appears in the public interface.
@_implementationOnly import llama

public struct NativeEngineError: Error, CustomStringConvertible {
    public let description: String
    public init(_ message: String) { description = message }
}

/// One loaded GGUF model. Calls are synchronous and must come from one thread at a time
/// (the app serialises them); `cancel()` may be called from any thread.
/// API usage follows examples/llama.swiftui at llama.cpp b13132.
public final class LlamaEngine {
    private let model: OpaquePointer
    private let context: OpaquePointer
    private let vocab: OpaquePointer
    private let batch: OpaquePointer
    private let cancelLock = NSLock()
    private var cancelled = false

    public init(path: String, contextTokens: Int = 4096, threads: Int? = nil) throws {
        llama_backend_init()
        var modelParams = llama_model_default_params()
        #if targetEnvironment(simulator)
        modelParams.n_gpu_layers = 0 // no usable Metal in the Simulator
        #endif
        guard let model = llama_model_load_from_file(path, modelParams) else { throw NativeEngineError("Could not load the model file") }
        let n = Int32(threads ?? max(2, min(4, ProcessInfo.processInfo.processorCount / 2)))
        var ctxParams = llama_context_default_params()
        ctxParams.n_ctx = UInt32(contextTokens)
        ctxParams.n_threads = n
        ctxParams.n_threads_batch = n
        guard let context = llama_init_from_model(model, ctxParams) else {
            llama_model_free(model)
            throw NativeEngineError("Could not start the model (not enough memory?)")
        }
        self.model = model; self.context = context
        vocab = llama_model_get_vocab(model)
        batch = llama_batch_ext_init(context)
    }

    deinit {
        llama_batch_ext_free(batch)
        llama_free(context)
        llama_model_free(model)
    }

    public var describe: String {
        var buffer = [CChar](repeating: 0, count: 256)
        llama_model_desc(model, &buffer, 256)
        return String(cString: buffer)
    }

    public func cancel() { cancelLock.lock(); cancelled = true; cancelLock.unlock() }
    private func takeCancel() -> Bool { cancelLock.lock(); defer { cancelLock.unlock() }; return cancelled }

    /// Generates until end-of-text, a stop string, `maxTokens`, or `cancel()`.
    /// A grammar that does not parse is an error, never silently ignored.
    public func generate(prompt: String, maxTokens: Int = 768, temperature: Float = 0.1, grammar: String? = nil,
                         seed: UInt32 = 42, stops: [String] = []) throws -> String {
        cancelLock.lock(); cancelled = false; cancelLock.unlock()

        let chain = llama_sampler_chain_init(llama_sampler_chain_default_params())!
        defer { llama_sampler_free(chain) }
        if let grammar {
            guard let g = llama_sampler_init_grammar(vocab, grammar, "root") else { throw NativeEngineError("The output grammar is invalid") }
            llama_sampler_chain_add(chain, g)
        }
        if temperature > 0 {
            llama_sampler_chain_add(chain, llama_sampler_init_temp(temperature))
            llama_sampler_chain_add(chain, llama_sampler_init_dist(seed))
        } else {
            llama_sampler_chain_add(chain, llama_sampler_init_greedy())
        }

        let tokens = tokenize(prompt)
        guard !tokens.isEmpty else { throw NativeEngineError("The prompt could not be tokenised") }
        guard tokens.count + maxTokens <= Int(llama_n_ctx(context)) else { throw NativeEngineError("The text is too long for this model") }

        llama_memory_clear(llama_get_memory(context), true)
        llama_batch_ext_clear(batch)
        for (i, token) in tokens.enumerated() { add(token, at: Int32(i), logits: i == tokens.count - 1) }
        guard llama_process(context, LLAMA_PROCESS_TYPE_DECODE, batch) == 0 else { throw NativeEngineError("The model failed on the prompt") }

        var bytes = [UInt8](), position = Int32(tokens.count)
        for _ in 0..<maxTokens {
            if takeCancel() { throw CancellationError() }
            let token = llama_sampler_sample(chain, context, -1)
            if llama_vocab_is_eog(vocab, token) { break }
            bytes.append(contentsOf: piece(token))
            let text = String(decoding: bytes, as: UTF8.self)
            if let stop = stops.first(where: { !$0.isEmpty && text.hasSuffix($0) }) { return String(text.dropLast(stop.count)) }
            llama_batch_ext_clear(batch)
            add(token, at: position, logits: true)
            position += 1
            guard llama_process(context, LLAMA_PROCESS_TYPE_DECODE, batch) == 0 else { throw NativeEngineError("The model failed while writing") }
        }
        return String(decoding: bytes, as: UTF8.self)
    }

    private func add(_ token: llama_token, at pos: llama_pos, logits: Bool) {
        let idx = llama_batch_ext_add_token(batch, 0, token)
        guard idx >= 0 else { return }
        var p = pos
        llama_batch_ext_set_pos(batch, idx, &p)
        llama_batch_ext_set_output_logits(batch, idx, logits)
    }

    private func tokenize(_ text: String) -> [llama_token] {
        let capacity = text.utf8.count + 2
        var tokens = [llama_token](repeating: 0, count: capacity)
        // parse_special = true: the ChatML markers in the prompt must become their control tokens.
        let count = llama_tokenize(vocab, text, Int32(text.utf8.count), &tokens, Int32(capacity), true, true)
        return count > 0 ? Array(tokens.prefix(Int(count))) : []
    }

    private func piece(_ token: llama_token) -> [UInt8] {
        var buffer = [CChar](repeating: 0, count: 16)
        var n = llama_token_to_piece(vocab, token, &buffer, 16, 0, false)
        if n < 0 {
            buffer = [CChar](repeating: 0, count: Int(-n))
            n = llama_token_to_piece(vocab, token, &buffer, -n, 0, false)
        }
        return buffer.prefix(Int(max(n, 0))).map { UInt8(bitPattern: $0) }
    }
}

import Foundation
// Implementation-only: llama and whisper each ship their own copy of the ggml headers, and a module that
// sees both fails to compile. Nothing from the C API appears in the public interface.
@_implementationOnly import whisper

public struct WhisperEngineError: Error, CustomStringConvertible {
    public let description: String
    public init(_ message: String) { description = message }
}

/// One loaded Whisper model. Calls are synchronous and must come from one thread at a time.
/// API usage follows examples/whisper.swiftui at whisper.cpp b5907.
public final class WhisperEngine {
    private let context: OpaquePointer

    public init(path: String) throws {
        var params = whisper_context_default_params()
        #if targetEnvironment(simulator)
        params.use_gpu = false
        #else
        params.flash_attn = true
        #endif
        guard let context = whisper_init_from_file_with_params(path, params) else { throw WhisperEngineError("Could not load the speech model file") }
        self.context = context
    }

    deinit { whisper_free(context) }

    public static var systemInfo: String { String(cString: whisper_print_system_info()) }

    /// `samples` is 16 kHz mono. `language` nil lets the model detect it. `prompt` biases spelling (names, jargon).
    // shortcut: no mid-transcription cancel (recordings are capped at 10 minutes); add an abort callback if that hurts.
    public func transcribe(samples: [Float], language: String? = nil, prompt: String? = nil, threads: Int? = nil) throws -> (text: String, language: String?) {
        var params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY)
        let lang = strdup(language ?? "auto"), hint = prompt.flatMap { $0.isEmpty ? nil : strdup($0) }
        defer { free(lang); free(hint) }
        params.print_realtime = false; params.print_progress = false; params.print_timestamps = false; params.print_special = false
        params.translate = false; params.no_context = true; params.single_segment = false
        params.language = UnsafePointer(lang)
        params.detect_language = false
        params.initial_prompt = UnsafePointer(hint)
        params.n_threads = Int32(threads ?? max(2, min(4, ProcessInfo.processInfo.processorCount / 2)))
        let status = samples.withUnsafeBufferPointer { whisper_full(context, params, $0.baseAddress, Int32($0.count)) }
        guard status == 0 else { throw WhisperEngineError("Transcription failed") }
        var text = ""
        for i in 0..<whisper_full_n_segments(context) { text += String(cString: whisper_full_get_segment_text(context, i)) }
        let id = whisper_full_lang_id(context)
        return (text.trimmingCharacters(in: .whitespacesAndNewlines), id >= 0 ? String(cString: whisper_lang_str(id)) : nil)
    }
}

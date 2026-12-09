import XCTest
import SpillwayLlama
import SpillwayWhisper

/// Port of NativeBridgeTest.kt. Model files are produced or downloaded by CI and passed in through
/// TEST_RUNNER_ environment variables; without them the model tests skip (the link check still runs).
final class NativeEngineTests: XCTestCase {
    private func file(_ key: String) throws -> String {
        guard let path = ProcessInfo.processInfo.environment[key], FileManager.default.fileExists(atPath: path) else {
            throw XCTSkip("\(key) not provided")
        }
        return path
    }

    func testBothEnginesLinkIntoOneApp() {
        XCTAssertFalse(WhisperEngine.systemInfo.isEmpty)
    }

    func testTheGrammarForcesTheOutput() throws {
        let llm = try LlamaEngine(path: try file("SPILLWAY_TEST_GGUF"), contextTokens: 512)
        XCTAssertFalse(llm.describe.isEmpty)
        let out = try llm.generate(prompt: "<|im_start|>user\nSay something<|im_end|>\n<|im_start|>assistant\n", maxTokens: 8,
                                   temperature: 0.8, grammar: "root ::= \"yes\" | \"no\"")
        XCTAssertTrue(["yes", "no"].contains(out), "got \(out)")
    }

    func testErrorsAreExplicitAndCancellationKeepsTheModelUsable() throws {
        XCTAssertThrowsError(try LlamaEngine(path: "/nonexistent.gguf"))
        let llm = try LlamaEngine(path: try file("SPILLWAY_TEST_GGUF"), contextTokens: 512)
        XCTAssertThrowsError(try llm.generate(prompt: "hi", grammar: "root ::= ((("))
        XCTAssertThrowsError(try llm.generate(prompt: "hi", maxTokens: 4096))
        llm.cancel() // a cancel before a call must not poison the next one
        XCTAssertEqual(try llm.generate(prompt: "hi", maxTokens: 4, grammar: "root ::= \"ok\""), "ok")
    }

    func testWhisperTranscribes16kHzAudio() throws {
        let wav = try Data(contentsOf: URL(fileURLWithPath: try file("SPILLWAY_TEST_WAV")))
        // 16-bit mono PCM after the 44-byte header.
        let samples: [Float] = stride(from: 44, to: wav.count - 1, by: 2).map { Float(Int16(bitPattern: UInt16(wav[$0]) | UInt16(wav[$0 + 1]) << 8)) / 32768 }
        let stt = try WhisperEngine(path: try file("SPILLWAY_TEST_WHISPER"))
        let result = try stt.transcribe(samples: samples, language: "en")
        XCTAssertTrue(result.text.lowercased().contains("country"), "got \(result.text)")
    }
}

import AVFoundation
import Speech

/// Live dictation with the phone's own on-device recogniser. Audio never leaves the device: if on-device
/// recognition is not available for the language, dictation is refused and the user types instead.
@MainActor
final class Dictation: ObservableObject {
    @Published var partial = ""
    /// Input level 0…1 for the deck's meter.
    @Published var level: Float = 0

    private let engine = AVAudioEngine()
    private var request: SFSpeechAudioBufferRecognitionRequest?
    private var task: SFSpeechRecognitionTask?
    private var onDone: ((String, String?) -> Void)?

    private func recognizer(_ language: String?) -> SFSpeechRecognizer? {
        language.flatMap { SFSpeechRecognizer(locale: Locale(identifier: $0)) } ?? SFSpeechRecognizer()
    }

    /// nil when dictation can start; otherwise the plain reason it cannot.
    func unavailableReason(_ language: String?) -> String? {
        guard let r = recognizer(language), r.isAvailable else { return "Speech recognition isn't available on this iPhone right now. You can type instead." }
        return r.supportsOnDeviceRecognition ? nil
            : "This iPhone can't recognise that language without sending audio away, so Spillway won't. You can type instead, or add the language in Settings → General → Keyboard → Dictation."
    }

    /// Asks for the microphone and speech recognition. Returns false when either was refused.
    func requestPermissions() async -> Bool {
        guard await AVAudioApplication.requestRecordPermission() else { return false }
        return await withCheckedContinuation { done in
            SFSpeechRecognizer.requestAuthorization { done.resume(returning: $0 == .authorized) }
        }
    }

    /// `onDone` gets the final text and, when something went wrong, a message to show.
    func start(language: String?, onDone: @escaping (String, String?) -> Void) throws {
        cancel()
        guard let recognizer = recognizer(language) else { throw NSError(domain: "Dictation", code: 1) }
        let session = AVAudioSession.sharedInstance()
        try session.setCategory(.record, mode: .measurement, options: .duckOthers)
        try session.setActive(true, options: .notifyOthersOnDeactivation)

        let request = SFSpeechAudioBufferRecognitionRequest()
        request.shouldReportPartialResults = true
        request.requiresOnDeviceRecognition = true
        self.request = request
        self.onDone = onDone
        partial = ""

        let input = engine.inputNode
        input.removeTap(onBus: 0)
        input.installTap(onBus: 0, bufferSize: 1024, format: input.outputFormat(forBus: 0)) { [weak self] buffer, _ in
            request.append(buffer)
            guard let samples = buffer.floatChannelData?[0], buffer.frameLength > 0 else { return }
            var sum: Float = 0
            for i in 0..<Int(buffer.frameLength) { sum += samples[i] * samples[i] }
            let rms = (sum / Float(buffer.frameLength)).squareRoot()
            Task { @MainActor in self?.level = min(1, rms * 8) }
        }
        engine.prepare()
        try engine.start()

        task = recognizer.recognitionTask(with: request) { [weak self] result, error in
            let text = result?.bestTranscription.formattedString
            let finished = result?.isFinal == true || error != nil
            Task { @MainActor in
                guard let self else { return }
                if let text { self.partial = text }
                if finished { self.finishUp(error == nil || !self.partial.isEmpty ? nil : "Couldn't recognise that. Try again or type.") }
            }
        }
    }

    /// Stops listening; the final text arrives through `onDone`.
    func finish() {
        stopAudio()
        request?.endAudio()
        // The recogniser normally answers within a moment; if it stays silent, hand over what was heard.
        Task { [weak self] in
            try? await Task.sleep(nanoseconds: 2_000_000_000)
            self?.finishUp(nil)
        }
    }

    func cancel() {
        onDone = nil
        stopAudio()
        task?.cancel()
        task = nil; request = nil; partial = ""
    }

    private func finishUp(_ message: String?) {
        guard let done = onDone else { return }
        onDone = nil
        stopAudio()
        task = nil; request = nil
        done(partial, message)
    }

    private func stopAudio() {
        if engine.isRunning { engine.stop(); engine.inputNode.removeTap(onBus: 0) }
        level = 0
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }
}

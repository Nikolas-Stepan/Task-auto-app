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
    /// 16 kHz mono audio, collected only when a Whisper model will do the transcribing.
    private let samples = SampleBuffer()

    /// The recording made in Whisper mode; empties the buffer.
    func takeSamples() -> [Float] { samples.take() }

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
    func requestPermissions(speech: Bool = true) async -> Bool {
        guard await AVAudioApplication.requestRecordPermission() else { return false }
        guard speech else { return true }
        return await withCheckedContinuation { done in
            SFSpeechRecognizer.requestAuthorization { done.resume(returning: $0 == .authorized) }
        }
    }

    /// `onDone` gets the final text and, when something went wrong, a message to show.
    /// With `whisper` the audio is only collected (see `takeSamples`); nothing is recognised live.
    func start(language: String?, whisper: Bool = false, onDone: @escaping (String, String?) -> Void) throws {
        cancel()
        if whisper { try startCollecting(onDone); return }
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

    private func startCollecting(_ onDone: @escaping (String, String?) -> Void) throws {
        let session = AVAudioSession.sharedInstance()
        try session.setCategory(.record, mode: .measurement, options: .duckOthers)
        try session.setActive(true, options: .notifyOthersOnDeactivation)
        self.onDone = onDone
        partial = ""; _ = samples.take()
        let input = engine.inputNode, format = input.outputFormat(forBus: 0)
        guard let target = AVAudioFormat(commonFormat: .pcmFormatFloat32, sampleRate: 16000, channels: 1, interleaved: false),
              let converter = AVAudioConverter(from: format, to: target) else { throw NSError(domain: "Dictation", code: 2) }
        input.removeTap(onBus: 0)
        input.installTap(onBus: 0, bufferSize: 4096, format: format) { [weak self, samples] buffer, _ in
            let capacity = AVAudioFrameCount(Double(buffer.frameLength) * 16000 / format.sampleRate) + 32
            guard let out = AVAudioPCMBuffer(pcmFormat: target, frameCapacity: capacity) else { return }
            var fed = false
            converter.convert(to: out, error: nil) { _, status in
                if fed { status.pointee = .noDataNow; return nil }
                fed = true; status.pointee = .haveData
                return buffer
            }
            guard let data = out.floatChannelData?[0], out.frameLength > 0 else { return }
            let chunk = Array(UnsafeBufferPointer(start: data, count: Int(out.frameLength)))
            let rms = (chunk.reduce(0) { $0 + $1 * $1 } / Float(chunk.count)).squareRoot()
            samples.append(chunk)
            Task { @MainActor in self?.level = min(1, rms * 8) }
        }
        engine.prepare()
        try engine.start()
    }

    /// Stops listening; the final text arrives through `onDone`.
    func finish() {
        stopAudio()
        if request == nil { finishUp(nil); return } // Whisper mode: nothing to wait for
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
        task = nil; request = nil; partial = ""; _ = samples.take()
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

/// Audio arrives on the microphone's thread and is read on the main one.
private final class SampleBuffer: @unchecked Sendable {
    private let lock = NSLock()
    private var data = [Float]()

    func append(_ chunk: [Float]) {
        lock.lock(); defer { lock.unlock() }
        // Ten minutes at most, so a forgotten recording cannot fill the memory.
        if data.count < 16000 * 600 { data += chunk }
    }

    func take() -> [Float] { lock.lock(); defer { lock.unlock() }; let out = data; data = []; return out }
}

import CryptoKit
import RelayDesign
import SpillwayCore
import SwiftUI

/// The optional on-device models: which are installed, downloading them, and lending the loaded engines to a
/// capture. Files live in Application Support/Models and are excluded from iCloud backup.
@MainActor
final class ModelManager: NSObject, ObservableObject, URLSessionDownloadDelegate {
    @Published private(set) var installed: [String: InstalledModel] = [:]
    /// 0…1 per model id while it downloads.
    @Published private(set) var progress: [String: Double] = [:]
    @Published var problems: [String: String] = [:]

    private let settings: SettingsStore
    private lazy var session = URLSession(configuration: .default, delegate: self, delegateQueue: .main)
    private var tasks = [Int: (spec: ModelSpec, task: URLSessionDownloadTask, lfsSha256: String?)]()
    private var stt: (id: String, engine: WhisperStt)?
    private var llm: (id: String, engine: LlamaLlm)?
    private static let key = "models.installed"

    init(_ settings: SettingsStore) {
        self.settings = settings
        super.init()
        // Leftovers from interrupted verification never count as installed.
        for url in (try? FileManager.default.contentsOfDirectory(at: Self.folder, includingPropertiesForKeys: nil)) ?? []
            where url.pathExtension == "partial" { try? FileManager.default.removeItem(at: url) }
        if let data = UserDefaults.standard.data(forKey: Self.key), let saved = try? JSONDecoder().decode([String: InstalledModel].self, from: data) {
            installed = saved.filter { FileManager.default.fileExists(atPath: Self.folder.appendingPathComponent($0.value.fileName).path) }
        }
    }

    static var folder: URL {
        var dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("Models")
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        var values = URLResourceValues(); values.isExcludedFromBackup = true
        try? dir.setResourceValues(values)
        return dir
    }

    private func save() { UserDefaults.standard.set(try? JSONEncoder().encode(installed), forKey: Self.key) }

    func isActive(_ spec: ModelSpec) -> Bool {
        let s = settings.current
        return installed[spec.id] != nil && (spec.role == .SPEECH_TO_TEXT ? s.activeSpeechModelId : s.activeLlmModelId) == spec.id
    }

    /// The installed model in use for `role`, if any.
    func active(_ role: ModelRole) -> ModelSpec? {
        let s = settings.current
        guard let id = role == .SPEECH_TO_TEXT ? s.activeSpeechModelId : s.activeLlmModelId, installed[id] != nil else { return nil }
        return ModelCatalog.byId(id)
    }

    func activate(_ spec: ModelSpec) {
        settings.update { if spec.role == .SPEECH_TO_TEXT { $0.activeSpeechModelId = spec.id } else { $0.activeLlmModelId = spec.id } }
        unload(spec.role)
        objectWillChange.send()
    }

    func freeBytes() -> Int64 {
        (try? Self.folder.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey]).volumeAvailableCapacityForImportantUsage) ?? .max
    }

    func download(_ spec: ModelSpec) {
        guard progress[spec.id] == nil, let url = URL(string: spec.url) else { return }
        problems[spec.id] = nil
        if freeBytes() < spec.approxBytes + 200 * 1024 * 1024 {
            problems[spec.id] = "Not enough free space on this iPhone for \(spec.displayName)."
            return
        }
        let task = session.downloadTask(with: url)
        tasks[task.taskIdentifier] = (spec, task, nil)
        progress[spec.id] = 0
        task.resume()
    }

    func cancel(_ spec: ModelSpec) {
        for (id, t) in tasks where t.spec.id == spec.id { t.task.cancel(); tasks[id] = nil }
        progress[spec.id] = nil
    }

    func delete(_ spec: ModelSpec) {
        guard let m = installed[spec.id] else { return }
        unload(spec.role)
        try? FileManager.default.removeItem(at: Self.folder.appendingPathComponent(m.fileName))
        installed[spec.id] = nil
        save()
    }

    private func unload(_ role: ModelRole) { if role == .SPEECH_TO_TEXT { stt = nil } else { llm = nil } }

    /// Frees the loaded engines (they hold hundreds of megabytes) when the app leaves the screen.
    func unloadAll() { stt = nil; llm = nil }

    // MARK: engines for a capture

    var speechSlot: ModelSlot<any SpeechToText>? {
        guard let spec = active(.SPEECH_TO_TEXT), let file = installed[spec.id]?.fileName else { return nil }
        let hint = settings.current.vocabularyHint
        return ModelSlot(acquire: { @MainActor [weak self] () async -> Acquired<any SpeechToText> in
            guard let self else { return .unavailable(state: "gone", reason: "The app is closing.") }
            if let loaded = self.stt, loaded.id == spec.id { return .ready(loaded.engine) }
            let path = Self.folder.appendingPathComponent(file).path
            // Loading reads the whole file; keep it off the main thread.
            let engine = await Task.detached { try? WhisperStt(path: path, spec: spec, vocabularyHint: hint) }.value
            guard let engine else { return .unavailable(state: "failed", reason: "\(spec.displayName) couldn't be loaded. Delete it in Models and download it again.") }
            self.stt = (spec.id, engine)
            return .ready(engine)
        })
    }

    var extractorSlot: ModelSlot<any TaskExtractor>? {
        guard settings.current.useLocalLlm, let spec = active(.TASK_LLM), let file = installed[spec.id]?.fileName else { return nil }
        return ModelSlot(acquire: { @MainActor [weak self] () async -> Acquired<any TaskExtractor> in
            guard let self else { return .unavailable(state: "gone", reason: "The app is closing.") }
            if let loaded = self.llm, loaded.id == spec.id { return .ready(LlmExtractor(loaded.engine)) }
            if Int(ProcessInfo.processInfo.physicalMemory / 1_048_576) < spec.estimatedRamMb * 2 {
                return .unavailable(state: "memory", reason: "This iPhone doesn't have enough memory to run \(spec.displayName).")
            }
            let path = Self.folder.appendingPathComponent(file).path
            let engine = await Task.detached { try? LlamaLlm(path: path, spec: spec) }.value
            guard let engine else { return .unavailable(state: "failed", reason: "\(spec.displayName) couldn't be loaded. Delete it in Models and download it again.") }
            self.llm = (spec.id, engine)
            return .ready(LlmExtractor(engine))
        })
    }

    // MARK: URLSessionDownloadDelegate

    nonisolated func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                                newRequest request: URLRequest) async -> URLRequest? {
        // Hugging Face states the file's SHA-256 on the redirect to its storage; that is what the download is checked against.
        let etag = response.value(forHTTPHeaderField: "X-Linked-Etag")?.trimmingCharacters(in: CharacterSet(charactersIn: "\"")).lowercased()
        guard request.url?.scheme == "https" else { return nil }
        if let etag, etag.count == 64, etag.allSatisfy(\.isHexDigit) { await MainActor.run { tasks[task.taskIdentifier]?.lfsSha256 = etag } }
        return request
    }

    nonisolated func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask, didWriteData bytesWritten: Int64,
                                totalBytesWritten: Int64, totalBytesExpectedToWrite: Int64) {
        let id = downloadTask.taskIdentifier
        MainActor.assumeIsolated {
            guard let spec = tasks[id]?.spec else { return }
            let total = totalBytesExpectedToWrite > 0 ? totalBytesExpectedToWrite : max(spec.approxBytes, 1)
            progress[spec.id] = min(0.99, Double(totalBytesWritten) / Double(total))
        }
    }

    nonisolated func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask, didFinishDownloadingTo location: URL) {
        let id = downloadTask.taskIdentifier
        let status = (downloadTask.response as? HTTPURLResponse)?.statusCode ?? 200
        MainActor.assumeIsolated {
            guard let entry = tasks[id] else { return }
            let spec = entry.spec
            guard status == 200 else {
                fail(id, "The download server answered \(status). Try again later.")
                return
            }
            guard let expected = spec.checksum ?? entry.lfsSha256.map({ Checksum(.SHA256, $0) }) else {
                fail(id, "The download could not be verified. Try again later.")
                return
            }
            // URLSession deletes its temporary file on return. Move it now and verify off the UI thread.
            let stage = Self.folder.appendingPathComponent(UUID().uuidString + ".partial")
            do { try FileManager.default.moveItem(at: location, to: stage) } catch {
                fail(id, "Couldn't store the model. \(error.localizedDescription)")
                return
            }
            progress[spec.id] = 0.99
            Task { @MainActor in
                defer { try? FileManager.default.removeItem(at: stage) }
                let digest = await Task.detached(priority: .utility) { Self.hash(stage, expected.algorithm) }.value
                guard self.tasks[id] != nil else { return } // cancelled while verifying
                guard digest == expected.hex.lowercased() else {
                    self.fail(id, "The downloaded file doesn't match its checksum, so it was thrown away. Try again.")
                    return
                }
                let target = Self.folder.appendingPathComponent(spec.fileName)
                do {
                    if FileManager.default.fileExists(atPath: target.path) {
                        _ = try FileManager.default.replaceItemAt(target, withItemAt: stage)
                    } else { try FileManager.default.moveItem(at: stage, to: target) }
                } catch {
                    self.fail(id, "Couldn't store the model. \(error.localizedDescription)")
                    return
                }
                let size = (try? target.resourceValues(forKeys: [.fileSizeKey]).fileSize).map(Int64.init) ?? spec.approxBytes
                self.tasks[id] = nil; self.progress[spec.id] = nil
                self.installed[spec.id] = InstalledModel(id: spec.id, fileName: spec.fileName, sizeBytes: size, checksum: expected,
                    verified: true, sourceUrl: spec.url, installedAtEpochMs: Instant.now().epochMilli)
                self.save()
                if self.active(spec.role) == nil { self.activate(spec) }
            }
        }
    }

    private func fail(_ id: Int, _ problem: String) {
        if let entry = tasks.removeValue(forKey: id) {
            progress[entry.spec.id] = nil
            problems[entry.spec.id] = problem
        }
    }

    nonisolated func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        guard let error, (error as NSError).code != NSURLErrorCancelled else { return }
        let id = task.taskIdentifier, text = error.localizedDescription
        MainActor.assumeIsolated {
            guard let spec = tasks[id]?.spec else { return }
            tasks[id] = nil; progress[spec.id] = nil
            problems[spec.id] = "Download stopped. \(text)"
        }
    }

    /// Hex digest of a file, read in chunks so a 1 GB model is never held in memory.
    nonisolated static func hash(_ url: URL, _ algorithm: HashAlgorithm) -> String? {
        guard let file = try? FileHandle(forReadingFrom: url) else { return nil }
        defer { try? file.close() }
        var sha1 = Insecure.SHA1(), sha256 = SHA256()
        while let chunk = try? file.read(upToCount: 1 << 20), !chunk.isEmpty {
            if algorithm == .SHA1 { sha1.update(data: chunk) } else { sha256.update(data: chunk) }
        }
        let bytes: [UInt8] = algorithm == .SHA1 ? Array(sha1.finalize()) : Array(sha256.finalize())
        return bytes.map { String(format: "%02x", $0) }.joined()
    }
}

/// Settings › On-device models.
struct ModelsScreen: View {
    @EnvironmentObject private var model: AppModel
    @EnvironmentObject private var models: ModelManager
    @Environment(\.relayColors) private var c

    private func size(_ bytes: Int64) -> String { ByteCountFormatter.string(fromByteCount: bytes, countStyle: .file) }

    var body: some View {
        VStack(spacing: 0) {
            BackBar("On-device models")
            SlipPage {
                Notice("Models run on this iPhone. Your voice and your words are not sent anywhere. Spillway works without them: you can type, and the basic parser sorts your words.",
                       title: "Optional")
                section("Speech to text", .SPEECH_TO_TEXT,
                        "Without one, dictation uses the iPhone's own on-device recogniser where it supports your language.")
                section("Sorting into slips", .TASK_LLM, "Without one, the basic parser splits what you say on commas and “and”.")
                ToggleRow("Use the sorting model", isOn: Binding(get: { model.settings.useLocalLlm }, set: { on in model.update { $0.useLocalLlm = on } }),
                          detail: "Off: always use the basic parser, even when a model is installed.")
            }
        }
    }

    @ViewBuilder private func section(_ title: String, _ role: ModelRole, _ about: String) -> some View {
        SectionHeader(title)
        MonoText(about)
        ForEach(ModelCatalog.forRole(role)) { spec in
            let have = models.installed[spec.id]
            DispatchSlip(spec.runtime, ref: have.map { size($0.sizeBytes) } ?? "about " + size(spec.approxBytes), tone: models.isActive(spec) ? .completion : .neutral) {
                if models.isActive(spec) { StatusTag("In use", .completion) }
                else if have != nil { StatusTag("Installed", .neutral) }
                else if spec.recommended { StatusTag("Recommended", .signal) }
            } content: {
                SlipTitle(spec.displayName)
                Text(tr(spec.description)).relay(.body, c.inkMuted)
                MonoText("Licence: \(spec.license.name) · needs about \(spec.estimatedRamMb) MB of memory")
                if let note = spec.notes { MonoText(note) }
                if have?.verified == false { MonoText("Installed without a checksum to compare against.") }
                if let p = models.progress[spec.id] {
                    ProgressView(value: p).tint(c.ink).accessibilityLabel(tr("Downloading \(spec.displayName)"))
                    MonoText("Downloading · \(Int(p * 100))%")
                }
                if let problem = models.problems[spec.id] { Notice(problem, tone: .exception) }
            } stub: {
                SlipActions {
                    if models.progress[spec.id] != nil {
                        RelayButton("Cancel download", kind: .secondary, icon: "xmark") { models.cancel(spec) }
                    } else if have != nil {
                        if !models.isActive(spec) { RelayButton("Use this one", kind: .secondary, icon: "checkmark") { models.activate(spec) } }
                        RelayButton("Delete", kind: .quiet, icon: "trash") { models.delete(spec) }
                    } else {
                        RelayButton("Download · \(size(spec.approxBytes))", kind: .secondary, icon: "arrow.down.circle") { models.download(spec) }
                    }
                }
            }
        }
    }
}

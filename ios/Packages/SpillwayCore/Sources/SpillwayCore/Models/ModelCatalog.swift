// Port of core/models/ModelCatalog.kt (and the InstalledModel record from ModelDownloader.kt).
// The downloader itself lives in the app: it needs URLSession and CryptoKit, which this package avoids.

public enum ModelRole: String, Codable, Sendable { case SPEECH_TO_TEXT, TASK_LLM, DECISION }
public enum HashAlgorithm: String, Codable, Sendable { case SHA1, SHA256 }

public struct Checksum: Codable, Hashable, Sendable {
    public let algorithm: HashAlgorithm, hex: String
    public init(_ algorithm: HashAlgorithm, _ hex: String) { self.algorithm = algorithm; self.hex = hex }
}

public enum ChecksumSource: String, Codable, Sendable {
    /// Hash pinned in this catalog (copied from the upstream project's published table).
    case PINNED
    /// SHA-256 taken at download time from Hugging Face's `X-Linked-Etag` header for the LFS object.
    case HUGGING_FACE_LFS
    /// User-supplied custom model: hash given by the user, or none (shown as "unverified").
    case USER
}

public struct LicenseInfo: Codable, Hashable, Sendable {
    public let name: String, url: String, notes: String?
    public init(_ name: String, _ url: String, notes: String? = nil) { self.name = name; self.url = url; self.notes = notes }
}

public struct ModelSpec: Hashable, Identifiable, Sendable {
    public let id: String
    public let role: ModelRole
    public let displayName: String
    public let description: String
    public let runtime: String
    public let url: String
    public let fileName: String
    /// Approximate size used for the storage check before the server reports the exact size.
    public let approxBytes: Int64
    public var checksum: Checksum? = nil
    public let checksumSource: ChecksumSource
    public let license: LicenseInfo
    /// Rough working-set estimate while loaded (an estimate, not a measurement).
    public let estimatedRamMb: Int
    public var recommended = false
    public var notes: String? = nil
}

public struct InstalledModel: Codable, Hashable, Sendable {
    public let id: String, fileName: String, sizeBytes: Int64, checksum: Checksum?, verified: Bool, sourceUrl: String, installedAtEpochMs: Int64
    public init(id: String, fileName: String, sizeBytes: Int64, checksum: Checksum?, verified: Bool, sourceUrl: String, installedAtEpochMs: Int64) {
        self.id = id; self.fileName = fileName; self.sizeBytes = sizeBytes; self.checksum = checksum
        self.verified = verified; self.sourceUrl = sourceUrl; self.installedAtEpochMs = installedAtEpochMs
    }
}

/// Candidate models. Sizes and RAM figures are estimates; checksums for Whisper are the SHA-1 values published in
/// whisper.cpp's models/README.md. GGUF files are verified against Hugging Face's LFS SHA-256 at download.
public enum ModelCatalog {
    static let mb: Int64 = 1024 * 1024
    static let whisperLicense = LicenseInfo("MIT (OpenAI Whisper weights; ggml conversion by whisper.cpp)", "https://github.com/openai/whisper/blob/main/LICENSE")
    static let qwenLicense = LicenseInfo("Apache-2.0", "https://huggingface.co/Qwen/Qwen3-1.7B/blob/main/LICENSE")

    static func whisper(_ id: String, _ name: String, _ about: String, _ file: String, _ sizeMb: Int64, _ sha1: String, ram: Int, recommended: Bool = false) -> ModelSpec {
        ModelSpec(id: id, role: .SPEECH_TO_TEXT, displayName: name, description: about, runtime: "whisper.cpp",
                  url: "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/\(file)", fileName: file, approxBytes: sizeMb * mb,
                  checksum: Checksum(.SHA1, sha1), checksumSource: .PINNED, license: whisperLicense, estimatedRamMb: ram, recommended: recommended)
    }
    static func qwen(_ id: String, _ name: String, _ about: String, _ repo: String, _ file: String, _ sizeMb: Int64, ram: Int,
                     license: LicenseInfo = qwenLicense, recommended: Bool = false, notes: String? = nil) -> ModelSpec {
        ModelSpec(id: id, role: .TASK_LLM, displayName: name, description: about, runtime: "llama.cpp",
                  url: "https://huggingface.co/\(repo)/resolve/main/\(file)", fileName: file, approxBytes: sizeMb * mb,
                  checksumSource: .HUGGING_FACE_LFS, license: license, estimatedRamMb: ram, recommended: recommended, notes: notes)
    }

    public static let all: [ModelSpec] = [
        whisper("whisper-base", "Whisper base (multilingual)", "Good balance of speed and accuracy for short dictation in many languages.",
                "ggml-base.bin", 142, "465707469ff3a37a2b9b8d8f89f2f99de7299dac", ram: 310, recommended: true),
        whisper("whisper-small", "Whisper small (multilingual)", "More accurate, roughly 3× slower than base. Better for accents and mixed languages.",
                "ggml-small.bin", 466, "55356645c2b361a969dfd0ef2c5a50d530afd8d5", ram: 850),
        whisper("whisper-tiny", "Whisper tiny (multilingual)", "Fastest, least accurate. For low storage.",
                "ggml-tiny.bin", 75, "bd577a113a864445d4c299885e0cb97d4ba92b5f", ram: 200),
        qwen("qwen3-1.7b-q4km", "Qwen3 1.7B (Q4_K_M)", "Splits brain dumps into tasks and writes titles. 4-bit community quantisation by Unsloth.",
             "unsloth/Qwen3-1.7B-GGUF", "Qwen3-1.7B-Q4_K_M.gguf", 1110, ram: 1500, recommended: true,
             notes: "Quantised by Unsloth (third party) from Qwen's Apache-2.0 weights."),
        qwen("qwen3-1.7b-q8", "Qwen3 1.7B (Q8_0, official)", "Official Qwen GGUF. Higher quality, ~1.7× the memory of Q4_K_M.",
             "Qwen/Qwen3-1.7B-GGUF", "Qwen3-1.7B-Q8_0.gguf", 1834, ram: 2300),
        qwen("qwen3-0.6b-q8", "Qwen3 0.6B (Q8_0, official)", "Smallest option. Faster, less reliable splitting of long dumps.",
             "Qwen/Qwen3-0.6B-GGUF", "Qwen3-0.6B-Q8_0.gguf", 639, ram: 900,
             license: LicenseInfo("Apache-2.0", "https://huggingface.co/Qwen/Qwen3-0.6B/blob/main/LICENSE")),
    ]

    public static func byId(_ id: String) -> ModelSpec? { all.first { $0.id == id } }
    public static func forRole(_ role: ModelRole) -> [ModelSpec] { all.filter { $0.role == role } }

    static let sha256Hex = Rx("[0-9a-fA-F]{64}")

    /// Custom model supplied by the user (replacement for any catalog entry of the same role).
    public static func custom(_ role: ModelRole, url: String, sha256: String?) -> ModelSpec {
        var name = url.split(separator: "/", omittingEmptySubsequences: false).last.map(String.init) ?? ""
        name = name.split(separator: "?", omittingEmptySubsequences: false).first.map(String.init) ?? ""
        if name.isBlank { name = "custom.bin" }
        // Same id as the Android app gives the same URL (Java's String.hashCode).
        let hash = name.utf16.reduce(UInt32(0)) { $0 &* 31 &+ UInt32($1) }
        return ModelSpec(id: "custom-\(role.rawValue.lowercased())-\(String(hash, radix: 16))", role: role, displayName: "Custom: \(name)", description: "Added by you.",
                         runtime: role == .SPEECH_TO_TEXT ? "whisper.cpp" : "llama.cpp", url: url, fileName: name, approxBytes: 0,
                         checksum: sha256.flatMap { sha256Hex.matches($0) ? Checksum(.SHA256, $0.lowercased()) : nil },
                         checksumSource: .USER, license: LicenseInfo("Unknown – check the source", url), estimatedRamMb: 0)
    }
}

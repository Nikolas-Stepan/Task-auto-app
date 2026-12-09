package app.spillway.core.models

import kotlinx.serialization.Serializable

@Serializable
enum class ModelRole { SPEECH_TO_TEXT, TASK_LLM, DECISION }

@Serializable
enum class HashAlgorithm(val javaName: String) { SHA1("SHA-1"), SHA256("SHA-256") }

@Serializable
data class Checksum(val algorithm: HashAlgorithm, val hex: String)

@Serializable
enum class ChecksumSource {
    /** Hash pinned in this catalog (copied from the upstream project's published table). */
    PINNED,
    /** SHA-256 taken at download time from Hugging Face's `X-Linked-Etag` header for the LFS object. */
    HUGGING_FACE_LFS,
    /** User-supplied custom model: hash given by the user, or none (shown as "unverified"). */
    USER,
}

@Serializable
data class LicenseInfo(val name: String, val url: String, val notes: String? = null)

@Serializable
data class ModelSpec(
    val id: String,
    val role: ModelRole,
    val displayName: String,
    val description: String,
    val runtime: String,
    val url: String,
    val fileName: String,
    /** Approximate size used for the storage check before the server reports the exact size. */
    val approxBytes: Long,
    val checksum: Checksum? = null,
    val checksumSource: ChecksumSource,
    val license: LicenseInfo,
    /** Rough working-set estimate while loaded (documented as an estimate, not a measurement). */
    val estimatedRamMb: Int,
    val recommended: Boolean = false,
    val notes: String? = null,
)

/**
 * Candidate models. Sizes and RAM figures are estimates; checksums for Whisper are the SHA-1 values published in
 * whisper.cpp's models/README.md (v1.9.6). GGUF files are verified against Hugging Face's LFS SHA-256 at download.
 */
object ModelCatalog {
    private const val MB = 1024L * 1024L
    private val whisperLicense = LicenseInfo(
        "MIT (OpenAI Whisper weights; ggml conversion by whisper.cpp)",
        "https://github.com/openai/whisper/blob/main/LICENSE",
    )
    private val qwenLicense = LicenseInfo("Apache-2.0", "https://huggingface.co/Qwen/Qwen3-1.7B/blob/main/LICENSE")

    val all: List<ModelSpec> = listOf(
        ModelSpec(
            id = "whisper-base", role = ModelRole.SPEECH_TO_TEXT, displayName = "Whisper base (multilingual)",
            description = "Good balance of speed and accuracy for short dictation in many languages.",
            runtime = "whisper.cpp", url = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base.bin",
            fileName = "ggml-base.bin", approxBytes = 142 * MB,
            checksum = Checksum(HashAlgorithm.SHA1, "465707469ff3a37a2b9b8d8f89f2f99de7299dac"), checksumSource = ChecksumSource.PINNED,
            license = whisperLicense, estimatedRamMb = 310, recommended = true,
        ),
        ModelSpec(
            id = "whisper-small", role = ModelRole.SPEECH_TO_TEXT, displayName = "Whisper small (multilingual)",
            description = "More accurate, roughly 3× slower than base. Better for accents and mixed languages.",
            runtime = "whisper.cpp", url = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small.bin",
            fileName = "ggml-small.bin", approxBytes = 466 * MB,
            checksum = Checksum(HashAlgorithm.SHA1, "55356645c2b361a969dfd0ef2c5a50d530afd8d5"), checksumSource = ChecksumSource.PINNED,
            license = whisperLicense, estimatedRamMb = 850,
        ),
        ModelSpec(
            id = "whisper-tiny", role = ModelRole.SPEECH_TO_TEXT, displayName = "Whisper tiny (multilingual)",
            description = "Fastest, least accurate. For low storage.",
            runtime = "whisper.cpp", url = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny.bin",
            fileName = "ggml-tiny.bin", approxBytes = 75 * MB,
            checksum = Checksum(HashAlgorithm.SHA1, "bd577a113a864445d4c299885e0cb97d4ba92b5f"), checksumSource = ChecksumSource.PINNED,
            license = whisperLicense, estimatedRamMb = 200,
        ),
        ModelSpec(
            id = "qwen3-1.7b-q4km", role = ModelRole.TASK_LLM, displayName = "Qwen3 1.7B (Q4_K_M)",
            description = "Splits brain dumps into tasks and writes titles. 4-bit community quantisation by Unsloth.",
            runtime = "llama.cpp", url = "https://huggingface.co/unsloth/Qwen3-1.7B-GGUF/resolve/main/Qwen3-1.7B-Q4_K_M.gguf",
            fileName = "Qwen3-1.7B-Q4_K_M.gguf", approxBytes = 1110 * MB, checksumSource = ChecksumSource.HUGGING_FACE_LFS,
            license = qwenLicense, estimatedRamMb = 1500, recommended = true,
            notes = "Quantised by Unsloth (third party) from Qwen's Apache-2.0 weights.",
        ),
        ModelSpec(
            id = "qwen3-1.7b-q8", role = ModelRole.TASK_LLM, displayName = "Qwen3 1.7B (Q8_0, official)",
            description = "Official Qwen GGUF. Higher quality, ~1.7× the memory of Q4_K_M.",
            runtime = "llama.cpp", url = "https://huggingface.co/Qwen/Qwen3-1.7B-GGUF/resolve/main/Qwen3-1.7B-Q8_0.gguf",
            fileName = "Qwen3-1.7B-Q8_0.gguf", approxBytes = 1834 * MB, checksumSource = ChecksumSource.HUGGING_FACE_LFS,
            license = qwenLicense, estimatedRamMb = 2300,
        ),
        ModelSpec(
            id = "qwen3-0.6b-q8", role = ModelRole.TASK_LLM, displayName = "Qwen3 0.6B (Q8_0, official)",
            description = "Smallest option. Faster, less reliable splitting of long dumps.",
            runtime = "llama.cpp", url = "https://huggingface.co/Qwen/Qwen3-0.6B-GGUF/resolve/main/Qwen3-0.6B-Q8_0.gguf",
            fileName = "Qwen3-0.6B-Q8_0.gguf", approxBytes = 639 * MB, checksumSource = ChecksumSource.HUGGING_FACE_LFS,
            license = LicenseInfo("Apache-2.0", "https://huggingface.co/Qwen/Qwen3-0.6B/blob/main/LICENSE"), estimatedRamMb = 900,
        ),
    )

    fun byId(id: String) = all.firstOrNull { it.id == id }
    fun forRole(role: ModelRole) = all.filter { it.role == role }

    /** Custom model supplied by the user (replacement for any catalog entry of the same role). */
    fun custom(role: ModelRole, url: String, sha256: String?): ModelSpec {
        val name = url.substringAfterLast('/').substringBefore('?').ifBlank { "custom.bin" }
        return ModelSpec(
            id = "custom-${role.name.lowercase()}-${name.hashCode().toUInt().toString(16)}", role = role,
            displayName = "Custom: $name", description = "Added by you.", runtime = if (role == ModelRole.SPEECH_TO_TEXT) "whisper.cpp" else "llama.cpp",
            url = url, fileName = name, approxBytes = 0,
            checksum = sha256?.takeIf { it.matches(Regex("[0-9a-fA-F]{64}")) }?.let { Checksum(HashAlgorithm.SHA256, it.lowercase()) },
            checksumSource = ChecksumSource.USER, license = LicenseInfo("Unknown – check the source", url), estimatedRamMb = 0,
        )
    }
}

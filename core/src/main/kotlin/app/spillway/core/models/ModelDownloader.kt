package app.spillway.core.models

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

sealed interface DownloadEvent {
    data class Progress(val downloaded: Long, val total: Long?) : DownloadEvent
    data object Verifying : DownloadEvent
}

sealed class DownloadFailure(message: String) : Exception(message) {
    class InsufficientStorage(val needed: Long, val available: Long) :
        DownloadFailure("Not enough free storage: need ${needed / 1_048_576} MB, ${available / 1_048_576} MB available")
    class ChecksumMismatch(val expected: String, val actual: String) :
        DownloadFailure("Checksum mismatch (expected $expected, got $actual). The file was deleted.")
    class Http(val code: Int) : DownloadFailure("Server returned HTTP $code")
    class Network(cause: IOException) : DownloadFailure("Network error: ${cause.message}. Partial download kept – retry to resume.")
    class NoChecksum : DownloadFailure("No checksum available from the server; refusing to install an unverified file.")
}

@Serializable
data class InstalledModel(
    val id: String,
    val fileName: String,
    val sizeBytes: Long,
    val checksum: Checksum?,
    val verified: Boolean,
    val sourceUrl: String,
    val installedAtEpochMs: Long,
)

/**
 * Resumable, verified model downloads.
 *  - Writes to `<file>.part`, resumes with HTTP Range after interruptions or app restarts.
 *  - Hashes while downloading (re-hashing the existing partial bytes on resume).
 *  - Verifies the pinned hash, or Hugging Face's LFS SHA-256 (`X-Linked-Etag`), before atomically installing.
 *  - Checks free storage up front; cancellation is cooperative and keeps the partial file unless asked to delete it.
 */
class ModelDownloader(
    private val http: OkHttpClient,
    private val dir: File,
    private val freeBytes: (File) -> Long = { it.usableSpace },
    private val clock: () -> Long = System::currentTimeMillis,
    /** Extra headroom kept free on the device. */
    private val safetyMarginBytes: Long = 200L * 1024 * 1024,
) {
    private val json = Json { ignoreUnknownKeys = true }

    fun finalFile(spec: ModelSpec) = File(dir, spec.fileName)
    fun partFile(spec: ModelSpec) = File(dir, spec.fileName + ".part")
    private fun metaFile(spec: ModelSpec) = File(dir, spec.fileName + ".json")

    fun installed(spec: ModelSpec): InstalledModel? {
        val f = finalFile(spec); val m = metaFile(spec)
        if (!f.exists() || !m.exists()) return null
        return runCatching { json.decodeFromString(InstalledModel.serializer(), m.readText()) }.getOrNull()?.takeIf { it.sizeBytes == f.length() }
    }

    fun partialBytes(spec: ModelSpec): Long = partFile(spec).takeIf { it.exists() }?.length() ?: 0

    fun delete(spec: ModelSpec) {
        finalFile(spec).delete(); partFile(spec).delete(); metaFile(spec).delete()
    }

    data class Preflight(val totalBytes: Long?, val checksum: Checksum?)

    /** HEAD without following redirects so Hugging Face's X-Linked-* headers are visible. */
    suspend fun preflight(spec: ModelSpec): Preflight = withContext(Dispatchers.IO) {
        val noRedirect = http.newBuilder().followRedirects(false).followSslRedirects(false).build()
        noRedirect.newCall(Request.Builder().url(spec.url).head().build()).execute().use { r ->
            if (!r.isSuccessful && !r.isRedirect) throw DownloadFailure.Http(r.code)
            val linkedSize = r.header("X-Linked-Size")?.toLongOrNull()
            val size = linkedSize ?: r.header("Content-Length")?.toLongOrNull()?.takeIf { !r.isRedirect }
            val lfsSha = r.header("X-Linked-Etag")?.trim('"', ' ')?.takeIf { it.matches(Regex("[0-9a-f]{64}")) }
            val checksum = when {
                spec.checksum != null -> spec.checksum
                spec.checksumSource == ChecksumSource.HUGGING_FACE_LFS && lfsSha != null -> Checksum(HashAlgorithm.SHA256, lfsSha)
                else -> null
            }
            Preflight(size, checksum)
        }
    }

    /**
     * Downloads (or resumes) and installs [spec]. Throws [DownloadFailure] on failure,
     * [kotlinx.coroutines.CancellationException] on cancellation (partial file kept).
     */
    suspend fun download(spec: ModelSpec, allowUnverified: Boolean = false, onEvent: (DownloadEvent) -> Unit = {}): InstalledModel =
        withContext(Dispatchers.IO) {
            dir.mkdirs()
            val pre = preflight(spec)
            val checksum = pre.checksum
            if (checksum == null && !allowUnverified) throw DownloadFailure.NoChecksum()

            val part = partFile(spec)
            val total = pre.totalBytes ?: spec.approxBytes.takeIf { it > 0 }
            val remaining = (total ?: 0) - part.length().coerceAtLeast(0)
            val available = freeBytes(dir)
            if (total != null && remaining + safetyMarginBytes > available) throw DownloadFailure.InsufficientStorage(remaining + safetyMarginBytes, available)

            val digest = checksum?.let { MessageDigest.getInstance(it.algorithm.javaName) }
            var offset = if (part.exists()) part.length() else 0L
            if (offset > 0 && digest != null) hashExisting(part, digest)

            val req = Request.Builder().url(spec.url).apply { if (offset > 0) header("Range", "bytes=$offset-") }.build()
            try {
                http.newCall(req).execute().use { resp ->
                    when {
                        resp.code == 416 && offset > 0 -> Unit // Already complete; fall through to verification.
                        resp.code == 200 && offset > 0 -> {
                            // Server ignored Range: start over.
                            part.delete(); offset = 0; digest?.reset()
                            writeBody(resp.body!!.byteStream(), part, append = false, offset, total, digest, onEvent)
                        }
                        resp.code == 200 || resp.code == 206 -> writeBody(resp.body!!.byteStream(), part, append = offset > 0, offset, total ?: resp.body!!.contentLength().takeIf { it > 0 }?.plus(offset), digest, onEvent)
                        else -> throw DownloadFailure.Http(resp.code)
                    }
                }
            } catch (e: IOException) {
                throw DownloadFailure.Network(e)
            }

            onEvent(DownloadEvent.Verifying)
            if (pre.totalBytes != null && part.length() != pre.totalBytes) {
                if (part.length() > pre.totalBytes) part.delete()
                throw DownloadFailure.Network(IOException("incomplete download (${part.length()} of ${pre.totalBytes} bytes)"))
            }
            if (digest != null) {
                val actual = digest.digest().joinToString("") { "%02x".format(it) }
                if (!actual.equals(checksum!!.hex, ignoreCase = true)) {
                    part.delete()
                    throw DownloadFailure.ChecksumMismatch(checksum.hex, actual)
                }
            }
            val target = finalFile(spec)
            target.delete()
            if (!part.renameTo(target)) throw DownloadFailure.Network(IOException("could not move file into place"))
            val installed = InstalledModel(spec.id, spec.fileName, target.length(), checksum, digest != null, spec.url, clock())
            metaFile(spec).writeText(json.encodeToString(InstalledModel.serializer(), installed))
            installed
        }

    private suspend fun writeBody(
        input: java.io.InputStream, part: File, append: Boolean, start: Long, total: Long?,
        digest: MessageDigest?, onEvent: (DownloadEvent) -> Unit,
    ) {
        var done = start
        var lastReport = 0L
        FileOutputStream(part, append).use { out ->
            input.use { ins ->
                val buf = ByteArray(256 * 1024)
                while (true) {
                    coroutineContext.ensureActive()
                    val n = ins.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    digest?.update(buf, 0, n)
                    done += n
                    if (done - lastReport >= 1_000_000 || (total != null && done == total)) {
                        onEvent(DownloadEvent.Progress(done, total)); lastReport = done
                    }
                }
                out.fd.sync()
            }
        }
        onEvent(DownloadEvent.Progress(done, total))
    }

    private fun hashExisting(part: File, digest: MessageDigest) {
        RandomAccessFile(part, "r").use { raf ->
            val buf = ByteArray(1 shl 20)
            while (true) {
                val n = raf.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
    }
}

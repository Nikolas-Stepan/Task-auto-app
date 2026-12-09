package app.spillway.core.models

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ModelDownloaderTest {
    private lateinit var server: MockWebServer
    private lateinit var dir: File
    private val payload = Random(1).nextBytes(3_000_000)
    private val sha256 = MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }
    private var failFirstBodyAt: Int? = null
    private var ignoreRange = false
    private var served = 0
    private val ranges = mutableListOf<String?>()

    @BeforeTest
    fun setUp() {
        dir = Files.createTempDirectory("models").toFile()
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "HEAD") {
                    return MockResponse().setResponseCode(302).setHeader("Location", "/cdn/file")
                        .setHeader("X-Linked-Size", payload.size.toString()).setHeader("X-Linked-Etag", "\"$sha256\"")
                }
                ranges += request.getHeader("Range")
                served++
                val range = request.getHeader("Range")?.removePrefix("bytes=")?.removeSuffix("-")?.toInt()
                val fail = failFirstBodyAt
                if (fail != null && served == 1) {
                    // Send only the first `fail` bytes then drop the connection.
                    return MockResponse().setResponseCode(200).setHeader("Content-Length", payload.size)
                        .setBody(Buffer().write(payload, 0, fail)).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
                }
                return if (range != null && !ignoreRange) MockResponse().setResponseCode(206).setBody(Buffer().write(payload, range, payload.size - range))
                else MockResponse().setResponseCode(200).setBody(Buffer().write(payload))
            }
        }
        server.start()
    }

    @AfterTest
    fun tearDown() { server.shutdown(); dir.deleteRecursively() }

    private fun spec(checksum: Checksum? = null, source: ChecksumSource = ChecksumSource.HUGGING_FACE_LFS) = ModelSpec(
        "m", ModelRole.TASK_LLM, "M", "", "llama.cpp", server.url("/file").toString(), "m.gguf", payload.size.toLong(),
        checksum, source, LicenseInfo("x", "y"), 1,
    )

    private fun downloader(free: Long = Long.MAX_VALUE) = ModelDownloader(OkHttpClient(), dir, { free }, safetyMarginBytes = 0)

    @Test
    fun `downloads and verifies against the Hugging Face LFS sha256`() = runTest {
        val d = downloader()
        val m = d.download(spec())
        assertTrue(m.verified)
        assertEquals(sha256, m.checksum!!.hex)
        assertTrue(payload.contentEquals(d.finalFile(spec()).readBytes()))
        assertEquals(m, d.installed(spec()))
    }

    @Test
    fun `interrupted download resumes with a Range request`() = runTest {
        failFirstBodyAt = 1_000_000
        val d = downloader()
        val first = runCatching { d.download(spec()) }.exceptionOrNull()
        assertTrue(first is DownloadFailure.Network, "got $first")
        assertTrue(d.partialBytes(spec()) > 0)
        val m = d.download(spec())
        assertTrue(m.verified)
        assertEquals("bytes=${d.finalFile(spec()).length() - (payload.size - ranges.last()!!.removePrefix("bytes=").removeSuffix("-").toInt())}-", ranges.last())
        assertTrue(payload.contentEquals(d.finalFile(spec()).readBytes()))
    }

    @Test
    fun `server ignoring Range restarts cleanly`() = runTest {
        failFirstBodyAt = 500_000; ignoreRange = true
        val d = downloader()
        runCatching { d.download(spec()) }
        assertTrue(d.download(spec()).verified)
        assertTrue(payload.contentEquals(d.finalFile(spec()).readBytes()))
    }

    @Test
    fun `checksum mismatch deletes the file`() = runTest {
        val d = downloader()
        val bad = spec(Checksum(HashAlgorithm.SHA256, "0".repeat(64)), ChecksumSource.PINNED)
        assertFailsWith<DownloadFailure.ChecksumMismatch> { d.download(bad) }
        assertFalse(d.finalFile(bad).exists()); assertFalse(d.partFile(bad).exists())
        assertNull(d.installed(bad))
    }

    @Test
    fun `insufficient storage fails before downloading`() = runTest {
        val d = downloader(free = 1_000_000)
        val e = assertFailsWith<DownloadFailure.InsufficientStorage> { d.download(spec()) }
        assertTrue(e.needed >= payload.size)
        assertEquals(0, served)
    }

    @Test
    fun `refuses unverifiable files unless explicitly allowed`() = runTest {
        val d = downloader()
        val s = spec(source = ChecksumSource.USER)
        assertFailsWith<DownloadFailure.NoChecksum> { d.download(s) }
        assertFalse(d.download(s, allowUnverified = true).verified)
    }

    @Test
    fun `cancellation keeps the partial file for resume`() = runTest {
        val d = downloader()
        var job: Job? = null
        job = launch {
            d.download(spec()) { e -> if (e is DownloadEvent.Progress && e.downloaded > 1_000_000) job!!.cancel() }
        }
        job.join()
        assertTrue(job.isCancelled)
        assertTrue(d.partialBytes(spec()) in 1..payload.size - 1)
        assertTrue(d.download(spec()).verified)
    }

    @Test
    fun `delete removes everything`() = runTest {
        val d = downloader()
        d.download(spec()); d.delete(spec())
        assertNull(d.installed(spec())); assertFalse(d.finalFile(spec()).exists())
    }
}

package com.example.podcastfetcher

import com.example.podcastfetcher.core.DownloadException
import com.example.podcastfetcher.core.EpisodeDownloader
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Area F — downloading: HTTP behaviour of [EpisodeDownloader] against deterministic fixtures.
 *
 * Every response is served by MockWebServer; no test touches the network, and none of them
 * sleeps: synchronization is either the blocking call itself or MockWebServer's takeRequest().
 */
class EpisodeDownloaderTest {

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var downloader: EpisodeDownloader
    private lateinit var client: OkHttpClient

    private val payload = ByteArray(10) { 'a'.code.plus(it).toByte() } // 10 distinct bytes
    private val progress = mutableListOf<Pair<Long, Long>>()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        // OkHttp's own retry would make request counts unpredictable; these tests exercise
        // the downloader's resume logic, so only that loop is allowed to retry.
        client = OkHttpClient.Builder().retryOnConnectionFailure(false).build()
        downloader = EpisodeDownloader(client)
        progress.clear()
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
    }

    private fun tempFile(name: String = "episode.mp3.part"): File = File(folder.root, name)

    private fun ok(body: ByteArray, code: Int = 200): MockResponse = MockResponse().apply {
        setResponseCode(code)
        setHeader("Content-Type", "audio/mpeg")
        setBody(okio.Buffer().write(body))
    }

    private fun download(
        url: String = server.url("/audio.mp3").toString(),
        file: File = tempFile(),
        expectedBytes: Long? = payload.size.toLong(),
    ) = downloader.download(
        url,
        file,
        expectedBytes,
        onProgress = { done, total -> progress += done to total },
    )

    private fun expectDownloadFailure(block: () -> Unit): DownloadException {
        try {
            block()
        } catch (expected: DownloadException) {
            return expected
        }
        fail("expected a DownloadException")
        throw AssertionError("unreachable")
    }

    // ------------------------------------------------------------------
    // Happy path and status codes
    // ------------------------------------------------------------------

    @Test
    fun `successful download writes the payload and reports progress`() {
        server.enqueue(ok(payload))
        val file = tempFile()

        download(file = file)

        assertArrayEquals(payload, file.readBytes())
        assertTrue("progress must be reported", progress.isNotEmpty())
        val (done, total) = progress.last()
        assertEquals(payload.size.toLong(), done)
        assertEquals(payload.size.toLong(), total)
        assertEquals(1, server.requestCount)
        assertEquals("/audio.mp3", server.takeRequest().path)
    }

    @Test
    fun `empty body with an expected size fails instead of storing nothing`() {
        server.enqueue(ok(ByteArray(0)))
        val file = tempFile()

        val error = expectDownloadFailure { download(file = file, expectedBytes = 5) }

        assertTrue(error.message!!, error.message!!.contains("0 of 5"))
        assertEquals("no retry when nothing was written", 1, server.requestCount)
        assertTrue("no bytes may be stored for an incomplete transfer", file.length() == 0L)
    }

    @Test
    fun `http 404 is reported as a download error`() {
        server.enqueue(MockResponse().setResponseCode(404))
        val file = tempFile()

        val error = expectDownloadFailure { download(file = file) }

        assertEquals("Server returned HTTP 404", error.message)
        assertFalse(file.exists())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `http 500 is reported as a server error`() {
        server.enqueue(MockResponse().setResponseCode(503))
        val file = tempFile()

        val error = expectDownloadFailure { download(file = file) }

        assertEquals("Server error (HTTP 503)", error.message)
        assertFalse(file.exists())
    }

    @Test
    fun `connection dropped before any byte fails without retrying into a corrupt file`() {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        val file = tempFile()

        expectDownloadFailure { download(file = file) }

        assertEquals("nothing was written, so there is nothing to resume", 1, server.requestCount)
        assertFalse(file.exists())
    }

    // ------------------------------------------------------------------
    // Resume / Range
    // ------------------------------------------------------------------

    @Test
    fun `partial file resumes with a range request and ends up complete`() {
        val file = tempFile()
        file.writeBytes(payload.copyOfRange(0, 5))
        // First attempt fails with an HTTP error (the partial file is left untouched), the
        // second attempt resumes with a Range request — the path a dropped transfer takes.
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(MockResponse().apply {
            setResponseCode(206)
            setHeader("Content-Range", "bytes 5-9/${payload.size}")
            setBody(okio.Buffer().write(payload.copyOfRange(5, 10)))
        })

        download(file = file)

        assertArrayEquals("the resumed file must equal the complete payload", payload, file.readBytes())
        assertEquals("the failed attempt must be retried once", 2, server.requestCount)
        assertEquals("first attempt already asked to resume", "bytes=5-",
            server.takeRequest().getHeader("Range"))
        assertEquals("second attempt resumes from the same offset", "bytes=5-",
            server.takeRequest().getHeader("Range"))
    }

    @Test
    fun `server answering 200 to a range request restarts the file from scratch`() {
        val file = tempFile()
        file.writeBytes(ByteArray(5) { 0 })
        server.enqueue(ok(payload)) // ignores the Range header, sends everything

        download(file = file)

        assertArrayEquals(payload, file.readBytes())
        assertEquals("bytes=5-", server.takeRequest().getHeader("Range"))
    }

    @Test
    fun `stale partial that already matches the expected size is discarded before the request`() {
        val file = tempFile()
        file.writeBytes(payload)
        server.enqueue(ok(payload))

        download(file = file)

        assertEquals("no Range header when starting over", null, server.takeRequest().getHeader("Range"))
        assertArrayEquals(payload, file.readBytes())
    }

    @Test
    fun `http 416 discards the unusable partial file`() {
        val file = tempFile()
        file.writeBytes(payload.copyOfRange(0, 5))
        server.enqueue(MockResponse().setResponseCode(416))

        val error = expectDownloadFailure { download(file = file) }

        assertEquals("Server rejected the resume request", error.message)
        assertFalse("the partial file must be deleted so the next attempt starts over", file.exists())
    }

    @Test
    fun `resume at the wrong offset is rejected`() {
        val file = tempFile()
        file.writeBytes(payload.copyOfRange(0, 5))
        server.enqueue(MockResponse().apply {
            setResponseCode(206)
            setHeader("Content-Range", "bytes 0-9/${payload.size}")
            setBody(okio.Buffer().write(payload))
        })

        val error = expectDownloadFailure { download(file = file) }

        assertEquals("Server resumed at the wrong offset", error.message)
        assertFalse(file.exists())
    }

    @Test
    fun `a valid Content-Range resumes exactly at the local offset`() {
        val file = tempFile()
        file.writeBytes(payload.copyOfRange(0, 5))
        server.enqueue(MockResponse().apply {
            setResponseCode(206)
            setHeader("Content-Range", "bytes 5-9/${payload.size}")
            setBody(okio.Buffer().write(payload.copyOfRange(5, 10)))
        })

        download(file = file)

        assertArrayEquals("the resumed file must equal the complete payload", payload, file.readBytes())
        assertEquals("bytes=5-", server.takeRequest().getHeader("Range"))
    }

    @Test
    fun `206 without Content-Range while resuming is rejected and the partial is discarded`() {
        val file = tempFile()
        file.writeBytes(payload.copyOfRange(0, 5))
        // A range request was sent, but the answer carries no offset to verify against.
        server.enqueue(MockResponse().apply {
            setResponseCode(206)
            setBody(okio.Buffer().write(payload.copyOfRange(5, 10)))
        })

        val error = expectDownloadFailure { download(file = file) }

        assertTrue(error.message!!, error.message!!.contains("Content-Range"))
        assertFalse("the unverifiable partial must be discarded, never appended to", file.exists())
        assertEquals("a discarded partial must not trigger a blind retry", 1, server.requestCount)
    }

    @Test
    fun `206 with a malformed Content-Range while resuming is rejected`() {
        val file = tempFile()
        file.writeBytes(payload.copyOfRange(0, 5))
        server.enqueue(MockResponse().apply {
            setResponseCode(206)
            setHeader("Content-Range", "bytes=not-a-range")
            setBody(okio.Buffer().write(payload.copyOfRange(5, 10)))
        })

        val error = expectDownloadFailure { download(file = file) }

        assertTrue(error.message!!, error.message!!.contains("Content-Range"))
        assertFalse(file.exists())
        assertEquals(1, server.requestCount)
    }

    // ------------------------------------------------------------------
    // Size verification, retries, redirects, cancellation
    // ------------------------------------------------------------------

    @Test
    fun `size mismatch fails after a bounded number of attempts`() {
        repeat(3) { server.enqueue(ok(payload.copyOfRange(0, 8))) } // 8 bytes instead of 10
        val file = tempFile()

        val error = expectDownloadFailure { download(file = file, expectedBytes = 10) }

        assertTrue(error.message!!, error.message!!.contains("8 of 10"))
        assertEquals("MAX_ATTEMPTS", 3, server.requestCount)
    }

    @Test
    fun `redirects are followed transparently`() {
        server.enqueue(MockResponse().apply {
            setResponseCode(302)
            setHeader("Location", "/real.mp3")
        })
        server.enqueue(ok(payload))
        val file = tempFile()

        download(file = file)

        assertArrayEquals(payload, file.readBytes())
        assertEquals(2, server.requestCount)
        assertEquals("/audio.mp3", server.takeRequest().path)
        assertEquals("/real.mp3", server.takeRequest().path)
    }

    @Test
    fun `cancelling the call surfaces as a download error`() {
        server.enqueue(ok(payload).setBodyDelay(30, TimeUnit.SECONDS))
        val file = tempFile()
        val canceller = EpisodeDownloader(client)
        val failure = arrayOfNulls<Throwable>(1)

        val worker = Thread {
            try {
                canceller.download(
                    server.url("/audio.mp3").toString(),
                    file,
                    payload.size.toLong(),
                    onProgress = { _, _ -> },
                )
            } catch (t: Throwable) {
                failure[0] = t
            }
        }
        worker.start()
        server.takeRequest() // the request is in flight; the body is still delayed
        client.dispatcher.cancelAll()
        worker.join(TimeUnit.SECONDS.toMillis(15))

        assertTrue("the download thread must finish after cancellation", !worker.isAlive)
        assertTrue("expected a DownloadException, got ${failure[0]}", failure[0] is DownloadException)
        assertTrue("a cancelled transfer must not leave data behind", file.length() == 0L)
    }

    @Test
    fun `a cancellation signal stops the download before any request`() {
        val file = tempFile()

        val error = expectDownloadFailure {
            downloader.download(
                server.url("/audio.mp3").toString(),
                file,
                payload.size.toLong(),
                { _, _ -> },
                isCancelled = { true },
            )
        }

        assertEquals(EpisodeDownloader.CANCELLED, error.message)
        assertEquals("a cancelled download must not hit the network", 0, server.requestCount)
        assertFalse("nothing may be created for a cancelled download", file.exists())
    }

    @Test
    fun `a cancellation signal aborts an in-flight transfer`() {
        // Headers arrive at once, the body only after two seconds: the transfer is in progress
        // when the cancellation signal fires.
        server.enqueue(ok(payload).setBodyDelay(2, TimeUnit.SECONDS))
        val file = tempFile()

        val error = expectDownloadFailure {
            downloader.download(
                server.url("/audio.mp3").toString(),
                file,
                payload.size.toLong(),
                { _, _ -> },
                isCancelled = { server.requestCount > 0 },
            )
        }

        assertEquals(EpisodeDownloader.CANCELLED, error.message)
        assertEquals(1, server.requestCount)
        assertTrue("an aborted transfer must not leave readable data", file.length() == 0L)
    }

    @Test
    fun `progress never exceeds the total reported by the server`() {
        server.enqueue(ok(payload))
        download(file = tempFile())

        progress.forEach { (done, total) ->
            assertTrue("done=$done must not exceed total=$total", total < 0 || done <= total)
        }
    }
}

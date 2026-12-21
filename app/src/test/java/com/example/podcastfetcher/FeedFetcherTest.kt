package com.example.podcastfetcher

import com.example.podcastfetcher.data.api.FeedFetcher
import com.example.podcastfetcher.data.api.FeedFetchResult
import com.example.podcastfetcher.data.parser.RssParser
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

/** Conditional GET, redirects, oversized bodies, HTTP errors and malformed URLs. */
class FeedFetcherTest {

    private lateinit var server: MockWebServer
    // android.util.Xml is a stub in plain JVM tests, so the fetcher gets the same real
    // pull parser the Robolectric tests get from the framework.
    private val fetcher = FeedFetcher(
        OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .followRedirects(true)
            .build(),
        parser = RssParser(parserFactory = { TestSupport.kxmlParser() }),
    )

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun feedUrl() = server.url("/feed.xml").toString()

    private fun ok(body: String): MockResponse = MockResponse()
        .setResponseCode(200)
        .setHeader("Content-Type", "application/rss+xml")
        .setBody(body)

    @Test
    fun `a valid feed is parsed and its validators are kept`() = runBlocking {
        server.enqueue(
            ok(TestFeeds.rss(items = listOf(TestFeeds.Item("ep-1"), TestFeeds.Item("ep-2"))))
                .setHeader("ETag", "\"v1\"")
                .setHeader("Last-Modified", "Mon, 01 Jan 2024 10:00:00 GMT"),
        )

        val result = fetcher.fetch(feedUrl())

        assertTrue("expected Success, got $result", result is FeedFetchResult.Success)
        result as FeedFetchResult.Success
        assertEquals("The Example Show", result.feed.title)
        assertEquals(2, result.feed.episodes.size)
        assertEquals("\"v1\"", result.etag)
        assertEquals("Mon, 01 Jan 2024 10:00:00 GMT", result.lastModified)
    }

    @Test
    fun `conditional headers are sent when validators are known`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(304))

        val result = fetcher.fetch(feedUrl(), etag = "\"v1\"", lastModified = "Mon, 01 Jan 2024 10:00:00 GMT")

        assertEquals(FeedFetchResult.NotModified, result)
        val request = server.takeRequest()
        assertEquals("\"v1\"", request.getHeader("If-None-Match"))
        assertEquals("Mon, 01 Jan 2024 10:00:00 GMT", request.getHeader("If-Modified-Since"))
    }

    @Test
    fun `a 304 without validators is still reported as not modified`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(304))
        assertEquals(FeedFetchResult.NotModified, fetcher.fetch(feedUrl()))
        assertNull(server.takeRequest().getHeader("If-None-Match"))
    }

    @Test
    fun `http errors become failures with the status code`() = runBlocking {
        for (code in listOf(404, 410, 500, 503)) {
            server.enqueue(MockResponse().setResponseCode(code))
            val result = fetcher.fetch(feedUrl())
            assertTrue("expected Failure for HTTP $code, got $result", result is FeedFetchResult.Failure)
            assertTrue("message was: ${(result as FeedFetchResult.Failure).message}",
                (result as FeedFetchResult.Failure).message.contains("$code"))
        }
    }

    @Test
    fun `an html page is rejected as not a podcast feed`() = runBlocking {
        server.enqueue(ok(TestFeeds.notAFeed()))
        val result = fetcher.fetch(feedUrl())
        assertTrue("expected Failure, got $result", result is FeedFetchResult.Failure)
        // The exact wording depends on where the document was rejected (root check vs. an empty
        // parsed feed); what matters for the user is that a page is refused with an explanation.
        val message = (result as FeedFetchResult.Failure).message
        assertTrue("message must explain the rejection, was: $message", message.isNotBlank())
    }

    @Test
    fun `an oversized feed is refused instead of buffered`() = runBlocking {
        server.enqueue(ok(TestFeeds.rss(items = (1..50).map { TestFeeds.Item("ep-$it") })))
        val result = fetcher.fetch(feedUrl(), maxBytes = 200)
        assertTrue("expected Failure, got $result", result is FeedFetchResult.Failure)
        assertTrue("message was: ${(result as FeedFetchResult.Failure).message}",
            (result as FeedFetchResult.Failure).message.contains("larger than"))
    }

    /**
     * A valid feed document padded with legal whitespace to exactly [targetBytes], so the size
     * limit can be tested on both sides of the real ceiling without a real-world megabyte feed.
     */
    private fun bodyOfSize(targetBytes: Int): String {
        val base = TestFeeds.rss(items = listOf(TestFeeds.Item("ep-1")))
        val pad = targetBytes - base.length
        require(pad >= 0) { "target $targetBytes smaller than the base feed" }
        return base.substringBefore("</channel>") + " ".repeat(pad) + base.substringAfter("</channel>")
    }

    @Test
    fun `a valid feed at exactly the supported limit is accepted`() = runBlocking {
        server.enqueue(ok(bodyOfSize(FeedFetcher.MAX_FEED_BYTES.toInt())))

        val result = fetcher.fetch(feedUrl())

        assertTrue("a document of exactly MAX_FEED_BYTES must pass, got $result",
            result is FeedFetchResult.Success)
        val success = result as FeedFetchResult.Success
        assertEquals("The Example Show", success.feed.title)
        assertEquals(1, success.feed.episodes.size)
    }

    @Test
    fun `a valid feed above the old 10 MB threshold is accepted, and an explicit 10 MB cap still refuses it`() = runBlocking {
        val elevenMb = bodyOfSize(11 * 1024 * 1024)

        server.enqueue(ok(elevenMb))
        val byDefault = fetcher.fetch(feedUrl())
        assertTrue("11 MB must subscribe under the new default limit, got $byDefault",
            byDefault is FeedFetchResult.Success)

        // The ceiling itself still works when a caller asks for the old value.
        server.enqueue(ok(elevenMb))
        val capped = fetcher.fetch(feedUrl(), maxBytes = 10L * 1024 * 1024)
        assertTrue("an explicit 10 MB cap must still refuse, got $capped",
            capped is FeedFetchResult.Failure)
        val cappedMessage = (capped as FeedFetchResult.Failure).message
        assertTrue("message was: $cappedMessage", cappedMessage.contains("larger than"))
    }

    @Test
    fun `a response over the supported limit is refused with a message that is not about audio`() = runBlocking {
        server.enqueue(ok(bodyOfSize(FeedFetcher.MAX_FEED_BYTES.toInt() + 4096)))

        val result = fetcher.fetch(feedUrl())

        assertTrue("expected Failure, got $result", result is FeedFetchResult.Failure)
        val message = (result as FeedFetchResult.Failure).message
        assertTrue("must state the limit, was: $message", message.contains("larger than") && message.contains("32 MB"))
        assertTrue("must say the limit is not about episode audio, was: $message",
            message.contains("does not apply to episode audio"))
    }

    @Test
    fun `size enforcement does not depend on Content-Length`() = runBlocking {
        // Chunked transfer: no Content-Length header at all. A small feed must pass…
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/rss+xml")
                .setChunkedBody(Buffer().writeUtf8(TestFeeds.rss()), 1024),
        )
        assertTrue("a small chunked feed must be accepted",
            fetcher.fetch(feedUrl()) is FeedFetchResult.Success)

        // …and an over-limit chunked feed must still be refused, because the cap is enforced
        // on the stream itself, never on a header the server controls.
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/rss+xml")
                .setChunkedBody(Buffer().writeUtf8(bodyOfSize(FeedFetcher.MAX_FEED_BYTES.toInt() + 4096)), 64 * 1024),
        )
        val overLimit = fetcher.fetch(feedUrl())
        assertTrue("an over-limit chunked feed must be refused, got $overLimit",
            overLimit is FeedFetchResult.Failure)
    }

    @Test
    fun `a truncated response is a failure, never a crash`() = runBlocking {
        // Cut mid-root-tag: nothing usable can be parsed, and the fetcher must answer with a
        // user-presentable Failure instead of throwing out of the subscribe flow.
        server.enqueue(ok(TestFeeds.rss(items = listOf(TestFeeds.Item("ep-1"))).take(60)))

        val result = fetcher.fetch(feedUrl())

        assertTrue("expected Failure for a truncated body, got $result",
            result is FeedFetchResult.Failure)
        val message = (result as FeedFetchResult.Failure).message
        assertTrue("message must explain the problem, was: $message", message.isNotBlank())
    }

    @Test
    fun `a redirect is followed to the real feed`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/moved.xml"))
        server.enqueue(ok(TestFeeds.rss()))

        val result = fetcher.fetch(feedUrl())

        assertTrue("expected Success, got $result", result is FeedFetchResult.Success)
        assertEquals("/feed.xml", server.takeRequest().path)
        assertEquals("/moved.xml", server.takeRequest().path)
    }

    /**
     * Regression: the request used to be built outside the guarded region, so a malformed feed
     * URL escaped as an IllegalArgumentException and left the Subscribe button disabled forever.
     */
    @Test
    fun `a malformed feed url is a result, never an exception`() = runBlocking {
        val result = fetcher.fetch("https://exa mple.com/feed.xml")
        assertTrue("expected Failure, got $result", result is FeedFetchResult.Failure)
        assertEquals(FeedFetcher.INVALID_URL, (result as FeedFetchResult.Failure).message)
    }

    @Test
    fun `a non http scheme is a result, never an exception`() = runBlocking {
        val result = fetcher.fetch("file:///etc/passwd")
        assertTrue("expected Failure, got $result", result is FeedFetchResult.Failure)
    }

    @Test
    fun `a connection failure is reported as a network error`() = runBlocking {
        server.shutdown()
        val result = fetcher.fetch(feedUrl())
        assertTrue("expected Failure, got $result", result is FeedFetchResult.Failure)
        assertTrue("message was: ${(result as FeedFetchResult.Failure).message}",
            (result as FeedFetchResult.Failure).message.contains("Network error"))
    }

    @Test
    fun `an empty body is rejected`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody(""))
        val result = fetcher.fetch(feedUrl())
        assertTrue("expected Failure, got $result", result is FeedFetchResult.Failure)
    }
}

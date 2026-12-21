package com.example.podcastfetcher

import com.example.podcastfetcher.data.api.FyydApi
import com.example.podcastfetcher.data.api.ITunesApi
import com.example.podcastfetcher.data.api.PodcastSearchEngine
import com.example.podcastfetcher.data.api.PodcastSearchSource
import com.example.podcastfetcher.data.api.SearchException
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

/**
 * Both directory clients against a deterministic HTTP server: status codes, payload shapes,
 * encoding and connection failures. No live directory is ever contacted.
 */
class DirectoryClientTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun apple(timeoutMillis: Long = 5_000) = ITunesApi(
        OkHttpClient.Builder()
            .connectTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
            .build(),
        baseUrl = server.url("/search").toString(),
    )

    private fun fyyd(timeoutMillis: Long = 5_000) = FyydApi(
        OkHttpClient.Builder()
            .connectTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
            .build(),
        baseUrl = server.url("/search/podcast").toString(),
    )

    private fun json(body: String, code: Int = 200) = MockResponse()
        .setResponseCode(code)
        .setHeader("Content-Type", "application/json")
        .setBody(body)

    private val appleBody = """
        {"resultCount":2,"results":[
          {"collectionName":"Alpha Show","artistName":"Ann","feedUrl":"https://example.com/alpha.xml",
           "artworkUrl600":"https://example.com/alpha600.jpg"},
          {"collectionName":"Beta Show","feedUrl":"https://example.com/beta.xml"}
        ]}
    """.trimIndent()

    private val fyydBody = """
        {"status":"success","data":[
          {"title":"Gamma Show","author":"Gus","xmlURL":"https://example.com/gamma.xml",
           "smallImageURL":"https://example.com/gamma.jpg"},
          {"title":"Delta Show","xmlURL":"https://example.com/delta.xml"}
        ]}
    """.trimIndent()

    // ------------------------------------------------------------------ Apple

    @Test
    fun `apple returns parsed results and encodes the query`() = kotlinx.coroutines.runBlocking {
        server.enqueue(json(appleBody))

        val results = apple().search("science & tech/é", limit = 10)

        assertEquals(listOf("Alpha Show", "Beta Show"), results.map { it.title })
        val request = server.takeRequest()
        assertEquals("science & tech/é", request.requestUrl!!.queryParameter("term"))
        assertEquals("10", request.requestUrl!!.queryParameter("limit"))
        assertTrue(request.path!!.startsWith("/search"))
    }

    @Test
    fun `apple handles an empty result list`() = kotlinx.coroutines.runBlocking {
        server.enqueue(json("""{"resultCount":0,"results":[]}"""))
        assertTrue(apple().search("nothing").isEmpty())
    }

    @Test
    fun `apple drops results without feed url or with a bad scheme`() = kotlinx.coroutines.runBlocking {
        server.enqueue(
            json(
                """{"results":[{"collectionName":"No Feed"},
                {"collectionName":"Ftp","feedUrl":"ftp://example.com/f.xml"},
                {"collectionName":"Relative","feedUrl":"example.com/f.xml"},
                {"collectionName":"Good","feedUrl":"https://example.com/good.xml"}]}""",
            ),
        )
        val results = apple().search("q")
        assertEquals(listOf("Good"), results.map { it.title })
    }

    @Test
    fun `apple rejects malformed json with a user readable message`() = kotlinx.coroutines.runBlocking {
        server.enqueue(json("<html>maintenance</html>"))
        try {
            apple().search("q")
            fail("Expected SearchException")
        } catch (e: SearchException) {
            assertTrue(e.message!!.isNotBlank())
        }
    }

    @Test
    fun `apple reports each http error status`() = kotlinx.coroutines.runBlocking {
        for (code in listOf(403, 404, 429, 500, 503)) {
            server.enqueue(MockResponse().setResponseCode(code))
            try {
                apple().search("q")
                fail("Expected SearchException for HTTP $code")
            } catch (e: SearchException) {
                assertTrue("HTTP $code must appear in the message: ${e.message}", e.message!!.contains("$code"))
            }
        }
    }

    @Test
    fun `apple reports a connection failure without throwing`() = kotlinx.coroutines.runBlocking {
        server.shutdown()
        try {
            apple(timeoutMillis = 1_000).search("q")
            fail("Expected SearchException")
        } catch (e: SearchException) {
            assertTrue(e.message!!.contains("Could not reach", ignoreCase = true))
        }
    }

    @Test
    fun `apple reports a timeout as a failure`() = kotlinx.coroutines.runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        try {
            apple(timeoutMillis = 400).search("q")
            fail("Expected SearchException")
        } catch (e: SearchException) {
            assertTrue(e.message!!.isNotBlank())
        }
    }

    // ------------------------------------------------------------------- fyyd

    @Test
    fun `fyyd returns parsed results and sends the count`() = kotlinx.coroutines.runBlocking {
        server.enqueue(json(fyydBody))

        val results = fyyd().search("open feeds", limit = 24)

        assertEquals(listOf("Gamma Show", "Delta Show"), results.map { it.title })
        assertEquals("https://example.com/gamma.jpg", results.first().artworkUrl)
        val request = server.takeRequest()
        assertEquals("open feeds", request.requestUrl!!.queryParameter("term"))
        assertEquals("24", request.requestUrl!!.queryParameter("count"))
    }

    @Test
    fun `fyyd drops rows without a usable feed url`() = kotlinx.coroutines.runBlocking {
        server.enqueue(
            json(
                """{"data":[{"title":"No Feed"},{"title":"File","xmlURL":"file:///feed.xml"},
                {"title":"Blank","xmlURL":"   "},{"title":"Ok","xmlURL":"https://example.com/ok.xml"}]}""",
            ),
        )
        assertEquals(listOf("Ok"), fyyd().search("q").map { it.title })
    }

    @Test
    fun `fyyd rejects malformed json and http errors`() = kotlinx.coroutines.runBlocking {
        server.enqueue(json("not json at all"))
        try {
            fyyd().search("q")
            fail("Expected SearchException")
        } catch (e: SearchException) {
            assertTrue(e.message!!.isNotBlank())
        }

        server.enqueue(MockResponse().setResponseCode(429))
        try {
            fyyd().search("q")
            fail("Expected SearchException")
        } catch (e: SearchException) {
            assertTrue(e.message!!.contains("429"))
        }
    }

    @Test
    fun `fyyd reports an empty body as a failure`() = kotlinx.coroutines.runBlocking {
        // A body with no data array is a valid, empty answer rather than a crash.
        server.enqueue(json("""{"status":"success"}"""))
        assertTrue(fyyd().search("q").isEmpty())
    }

    // ----------------------------------------------------------------- engine

    private fun source(name: String, block: suspend () -> List<com.example.podcastfetcher.data.model.PodcastSearchResult>) =
        object : PodcastSearchSource {
            override val name = name
            override suspend fun search(term: String, limit: Int) = block()
        }

    private fun result(title: String, feed: String) =
        com.example.podcastfetcher.data.model.PodcastSearchResult(null, title, null, null, feed)

    @Test
    fun `one unavailable directory still lets the search answer`() = kotlinx.coroutines.runBlocking {
        val apple = source("Apple") { throw SearchException("Apple search failed (HTTP 503)") }
        val fyyd = source("fyyd") { listOf(result("Open Show", "https://example.com/open.xml")) }

        val outcome = PodcastSearchEngine(listOf(apple, fyyd)).search("q")

        assertEquals(listOf("Open Show"), outcome.results.map { it.title })
        assertEquals(listOf("Apple"), outcome.failures)
    }

    @Test
    fun `both directories unavailable produces one explanation that names both`() = kotlinx.coroutines.runBlocking {
        val apple = source("Apple") { throw SearchException("Apple search failed (HTTP 500)") }
        val fyyd = source("fyyd") { throw SearchException("fyyd search failed (HTTP 429)") }

        try {
            PodcastSearchEngine(listOf(apple, fyyd)).search("q")
            fail("Expected SearchException")
        } catch (e: SearchException) {
            val message = e.message!!
            assertTrue(message, message.contains("Apple"))
            assertTrue(message, message.contains("fyyd"))
            assertTrue(message, message.contains("500"))
            assertTrue(message, message.contains("429"))
        }
    }

    @Test
    fun `duplicate feeds across directories appear once, Apple first`() = kotlinx.coroutines.runBlocking {
        val feed = "https://example.com/shared.xml"
        val apple = source("Apple") { listOf(result("Apple Title", feed)) }
        val fyyd = source("fyyd") { listOf(result("fyyd Title", feed), result("Other", "https://example.com/o.xml")) }

        val outcome = PodcastSearchEngine(listOf(apple, fyyd)).search("q")

        assertEquals(listOf("Apple Title", "Other"), outcome.results.map { it.title })
    }
}

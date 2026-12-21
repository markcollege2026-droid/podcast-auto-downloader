package com.example.podcastfetcher

import com.example.podcastfetcher.data.api.FyydApi
import com.example.podcastfetcher.data.api.ITunesApi
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Regression cover for the bug where every search reported "Could not reach Apple or fyyd".
 *
 * Both clients called `execute()` directly on the caller's dispatcher, and the search screen
 * launches from `viewModelScope` (Main). Android's socket layer then threw
 * `NetworkOnMainThreadException` for every query, so a perfect connection still produced a
 * failure. These tests record the thread the request actually ran on.
 */
class SearchNetworkingTest {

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

    private class RecordingClient {
        var requestThread: String? = null

        fun build(): OkHttpClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                requestThread = Thread.currentThread().name
                chain.proceed(chain.request())
            }
            .build()
    }

    private fun respondWith(body: String) {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(body),
        )
    }

    @Test
    fun `apple search never runs its request on the caller's thread`() = runBlocking {
        respondWith("""{"resultCount":0,"results":[]}""")
        val recorder = RecordingClient()
        val api = ITunesApi(recorder.build(), baseUrl = server.url("/search").toString())

        val caller = Thread.currentThread().name
        val results = api.search("daily news")

        assertTrue(results.isEmpty())
        assertNotNull("The client should have performed a request", recorder.requestThread)
        assertNotEquals(
            "Network I/O must not run on the thread that collects the UI state",
            caller,
            recorder.requestThread,
        )
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `fyyd search never runs its request on the caller's thread`() = runBlocking {
        respondWith("""{"status":"success","data":[]}""")
        val recorder = RecordingClient()
        val api = FyydApi(recorder.build(), baseUrl = server.url("/search/podcast").toString())

        val caller = Thread.currentThread().name
        val results = api.search("daily news")

        assertTrue(results.isEmpty())
        assertNotNull("The client should have performed a request", recorder.requestThread)
        assertNotEquals(
            "Network I/O must not run on the thread that collects the UI state",
            caller,
            recorder.requestThread,
        )
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `apple search sends the documented query shape`() = runBlocking {
        respondWith("""{"resultCount":0,"results":[]}""")
        val api = ITunesApi(OkHttpClient(), baseUrl = server.url("/search").toString())

        api.search("  the   daily  ", limit = 25)

        val request = server.takeRequest()
        val url = request.requestUrl!!
        assertEquals("podcast", url.queryParameter("media"))
        assertEquals("podcast", url.queryParameter("entity"))
        assertEquals("25", url.queryParameter("limit"))
        assertEquals("the   daily", url.queryParameter("term"))
        assertTrue(request.getHeader("Accept")!!.contains("json"))
    }

    @Test
    fun `fyyd search sends the documented query shape`() = runBlocking {
        respondWith("""{"status":"success","data":[]}""")
        val api = FyydApi(OkHttpClient(), baseUrl = server.url("/search/podcast").toString())

        api.search("the daily", limit = 24)

        val request = server.takeRequest()
        val url = request.requestUrl!!
        assertEquals("the daily", url.queryParameter("term"))
        assertEquals("24", url.queryParameter("count"))
    }

    @Test
    fun `an http error surfaces as a search exception and not as a crash`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(403))
        val api = ITunesApi(OkHttpClient(), baseUrl = server.url("/search").toString())

        try {
            api.search("anything")
            org.junit.Assert.fail("Expected SearchException")
        } catch (e: com.example.podcastfetcher.data.api.SearchException) {
            assertTrue(e.message!!.contains("403"))
        }
    }
}

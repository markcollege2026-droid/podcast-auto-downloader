package com.example.podcastfetcher

import com.example.podcastfetcher.data.api.PodcastSearchEngine
import com.example.podcastfetcher.data.api.PodcastSearchSource
import com.example.podcastfetcher.data.api.SearchException
import com.example.podcastfetcher.data.model.PodcastSearchResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class PodcastSearchEngineTest {

    private fun show(title: String, feed: String) =
        PodcastSearchResult(collectionId = null, title = title, author = null, artworkUrl = null, feedUrl = feed)

    private class FakeSource(
        override val name: String,
        private val results: List<PodcastSearchResult> = emptyList(),
        private val failure: Exception? = null,
        private val delayMs: Long = 0,
    ) : PodcastSearchSource {
        var calls = 0
        var lastTerm: String? = null
        var lastLimit: Int? = null

        override suspend fun search(term: String, limit: Int): List<PodcastSearchResult> {
            calls++
            lastTerm = term
            lastLimit = limit
            if (delayMs > 0) delay(delayMs)
            failure?.let { throw it }
            return results
        }
    }

    @Test
    fun `apple stays first and fyyd adds the shows apple missed`() = runTest {
        val apple = FakeSource("Apple", listOf(show("Apple Show", "https://apple.example.com/feed")))
        val fyyd = FakeSource("fyyd", listOf(show("Open Show", "https://open.example.com/feed")))

        val outcome = PodcastSearchEngine(listOf(apple, fyyd)).search("open feeds")

        assertEquals(listOf("Apple Show", "Open Show"), outcome.results.map { it.title })
        assertEquals(listOf("Apple", "fyyd"), outcome.answered)
        assertTrue(outcome.failures.isEmpty())
    }

    /**
     * The regression this engine exists for: a query Apple's catalogue does not answer still
     * finds its show in the open directory, instead of showing "No podcasts found".
     */
    @Test
    fun `a query apple misses is still answered by fyyd`() = runTest {
        val apple = FakeSource("Apple", emptyList())
        val fyyd = FakeSource("fyyd", listOf(show("Only In fyyd", "https://open.example.com/feed")))

        val outcome = PodcastSearchEngine(listOf(apple, fyyd)).search("the missing words")

        assertEquals(listOf("Only In fyyd"), outcome.results.map { it.title })
        assertTrue("An empty answer is not a failure", outcome.failures.isEmpty())
    }

    @Test
    fun `duplicate feeds collapse to the first source`() = runTest {
        val feed = "https://example.com/same-feed.xml"
        val apple = FakeSource("Apple", listOf(show("Apple Title", feed)))
        val fyyd = FakeSource("fyyd", listOf(show("fyyd Title", feed), show("Other", "https://other.example.com/feed")))

        val outcome = PodcastSearchEngine(listOf(apple, fyyd)).search("same")

        assertEquals(listOf("Apple Title", "Other"), outcome.results.map { it.title })
    }

    @Test
    fun `one failing source does not fail the search`() = runTest {
        val apple = FakeSource("Apple", failure = SearchException("Apple search failed (HTTP 503)"))
        val fyyd = FakeSource("fyyd", listOf(show("Open Show", "https://open.example.com/feed")))

        val outcome = PodcastSearchEngine(listOf(apple, fyyd)).search("anything")

        assertEquals(listOf("Open Show"), outcome.results.map { it.title })
        assertEquals(listOf("Apple"), outcome.failures)
        assertEquals(listOf("fyyd"), outcome.answered)
    }

    @Test
    fun `when every source fails the message names them and stays user presentable`() = runTest {
        val apple = FakeSource("Apple", failure = SearchException("Apple search failed (HTTP 403)"))
        val fyyd = FakeSource("fyyd", failure = SearchException("Could not reach fyyd. Check your connection."))

        try {
            PodcastSearchEngine(listOf(apple, fyyd)).search("anything")
            fail("Expected SearchException")
        } catch (e: SearchException) {
            val message = e.message!!
            assertTrue(message, message.contains("Apple"))
            assertTrue(message, message.contains("fyyd"))
            assertTrue(message, message.contains("Check your connection"))
        }
    }

    /**
     * The message used to claim a connection problem for every failure, which sent the user
     * looking for a network issue that did not exist. The real reason must survive.
     */
    @Test
    fun `a failure message keeps the real reason instead of blaming the connection`() = runTest {
        val apple = FakeSource("Apple", failure = SearchException("Search failed (HTTP 403)"))
        val fyyd = FakeSource("fyyd", failure = IllegalStateException("boom"))

        try {
            PodcastSearchEngine(listOf(apple, fyyd)).search("anything")
            fail("Expected SearchException")
        } catch (e: SearchException) {
            val message = e.message!!
            assertTrue(message, message.contains("HTTP 403"))
            assertTrue(message, message.contains("boom"))
        }
    }

    @Test
    fun `a query is trimmed and collapsed before any source sees it`() = runTest {
        val apple = FakeSource("Apple")
        val fyyd = FakeSource("fyyd")

        PodcastSearchEngine(listOf(apple, fyyd)).search("   The    Daily\tShow  ", limit = 12)

        assertEquals("The Daily Show", apple.lastTerm)
        assertEquals("The Daily Show", fyyd.lastTerm)
        assertEquals(12, apple.lastLimit)
        assertEquals(12, fyyd.lastLimit)
        assertEquals("The Daily Show", PodcastSearchEngine.normalizeQuery("  The   Daily Show "))
        assertEquals("", PodcastSearchEngine.normalizeQuery("    "))
    }

    @Test
    fun `a blank query never reaches the directories`() = runTest {
        val apple = FakeSource("Apple")
        val fyyd = FakeSource("fyyd")

        val outcome = PodcastSearchEngine(listOf(apple, fyyd)).search("   ")

        assertTrue(outcome.results.isEmpty())
        assertEquals(0, apple.calls)
        assertEquals(0, fyyd.calls)
    }

    @Test
    fun `sources are queried in parallel`() = runTest {
        val apple = FakeSource("Apple", listOf(show("A", "https://a.example.com/feed")), delayMs = 1_000)
        val fyyd = FakeSource("fyyd", listOf(show("B", "https://b.example.com/feed")), delayMs = 1_000)

        val outcome = PodcastSearchEngine(listOf(apple, fyyd)).search("slow")

        assertEquals(2, outcome.results.size)
        // Virtual time only reaches 1000 ms when both waits overlap instead of stacking to 2000.
        assertEquals("Sources must overlap instead of stacking", 1_000, testScheduler.currentTime)
    }
}

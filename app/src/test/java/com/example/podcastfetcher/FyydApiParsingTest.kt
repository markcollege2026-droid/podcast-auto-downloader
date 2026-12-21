package com.example.podcastfetcher

import com.example.podcastfetcher.data.api.FyydApi
import com.example.podcastfetcher.data.api.SearchException
import com.example.podcastfetcher.data.api.isHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class FyydApiParsingTest {

    @Test
    fun `only rows with a feed url and a title survive`() {
        val results = FyydApi.parseSearchResponse(TestSupport.fixture("fyyd_search.json"))

        // 6 rows: no feed URL, ftp:// feed, blank title and a duplicate are dropped.
        assertEquals(2, results.size)
        assertEquals(listOf("The Open Feed Show", "Thumb Only Show"), results.map { it.title })
    }

    @Test
    fun `artwork prefers the small cover and falls back to the thumb`() {
        val results = FyydApi.parseSearchResponse(TestSupport.fixture("fyyd_search.json"))

        assertEquals("https://open.example.com/small.jpg", results[0].artworkUrl)
        assertEquals("https://thumb.example.com/thumb.jpg", results[1].artworkUrl)
    }

    @Test
    fun `duplicate feeds keep the first occurrence`() {
        val results = FyydApi.parseSearchResponse(TestSupport.fixture("fyyd_search.json"))
        val feeds = results.map { it.feedUrl }
        assertEquals(feeds.distinct(), feeds)
        assertEquals(4242L, results[0].collectionId)
    }

    @Test
    fun `author is optional`() {
        val json = """
            {"data":[{"id":1,"title":"No Author Show","xmlURL":"https://example.com/feed.xml"}]}
        """.trimIndent()
        val results = FyydApi.parseSearchResponse(json)
        assertEquals(1, results.size)
        assertNull(results[0].author)
        assertNull(results[0].artworkUrl)
    }

    @Test
    fun `empty payload parses to an empty list`() {
        assertTrue(FyydApi.parseSearchResponse("""{"status":"success","data":[]}""").isEmpty())
        assertTrue(FyydApi.parseSearchResponse("""{"status":"success"}""").isEmpty())
    }

    @Test
    fun `malformed json raises a SearchException instead of crashing`() {
        try {
            FyydApi.parseSearchResponse("<html>not json</html>")
            fail("Expected SearchException")
        } catch (e: SearchException) {
            assertTrue(e.message!!.isNotBlank())
        }
    }

    @Test
    fun `feed url validation accepts only absolute http urls`() {
        assertTrue(isHttpUrl("https://example.com/feed.xml"))
        assertTrue(isHttpUrl("HTTP://example.com/feed.xml"))
        assertFalse(isHttpUrl("ftp://example.com/feed.xml"))
        assertFalse(isHttpUrl("example.com/feed.xml"))
        assertFalse(isHttpUrl(""))
    }
}

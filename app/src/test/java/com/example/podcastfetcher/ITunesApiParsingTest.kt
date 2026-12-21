package com.example.podcastfetcher

import com.example.podcastfetcher.data.api.ITunesApi
import com.example.podcastfetcher.data.api.SearchException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ITunesApiParsingTest {

    @Test
    fun `search response is parsed and results without a feed url are dropped`() {
        val results = ITunesApi.parseSearchResponse(TestSupport.fixture("itunes_search.json"))

        // 5 results in the fixture: 2 have no usable feedUrl (missing / ftp), 1 has no name.
        assertEquals(2, results.size)

        val first = results[0]
        assertEquals(1234567890L, first.collectionId)
        assertEquals("The Example Show", first.title)
        assertEquals("Jane Doe", first.author)
        assertEquals("https://feeds.example.com/example-show", first.feedUrl)
        assertEquals("https://example.com/art/600x600bb.jpg", first.artworkUrl)

        // artworkUrl600 is null -> falls back to artworkUrl100
        val second = results[1]
        assertEquals("Only Small Artwork", second.title)
        assertEquals("https://feeds.example.com/tiny", second.feedUrl)
        assertEquals("https://example.com/art/tiny100.jpg", second.artworkUrl)
    }

    @Test
    fun `items with no feed url, bad scheme or no name are excluded`() {
        val results = ITunesApi.parseSearchResponse(TestSupport.fixture("itunes_search.json"))
        val titles = results.map { it.title }
        assertTrue("No Feed Podcast" !in titles)
        assertTrue("Bad Feed Scheme" !in titles)
        assertEquals(2, titles.size)
    }

    @Test
    fun `empty results list parses to an empty list`() {
        val results = ITunesApi.parseSearchResponse("""{"resultCount":0,"results":[]}""")
        assertTrue(results.isEmpty())
    }

    @Test
    fun `unknown fields are ignored`() {
        val json = """
            {"resultCount":1,"results":[{
              "collectionName":"Unknown Fields Show",
              "artistName":"Someone",
              "feedUrl":"https://example.com/feed.xml",
              "someBrandNewField":{"nested":true},
              "artworkUrl100":"https://example.com/a.jpg"
            }]}
        """.trimIndent()
        val results = ITunesApi.parseSearchResponse(json)
        assertEquals(1, results.size)
        assertEquals("Unknown Fields Show", results.first().title)
        assertNull(results.first().collectionId)
    }

    @Test
    fun `malformed json raises a SearchException instead of crashing`() {
        try {
            ITunesApi.parseSearchResponse("<html>not json</html>")
            fail("Expected SearchException")
        } catch (e: SearchException) {
            assertTrue(e.message!!.isNotBlank())
        }
    }
}

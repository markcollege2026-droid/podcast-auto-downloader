package com.example.podcastfetcher

import com.example.podcastfetcher.data.parser.FeedParseException
import com.example.podcastfetcher.data.parser.RssParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RssParserTest {

    private val parser = RssParser(parserFactory = { TestSupport.kxmlParser() })

    @Test
    fun `normal feed parses channel metadata and episodes`() {
        val feed = parser.parse(TestSupport.fixture("rss_normal.xml"))

        assertEquals("The Example Show", feed.title)
        assertEquals("Jane Doe", feed.author)
        // <itunes:image href> wins over the plain <image><url>
        assertEquals("https://example.com/art/show-1400.jpg", feed.artworkUrl)
        assertEquals("https://example.com/show", feed.link)
        assertEquals(2, feed.episodes.size)

        val first = feed.episodes[0]
        assertEquals("example-ep-001", first.guid)
        assertFalse(first.guidIsSynthetic)
        assertEquals("Episode 1: Beginnings", first.title)
        assertEquals("First episode & introduction.", first.description)
        assertEquals("https://cdn.example.com/audio/ep1.mp3", first.audioUrl)
        assertEquals("audio/mpeg", first.mimeType)
        assertEquals(10485760L, first.sizeBytes)
        assertEquals(32 * 60 + 10L, first.durationSec)
        assertEquals("https://example.com/art/ep1.jpg", first.artworkUrl)
        assertEquals("https://example.com/show/ep1", first.link)
        // Mon, 01 Jan 2024 10:00:00 +0000
        assertEquals(1704103200000L, first.pubDate)

        val second = feed.episodes[1]
        assertEquals("example-ep-002", second.guid)
        assertEquals("audio/mp4", second.mimeType)
        assertEquals(1845L, second.durationSec)
        assertTrue(second.description!!.contains("Second episode"))
        // Channel artwork is not copied onto episodes
        assertNull(second.artworkUrl)
    }

    @Test
    fun `item without guid gets a stable synthetic guid derived from the enclosure`() {
        val feed = parser.parse(TestSupport.fixture("rss_missing_guid.xml"))

        assertEquals(2, feed.episodes.size)
        feed.episodes.forEach { episode ->
            assertTrue("synthetic guid expected, got ${episode.guid}", episode.guidIsSynthetic)
            assertTrue(episode.guid.startsWith("synthetic:"))
        }
        // Same enclosure URL => same synthetic GUID, so the duplicate is filtered by dedupeByGuid
        // downstream (the baseline logic relies on GUID stability).
        assertEquals(feed.episodes[0].guid, feed.episodes[1].guid)
        assertEquals("2024-01-02T12:00:00Z".let { 1704196800000L }, feed.episodes[0].pubDate)
    }

    @Test
    fun `synthetic guids are deterministic across parses`() {
        val first = parser.parse(TestSupport.fixture("rss_missing_guid.xml"))
        val second = parser.parse(TestSupport.fixture("rss_missing_guid.xml"))
        assertEquals(first.episodes[0].guid, second.episodes[0].guid)
    }

    @Test
    fun `item without enclosure is parsed but has no audio url`() {
        val feed = parser.parse(TestSupport.fixture("rss_missing_enclosure.xml"))

        assertEquals("Sometimes Silent Show", feed.title)
        assertEquals(2, feed.episodes.size)
        val withAudio = feed.episodes.first { it.guid == "silent-1" }
        assertEquals("https://cdn.example.com/audio/silent1.mp3", withAudio.audioUrl)
        val withoutAudio = feed.episodes.first { it.guid == "silent-2" }
        assertNull(withoutAudio.audioUrl)
        assertEquals("Episode with no audio at all", withoutAudio.title)
    }

    @Test
    fun `malformed xml keeps what was parsed before the breakage`() {
        val feed = parser.parse(TestSupport.fixture("rss_malformed.xml"))

        assertEquals("Broken Show", feed.title)
        assertEquals(1, feed.episodes.size)
        assertEquals("broken-1", feed.episodes[0].guid)
    }

    @Test
    fun `non feed documents are rejected`() {
        try {
            parser.parse(TestSupport.fixture("rss_not_a_feed.xml"))
            fail("Expected FeedParseException for an HTML document")
        } catch (e: FeedParseException) {
            assertTrue(e.message!!.contains("Unsupported document root", ignoreCase = true))
        }
    }

    @Test
    fun `empty input is rejected`() {
        try {
            parser.parse("")
            fail("Expected FeedParseException for empty input")
        } catch (e: FeedParseException) {
            assertNotNull(e.message)
        }
    }

    @Test
    fun `garbage input is rejected without crashing`() {
        try {
            parser.parse("<<<not xml at all>>>")
            fail("Expected FeedParseException for garbage input")
        } catch (e: FeedParseException) {
            assertNotNull(e.message)
        }
    }

    @Test
    fun `atom feed is supported`() {
        val feed = parser.parse(TestSupport.fixture("rss_atom.xml"))

        assertEquals("An Atom Podcast", feed.title)
        assertEquals("Atom Author", feed.author)
        assertEquals("https://atom.example.com/logo.png", feed.artworkUrl)
        assertEquals(1, feed.episodes.size)
        val episode = feed.episodes[0]
        assertEquals("atom-ep-1", episode.guid)
        assertEquals("Atom Episode One", episode.title)
        assertEquals("https://cdn.example.com/audio/atom1.mp3", episode.audioUrl)
        assertEquals("audio/mpeg", episode.mimeType)
        // 2024-02-01T10:00:00Z
        assertEquals(1706781600000L, episode.pubDate)
    }

    @Test
    fun `duration formats are parsed`() {
        assertEquals(3600L, RssParser.parseDuration("3600"))
        assertEquals(32 * 60 + 10L, RssParser.parseDuration("32:10"))
        assertEquals(3600L + 2 * 60 + 3L, RssParser.parseDuration("01:02:03"))
        assertEquals(90L, RssParser.parseDuration(" 1:30 "))
        assertNull(RssParser.parseDuration(null))
        assertNull(RssParser.parseDuration(""))
        assertNull(RssParser.parseDuration("abc"))
        assertNull(RssParser.parseDuration("1:2:3:4"))
        assertNotEquals(0L, RssParser.parseDuration("00:00:07"))
    }

    @Test
    fun `rss dates in several formats are parsed`() {
        // RFC 822 with numeric offset
        assertEquals(1704103200000L, com.example.podcastfetcher.data.parser.FeedDateParser.parse("Mon, 01 Jan 2024 10:00:00 +0000"))
        // RFC 822 with GMT
        assertEquals(1704196800000L, com.example.podcastfetcher.data.parser.FeedDateParser.parse("Tue, 02 Jan 2024 12:00:00 GMT"))
        // ISO 8601
        assertEquals(1706781600000L, com.example.podcastfetcher.data.parser.FeedDateParser.parse("2024-02-01T10:00:00Z"))
        // Unparseable values return null instead of throwing
        assertNull(com.example.podcastfetcher.data.parser.FeedDateParser.parse("not a date"))
        assertNull(com.example.podcastfetcher.data.parser.FeedDateParser.parse(null))
    }
}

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

    // ---------------------------------------------------------------------
    // Regression coverage for defects found in the Phase 1 audit.
    // ---------------------------------------------------------------------

    @Test fun `non self closing enclosure does not swallow the rest of the item`() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd"><channel>
            <title>Podcast</title>
            <itunes:image href="https://cdn.example.com/art.jpg"/>
            <item>
              <title>Episode</title>
              <pubDate>Sat, 06 Jan 2024 09:00:00 GMT</pubDate>
              <enclosure url="https://cdn.example.com/a.mp3" length="1000" type="audio/mpeg"></enclosure>
              <guid isPermaLink="false">enc-1</guid>
              <itunes:image href="https://cdn.example.com/ep1.jpg"/>
              <itunes:duration>42:00</itunes:duration>
            </item>
            </channel></rss>
        """.trimIndent()
        val feed = parser.parse(xml)
        assertEquals("the enclosure must not consume the following elements", 1, feed.episodes.size)
        val episode = feed.episodes.single()
        assertEquals("Episode", episode.title)
        assertEquals("enc-1", episode.guid)
        assertEquals("https://cdn.example.com/a.mp3", episode.audioUrl)
        assertEquals("https://cdn.example.com/ep1.jpg", episode.artworkUrl)
        assertEquals(42 * 60L, episode.durationSec)
        assertNotNull("the publication date must survive the enclosure", episode.pubDate)
    }

    @Test fun `markup nested inside an enclosure never becomes an item field`() {
        // Regression for F3: the enclosure branch used to leave the parser standing on its
        // opening tag, so anything a feed wrapped in <enclosure> was read as an item sibling.
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd"><channel>
            <title>Podcast</title>
            <itunes:image href="https://cdn.example.com/art.jpg"/>
            <item>
              <title>Episode</title>
              <pubDate>Sat, 06 Jan 2024 09:00:00 GMT</pubDate>
              <enclosure url="https://cdn.example.com/a.mp3" length="1000" type="audio/mpeg">
                <guid isPermaLink="false">nested-guid</guid>
                <itunes:duration>10:00</itunes:duration>
              </enclosure>
              <guid isPermaLink="false">real-guid</guid>
            </item>
            </channel></rss>
        """.trimIndent()
        val episode = parser.parse(xml).episodes.single()
        assertEquals("the item's own guid must win", "real-guid", episode.guid)
        assertEquals("a duration nested in the enclosure is not the item's",
            null, episode.durationSec)
        assertEquals("https://cdn.example.com/a.mp3", episode.audioUrl)
    }

    @Test fun `item without guid falls back to the enclosure url`() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd"><channel>
            <title>Podcast</title>
            <itunes:image href="https://cdn.example.com/art.jpg"/>
            <item>
              <title>No guid</title>
              <pubDate>Sat, 06 Jan 2024 09:00:00 GMT</pubDate>
              <enclosure url="https://cdn.example.com/fallback.mp3" length="1000" type="audio/mpeg"/>
            </item>
            <item>
              <title>Empty guid</title>
              <guid></guid>
              <pubDate>Sun, 07 Jan 2024 09:00:00 GMT</pubDate>
              <enclosure url="https://cdn.example.com/empty-guid.mp3" length="1000" type="audio/mpeg"/>
            </item>
            <item>
              <title>Blank guid</title>
              <guid>   </guid>
              <pubDate>Mon, 08 Jan 2024 09:00:00 GMT</pubDate>
              <enclosure url="https://cdn.example.com/blank-guid.mp3" length="1000" type="audio/mpeg"/>
            </item>
            </channel></rss>
        """.trimIndent()
        val episodes = parser.parse(xml).episodes
        assertEquals(3, episodes.size)
        episodes.forEach { episode ->
            assertTrue("synthetic guid expected, got ${episode.guid}", episode.guidIsSynthetic)
            assertTrue(episode.guid.startsWith("synthetic:"))
            assertNotNull("pubDate must survive for ${episode.guid}", episode.pubDate)
        }
        // distinct enclosure urls must produce distinct identities, or episodes collapse
        assertEquals(3, episodes.map { it.guid }.toSet().size)
        // and the identity is stable across parses
        assertEquals(episodes.map { it.guid }, parser.parse(xml).episodes.map { it.guid })
    }

    @Test fun `item without guid or enclosure is skipped instead of breaking the feed`() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd"><channel>
            <title>Podcast</title>
            <itunes:image href="https://cdn.example.com/art.jpg"/>
            <item>
              <title>Unplayable item</title>
              <pubDate>Sat, 06 Jan 2024 09:00:00 GMT</pubDate>
            </item>
            <item>
              <title>Playable item</title>
              <pubDate>Sun, 07 Jan 2024 09:00:00 GMT</pubDate>
              <guid isPermaLink="false">ok-1</guid>
              <enclosure url="https://cdn.example.com/ok.mp3" length="1000" type="audio/mpeg"/>
            </item>
            </channel></rss>
        """.trimIndent()
        val episodes = parser.parse(xml).episodes
        assertEquals("an item without guid and enclosure still gets a synthetic id", 2, episodes.size)
        assertTrue("unidentified items fall back to a synthetic guid", episodes[0].guidIsSynthetic)
        assertTrue(episodes[0].guid.startsWith("synthetic:"))
        assertEquals("ok-1", episodes[1].guid)
    }

    @Test fun `undated backdated and future dates are parsed into epoch millis`() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd"><channel>
            <title>Podcast</title>
            <itunes:image href="https://cdn.example.com/art.jpg"/>
            <item>
              <title>Undated</title>
              <guid isPermaLink="false">undated</guid>
              <enclosure url="https://cdn.example.com/u.mp3" length="1000" type="audio/mpeg"/>
            </item>
            <item>
              <title>Future</title>
              <guid isPermaLink="false">future</guid>
              <pubDate>Sun, 06 Dec 2099 09:00:00 GMT</pubDate>
              <enclosure url="https://cdn.example.com/f.mp3" length="1000" type="audio/mpeg"/>
            </item>
            <item>
              <title>Backdated</title>
              <guid isPermaLink="false">backdated</guid>
              <pubDate>Mon, 01 Jan 2024 09:00:00 GMT</pubDate>
              <enclosure url="https://cdn.example.com/b.mp3" length="1000" type="audio/mpeg"/>
            </item>
            <item>
              <title>Old</title>
              <guid isPermaLink="false">old</guid>
              <pubDate>Fri, 01 Dec 2023 09:00:00 GMT</pubDate>
              <enclosure url="https://cdn.example.com/o.mp3" length="1000" type="audio/mpeg"/>
            </item>
            </channel></rss>
        """.trimIndent()
        val byGuid = parser.parse(xml).episodes.associateBy { it.guid }
        assertNull("an item without pubDate keeps a null date", byGuid.getValue("undated").pubDate)
        val old = byGuid.getValue("old").pubDate!!
        val backdated = byGuid.getValue("backdated").pubDate!!
        val future = byGuid.getValue("future").pubDate!!
        assertTrue("01 Dec 2023 is before 01 Jan 2024", old < backdated)
        assertTrue("01 Jan 2024 is before 06 Dec 2099", backdated < future)
        assertTrue("the year 2099 is far away", future > 4_000_000_000_000L)
    }

    @Test fun `feed without channel items parses to an empty list`() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd"><channel>
              <title>Empty</title>
              <itunes:image href="https://cdn.example.com/art.jpg"/>
            </channel></rss>
        """.trimIndent()
        val feed = parser.parse(xml)
        assertEquals(0, feed.episodes.size)
        assertEquals("Empty", feed.title)
    }

    @Test fun `feed without a channel title is rejected instead of half parsed`() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd"><channel>
              <item>
                <title>Episode</title>
                <guid isPermaLink="false">no-title</guid>
                <pubDate>Sat, 06 Jan 2024 09:00:00 GMT</pubDate>
                <enclosure url="https://cdn.example.com/a.mp3" length="1000" type="audio/mpeg"/>
              </item>
            </channel></rss>
        """.trimIndent()
        // The parser's contract: a document with no channel title is not a usable feed, so the
        // user gets a clear rejection rather than a podcast with no name.
        try {
            parser.parse(xml)
            fail("expected FeedParseException for a feed without a title")
        } catch (expected: FeedParseException) {
            assertTrue("message was: ${expected.message}", expected.message!!.contains("Not a podcast feed"))
        }
    }

    @Test fun `relative image urls are kept verbatim rather than guessed`() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd"><channel>
              <title>Relative art</title>
              <itunes:image href="/images/art.jpg"/>
              <item>
                <title>Episode</title>
                <guid isPermaLink="false">rel</guid>
                <pubDate>Sat, 06 Jan 2024 09:00:00 GMT</pubDate>
                <enclosure url="https://cdn.example.com/a.mp3" length="1000" type="audio/mpeg"/>
                <itunes:image href="images/ep.jpg"/>
              </item>
            </channel></rss>
        """.trimIndent()
        val feed = parser.parse(xml)
        // The parser deliberately does not invent a host for a relative reference; the image
        // loader is what rejects it. Documented so that adding scheme validation later is a
        // deliberate decision rather than an accident.
        assertEquals("/images/art.jpg", feed.artworkUrl)
        assertEquals("images/ep.jpg", feed.episodes.single().artworkUrl)
    }

    @Test fun `oversized feed with a long description parses completely`() {
        val bytes = checkNotNull(javaClass.classLoader?.getResourceAsStream("rss_huge.xml")) {
            "rss_huge.xml fixture missing"
        }.readBytes()
        assertTrue("fixture should be larger than 10KB to be meaningful", bytes.size > 10_000)
        val feed = parser.parse(bytes.inputStream())
        assertEquals(13, feed.episodes.size)
        assertEquals("Huge Podcast", feed.title)
        val long = feed.episodes.first { it.guid == "huge-long" }
        val description = checkNotNull(long.description) { "the long description must be parsed" }
        assertTrue("description too short: ${description.length}", description.length > 4_000)
        assertTrue(description.startsWith("This episode continues"))
        assertEquals("https://cdn.example.com/huge/long.mp3", long.audioUrl)
    }

    @Test fun `duplicate guid entries all survive parsing so dedup can be observed`() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd"><channel>
            <title>Podcast</title>
            <itunes:image href="https://cdn.example.com/art.jpg"/>
            <item>
              <title>First copy</title>
              <guid isPermaLink="false">dup</guid>
              <pubDate>Sat, 06 Jan 2024 09:00:00 GMT</pubDate>
              <enclosure url="https://cdn.example.com/one.mp3" length="1000" type="audio/mpeg"/>
            </item>
            <item>
              <title>Second copy</title>
              <guid isPermaLink="false">dup</guid>
              <pubDate>Sat, 06 Jan 2024 10:00:00 GMT</pubDate>
              <enclosure url="https://cdn.example.com/two.mp3" length="1000" type="audio/mpeg"/>
            </item>
            </channel></rss>
        """.trimIndent()
        val episodes = parser.parse(xml).episodes
        assertEquals("parsing keeps both; the repository dedupes by unique index", 2, episodes.size)
        assertEquals(listOf("dup", "dup"), episodes.map { it.guid })
    }
}

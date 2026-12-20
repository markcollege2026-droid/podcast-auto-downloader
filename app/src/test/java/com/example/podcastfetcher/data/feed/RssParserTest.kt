package com.example.podcastfetcher.data.feed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.Instant

class RssParserTest {

    private fun load(name: String): String =
        requireNotNull(javaClass.classLoader?.getResourceAsStream("feeds/$name")) { "missing fixture $name" }
            .bufferedReader()
            .use { it.readText() }

    @Test
    fun normalFeedParsesChannelAndAllAudioItems() {
        val feed = RssParser.parse(load("normal.xml"))

        assertEquals("Example Show", feed.title)
        assertEquals(3, feed.items.size)

        val first = feed.items[0]
        assertEquals("Episode 3: Hello & Welcome", first.title)
        assertEquals("ep-003", first.guid)
        assertEquals("https://cdn.example.com/ep3.mp3", first.enclosureUrl)
        assertEquals("audio/mpeg", first.enclosureType)
        assertEquals(12345678L, first.enclosureLength)
        assertEquals(Instant.parse("2026-12-10T08:00:00Z").toEpochMilli(), first.pubDateMillis)
    }

    @Test
    fun numericOffsetDatesAndQueryStringsAreHandled() {
        val second = RssParser.parse(load("normal.xml")).items[1]

        assertEquals("ep-002", second.guid)
        assertEquals("https://cdn.example.com/ep2.m4a?token=abc", second.enclosureUrl)
        assertEquals("audio/x-m4a", second.enclosureType)
        assertEquals(Instant.parse("2026-12-03T08:00:00Z").toEpochMilli(), second.pubDateMillis)
    }

    @Test
    fun missingGuidFallsBackToLink() {
        val items = RssParser.parse(load("no_guid.xml")).items

        assertEquals(2, items.size)
        assertEquals("https://example.com/episodes/a", items[0].guid)
        assertEquals("https://example.com/episodes/a", items[0].link)
    }

    @Test
    fun missingGuidAndLinkFallsBackToEnclosureUrl() {
        val items = RssParser.parse(load("no_guid.xml")).items

        assertEquals("https://cdn.example.com/b.mp3", items[1].guid)
        assertNull(items[1].link)
    }

    @Test
    fun itemsWithoutAudioEnclosureAreSkipped() {
        val feed = RssParser.parse(load("no_enclosure.xml"))

        assertEquals(1, feed.items.size)
        assertEquals("Real episode", feed.items[0].title)
        assertEquals("audio-1", feed.items[0].guid)
    }

    @Test
    fun malformedFieldsAreTolerated() {
        val items = RssParser.parse(load("malformed_fields.xml")).items

        // Kept: sloppy-1, sloppy-3, sloppy-5. Skipped: empty url, ftp scheme.
        assertEquals(listOf("sloppy-1", "sloppy-3", "sloppy-5"), items.map { it.guid })

        val untitled = items[0]
        assertEquals("Untitled episode", untitled.title)
        assertNull(untitled.pubDateMillis)
        assertNull(untitled.enclosureLength)

        val untyped = items[1]
        assertNull(untyped.enclosureType)
        assertEquals("https://cdn.example.com/s3.mp3", untyped.enclosureUrl)

        assertNull(items[2].enclosureLength)
    }

    @Test
    fun brokenXmlThrowsFeedParseException() {
        assertThrows(FeedParseException::class.java) {
            RssParser.parse(load("malformed_xml.xml"))
        }
    }

    @Test
    fun nonFeedDocumentThrowsFeedParseException() {
        assertThrows(FeedParseException::class.java) {
            RssParser.parse("<html><body>hello</body></html>")
        }
    }
}

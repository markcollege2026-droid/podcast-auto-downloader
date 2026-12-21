package com.example.podcastfetcher

import com.example.podcastfetcher.data.model.EpisodeStatus
import com.example.podcastfetcher.data.model.ParsedEpisode
import com.example.podcastfetcher.data.model.ParsedFeed
import com.example.podcastfetcher.data.parser.FeedDateParser
import com.example.podcastfetcher.domain.EpisodeClassifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the "old episode shows up as new" bug.
 *
 * Real feeds (e.g. The Daily) contain RFC-822 dates with a single-digit day such as
 * "Wed, 9 Dec 2026 10:45:00 +0000". The parser used fixed-width "dd" patterns, so those dates
 * came back as null; [EpisodeClassifier] treats an undated unknown GUID as NEW, which put
 * years-old episodes in the Inbox as if they had just been published.
 */
class DateParsingRegressionTest {

    @Test
    fun `single digit day is parsed`() {
        // "Wed, 9 Dec 2026 10:45:00 +0000" (day 9, not 09)
        assertEquals(1796813100000L, FeedDateParser.parse("Wed, 9 Dec 2026 10:45:00 +0000"))
    }

    @Test
    fun `single digit day with a named zone is parsed`() {
        assertNotNull(FeedDateParser.parse("Wed, 9 Dec 2026 10:45:00 GMT"))
    }

    @Test
    fun `single digit hour is parsed`() {
        // "Wed, 9 Dec 2026 9:45:00 +0000" -> 09:45 UTC
        assertEquals(1796809500000L, FeedDateParser.parse("Wed, 9 Dec 2026 9:45:00 +0000"))
    }

    @Test
    fun `day only dates are parsed`() {
        assertNotNull(FeedDateParser.parse("Wed, 9 Dec 2026"))
        assertNotNull(FeedDateParser.parse("9 Dec 2026"))
    }

    @Test
    fun `two digit dates keep working`() {
        assertEquals(1704103200000L, FeedDateParser.parse("Mon, 01 Jan 2024 10:00:00 +0000"))
        assertEquals(1704196800000L, FeedDateParser.parse("Tue, 02 Jan 2024 12:00:00 GMT"))
        assertEquals(1706781600000L, FeedDateParser.parse("2024-02-01T10:00:00Z"))
    }

    @Test
    fun `an unparseable date still returns null instead of throwing`() {
        assertEquals(null, FeedDateParser.parse("not a date"))
        assertEquals(null, FeedDateParser.parse(null))
        assertEquals(null, FeedDateParser.parse("   "))
    }

    @Test
    fun `single digit dated episode in a check is ignored as old, not treated as new`() {
        val subscribeTime = 1_700_000_000_000L
        // 9 Dec 2026 is after this subscribe time, so use a date that is in the past instead.
        val old = "Wed, 9 Dec 2020 10:45:00 +0000"
        val pubDate = FeedDateParser.parse(old)
        assertNotNull("single-digit date must parse", pubDate)

        val feed = ParsedFeed(
            title = "The Daily",
            episodes = listOf(
                ParsedEpisode(
                    guid = "old-with-single-digit-day",
                    title = "Old episode",
                    pubDate = pubDate,
                    audioUrl = "https://cdn.example.com/old.mp3",
                ),
            ),
        )
        val classified = EpisodeClassifier.classifyNewEpisodes(feed, emptySet(), subscribeTime)

        assertEquals(1, classified.size)
        assertEquals(EpisodeStatus.IGNORED_OLD, classified.single().status)
        assertTrue(classified.none { it.status == EpisodeStatus.NEW })
    }

    @Test
    fun `a feed of single digit dated old items yields no inbox entries`() {
        val subscribeTime = 1_700_000_000_000L
        val raws = listOf(
            "Wed, 9 Dec 2020 10:45:00 +0000",
            "Tue, 8 Dec 2020 9:05:00 +0000",
            "Mon, 7 Dec 2020 23:59:00 +0000",
        )
        val feed = ParsedFeed(
            title = "The Daily",
            episodes = raws.mapIndexed { index, raw ->
                ParsedEpisode(
                    guid = "old-$index",
                    title = "Old $index",
                    pubDate = FeedDateParser.parse(raw),
                    audioUrl = "https://cdn.example.com/$index.mp3",
                )
            },
        )
        val classified = EpisodeClassifier.classifyNewEpisodes(feed, emptySet(), subscribeTime)
        assertTrue(
            "Every single-digit dated old episode must be IGNORED_OLD",
            classified.all { it.status == EpisodeStatus.IGNORED_OLD },
        )
    }
}

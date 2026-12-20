package com.example.podcastfetcher.domain

import com.example.podcastfetcher.domain.model.FeedItem
import org.junit.Assert.assertEquals
import org.junit.Test

class NewEpisodeDetectorTest {

    private fun item(guid: String) = FeedItem(
        guid = guid,
        title = "Title $guid",
        link = null,
        pubDateMillis = null,
        enclosureUrl = "https://cdn.example.com/$guid.mp3",
        enclosureType = "audio/mpeg",
        enclosureLength = null,
    )

    @Test
    fun onlyUnknownGuidsAreReturned() {
        val items = listOf(item("a"), item("b"), item("c"))

        val result = NewEpisodeDetector.findNew(items, knownGuids = setOf("a", "c"))

        assertEquals(listOf("b"), result.map { it.guid })
    }

    @Test
    fun everythingIsNewWhenNothingIsKnown() {
        val items = listOf(item("a"), item("b"))

        assertEquals(listOf("a", "b"), NewEpisodeDetector.findNew(items, emptySet()).map { it.guid })
    }

    @Test
    fun nothingIsNewWhenAllAreKnown() {
        assertEquals(emptyList<FeedItem>(), NewEpisodeDetector.findNew(listOf(item("a")), setOf("a")))
    }

    @Test
    fun duplicateGuidsInOneFeedAreReportedOnceInFeedOrder() {
        val items = listOf(item("b"), item("a"), item("b"))

        assertEquals(listOf("b", "a"), NewEpisodeDetector.findNew(items, emptySet()).map { it.guid })
    }

    @Test
    fun emptyFeedHasNoNewEpisodes() {
        assertEquals(emptyList<FeedItem>(), NewEpisodeDetector.findNew(emptyList(), setOf("x")))
    }
}

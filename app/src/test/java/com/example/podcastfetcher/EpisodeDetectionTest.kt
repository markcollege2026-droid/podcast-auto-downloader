package com.example.podcastfetcher

import com.example.podcastfetcher.data.model.EpisodeStatus
import com.example.podcastfetcher.data.model.ParsedEpisode
import com.example.podcastfetcher.data.model.ParsedFeed
import com.example.podcastfetcher.domain.EpisodeClassifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Area E — episode detection: how a feed is classified against what the database already knows.
 *
 * The rules under test are the ones the app actually implements:
 *  - a subscribe records every current episode as IGNORED_OLD (the baseline),
 *  - a later check only ever proposes episodes whose GUID is unknown,
 *  - an unknown episode published before the subscription (or undated-but-known) stays ignored,
 *  - duplicates inside one feed collapse to their first occurrence.
 *
 * Every timestamp is absolute, so no assertion depends on the wall clock.
 */
class EpisodeDetectionTest {

    private companion object {
        const val SUBSCRIBED_AT = 1704538800000L // Sun, 07 Jan 2024 09:00:00 GMT
        const val DAY = 24 * 60 * 60 * 1000L
    }

    private fun episode(
        guid: String,
        pubDate: Long? = SUBSCRIBED_AT + DAY,
        title: String = "Episode $guid",
    ) = ParsedEpisode(guid = guid, title = title, pubDate = pubDate)

    private fun feed(vararg episodes: ParsedEpisode) =
        ParsedFeed(title = "Podcast", episodes = episodes.toList())

    // ------------------------------------------------------------------
    // Baseline (what a fresh subscription stores)
    // ------------------------------------------------------------------

    @Test
    fun `the baseline marks every episode as ignored`() {
        val baseline = EpisodeClassifier.baseline(feed(episode("a"), episode("b")))

        assertEquals(2, baseline.size)
        assertTrue(baseline.all { it.status == EpisodeStatus.IGNORED_OLD })
        assertEquals(listOf("a", "b"), baseline.map { it.episode.guid })
    }

    @Test
    fun `the baseline keeps only the first occurrence of a duplicated guid`() {
        val baseline = EpisodeClassifier.baseline(
            feed(episode("dup"), episode("dup", title = "second copy"), episode("other")),
        )

        assertEquals(listOf("dup", "other"), baseline.map { it.episode.guid })
        assertTrue(baseline.all { it.status == EpisodeStatus.IGNORED_OLD })
    }

    @Test
    fun `the baseline drops episodes without any guid`() {
        val baseline = EpisodeClassifier.baseline(
            feed(episode(""), episode("has-guid")),
        )

        assertEquals(listOf("has-guid"), baseline.map { it.episode.guid })
    }

    // ------------------------------------------------------------------
    // Later checks
    // ------------------------------------------------------------------

    @Test
    fun `an unknown guid published after subscribing is new`() {
        val classified = EpisodeClassifier.classifyNewEpisodes(
            feed(episode("fresh", pubDate = SUBSCRIBED_AT + 5_000)),
            knownGuids = emptySet(),
            subscribedAt = SUBSCRIBED_AT,
        )

        assertEquals(1, classified.size)
        assertEquals(EpisodeStatus.NEW, classified.single().status)
        assertEquals("fresh", classified.single().episode.guid)
    }

    @Test
    fun `a known guid is never proposed again`() {
        val classified = EpisodeClassifier.classifyNewEpisodes(
            feed(episode("known", pubDate = SUBSCRIBED_AT + 5_000)),
            knownGuids = setOf("known"),
            subscribedAt = SUBSCRIBED_AT,
        )

        assertTrue("known episodes must not be re-inserted", classified.isEmpty())
    }

    @Test
    fun `an unknown episode published before the subscription stays ignored`() {
        val classified = EpisodeClassifier.classifyNewEpisodes(
            feed(episode("late-arrival", pubDate = SUBSCRIBED_AT - DAY)),
            knownGuids = emptySet(),
            subscribedAt = SUBSCRIBED_AT,
        )

        assertEquals(1, classified.size)
        assertEquals(EpisodeStatus.IGNORED_OLD, classified.single().status)
    }

    @Test
    fun `an episode published exactly at subscription time is new`() {
        val classified = EpisodeClassifier.classifyNewEpisodes(
            feed(episode("on-the-line", pubDate = SUBSCRIBED_AT)),
            knownGuids = emptySet(),
            subscribedAt = SUBSCRIBED_AT,
        )

        assertEquals(EpisodeStatus.NEW, classified.single().status)
    }

    @Test
    fun `an undated unknown episode counts as new`() {
        val classified = EpisodeClassifier.classifyNewEpisodes(
            feed(episode("undated", pubDate = null)),
            knownGuids = emptySet(),
            subscribedAt = SUBSCRIBED_AT,
        )

        assertEquals(EpisodeStatus.NEW, classified.single().status)
    }

    @Test
    fun `a future dated episode counts as new`() {
        val classified = EpisodeClassifier.classifyNewEpisodes(
            feed(episode("future", pubDate = SUBSCRIBED_AT + 30 * DAY)),
            knownGuids = emptySet(),
            subscribedAt = SUBSCRIBED_AT,
        )

        assertEquals(EpisodeStatus.NEW, classified.single().status)
    }

    @Test
    fun `a backdated episode that was already in the baseline stays ignored`() {
        val baseline = EpisodeClassifier.baseline(
            feed(episode("old", pubDate = SUBSCRIBED_AT - 10 * DAY)),
        )
        val known = baseline.map { it.episode.guid }.toSet()

        val later = EpisodeClassifier.classifyNewEpisodes(
            feed(
                episode("old", pubDate = SUBSCRIBED_AT - 10 * DAY),
                episode("new-one", pubDate = SUBSCRIBED_AT + DAY),
            ),
            knownGuids = known,
            subscribedAt = SUBSCRIBED_AT,
        )

        assertEquals(listOf("new-one"), later.map { it.episode.guid })
        assertEquals(EpisodeStatus.NEW, later.single().status)
    }

    @Test
    fun `a duplicated guid inside one feed survives only once`() {
        val classified = EpisodeClassifier.classifyNewEpisodes(
            feed(
                episode("dup", pubDate = SUBSCRIBED_AT + DAY),
                episode("dup", pubDate = SUBSCRIBED_AT + 2 * DAY, title = "second copy"),
            ),
            knownGuids = emptySet(),
            subscribedAt = SUBSCRIBED_AT,
        )

        assertEquals(1, classified.size)
        assertEquals("first copy must win", "Episode dup", classified.single().episode.title)
    }

    @Test
    fun `reordered episodes that are all known produce nothing`() {
        val known = setOf("one", "two", "three")
        val classified = EpisodeClassifier.classifyNewEpisodes(
            feed(
                episode("three", pubDate = SUBSCRIBED_AT + DAY),
                episode("one", pubDate = SUBSCRIBED_AT + 2 * DAY),
                episode("two", pubDate = SUBSCRIBED_AT + 3 * DAY),
            ),
            knownGuids = known,
            subscribedAt = SUBSCRIBED_AT,
        )

        assertTrue("a reordered feed must not resurrect old episodes", classified.isEmpty())
    }

    @Test
    fun `repeated checks of the same feed are deterministic`() {
        val document = feed(
            episode("known"),
            episode("fresh", pubDate = SUBSCRIBED_AT + DAY),
            episode("late", pubDate = SUBSCRIBED_AT - DAY),
        )
        val first = EpisodeClassifier.classifyNewEpisodes(document, setOf("known"), SUBSCRIBED_AT)
        val second = EpisodeClassifier.classifyNewEpisodes(document, setOf("known"), SUBSCRIBED_AT)

        assertEquals(
            first.map { it.episode.guid to it.status },
            second.map { it.episode.guid to it.status },
        )
        assertEquals(listOf("fresh", "late"), first.map { it.episode.guid })
        assertEquals(EpisodeStatus.NEW, first[0].status)
        assertEquals(EpisodeStatus.IGNORED_OLD, first[1].status)
    }

    @Test
    fun `only the unknown half of a mixed feed is proposed`() {
        val classified = EpisodeClassifier.classifyNewEpisodes(
            feed(
                episode("stored", pubDate = SUBSCRIBED_AT + DAY),
                episode("surprise", pubDate = SUBSCRIBED_AT + 2 * DAY),
                episode("archived", pubDate = SUBSCRIBED_AT - DAY),
            ),
            knownGuids = setOf("stored"),
            subscribedAt = SUBSCRIBED_AT,
        )

        assertEquals(listOf("surprise", "archived"), classified.map { it.episode.guid })
        assertEquals(listOf(EpisodeStatus.NEW, EpisodeStatus.IGNORED_OLD), classified.map { it.status })
    }
}

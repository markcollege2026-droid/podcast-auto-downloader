package com.example.podcastfetcher

import com.example.podcastfetcher.data.model.EpisodeStatus
import com.example.podcastfetcher.data.model.ParsedEpisode
import com.example.podcastfetcher.data.model.ParsedFeed
import com.example.podcastfetcher.domain.EpisodeClassifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "Only since I installed" baseline logic: existing episodes are IGNORED_OLD at subscribe time,
 * only GUIDs discovered later become NEW, and an unknown GUID older than the subscription is
 * still ignored.
 */
class BaselineLogicTest {

    private fun episode(guid: String, pubDate: Long?, audio: String? = "https://cdn.example.com/$guid.mp3") =
        ParsedEpisode(
            guid = guid,
            title = "Episode $guid",
            pubDate = pubDate,
            audioUrl = audio,
        )

    private fun feed(vararg episodes: ParsedEpisode) = ParsedFeed(title = "Test Show", episodes = episodes.toList())

    private val subscribeTime = 1_700_000_000_000L
    private val day = 24 * 60 * 60 * 1000L

    @Test
    fun `baseline marks every existing episode as ignored old`() {
        val f = feed(
            episode("old-1", subscribeTime - 30 * day),
            episode("old-2", subscribeTime - 10 * day),
            episode("old-3", subscribeTime - day),
        )
        val baseline = EpisodeClassifier.baseline(f)

        assertEquals(3, baseline.size)
        assertTrue(baseline.all { it.status == EpisodeStatus.IGNORED_OLD })
        // None of them is NEW, so none reaches the Inbox.
        assertTrue(baseline.none { it.status == EpisodeStatus.NEW })
    }

    @Test
    fun `episode published after subscribing becomes new on a later check`() {
        val baselineFeed = feed(episode("old-1", subscribeTime - day))
        val knownGuids = EpisodeClassifier.baseline(baselineFeed).map { it.episode.guid }.toSet()

        val laterFeed = feed(
            episode("old-1", subscribeTime - day),
            episode("new-1", subscribeTime + day),
        )
        val classified = EpisodeClassifier.classifyNewEpisodes(laterFeed, knownGuids, subscribeTime)

        assertEquals(1, classified.size)
        assertEquals("new-1", classified[0].episode.guid)
        assertEquals(EpisodeStatus.NEW, classified[0].status)
    }

    @Test
    fun `known baseline guids never become new again even if republished`() {
        val baselineFeed = feed(episode("old-1", subscribeTime - day))
        val knownGuids = EpisodeClassifier.baseline(baselineFeed).map { it.episode.guid }.toSet()

        val laterFeed = feed(episode("old-1", subscribeTime + day)) // same guid, newer date
        val classified = EpisodeClassifier.classifyNewEpisodes(laterFeed, knownGuids, subscribeTime)

        assertTrue(classified.isEmpty())
    }

    @Test
    fun `unknown guid with an older pubDate is ignored as a safety net`() {
        val laterFeed = feed(episode("late-arriving-old", subscribeTime - 5 * day))
        val classified = EpisodeClassifier.classifyNewEpisodes(laterFeed, emptySet(), subscribeTime)

        assertEquals(1, classified.size)
        assertEquals(EpisodeStatus.IGNORED_OLD, classified[0].status)
    }

    @Test
    fun `episode exactly at subscribe time counts as new`() {
        val laterFeed = feed(episode("boundary", subscribeTime))
        val classified = EpisodeClassifier.classifyNewEpisodes(laterFeed, emptySet(), subscribeTime)
        assertEquals(EpisodeStatus.NEW, classified.single().status)
    }

    @Test
    fun `episode without a pubDate counts as new when its guid is unknown`() {
        val laterFeed = feed(episode("no-date", null))
        val classified = EpisodeClassifier.classifyNewEpisodes(laterFeed, emptySet(), subscribeTime)
        assertEquals(EpisodeStatus.NEW, classified.single().status)
    }

    @Test
    fun `duplicate guids inside one feed are collapsed`() {
        val f = feed(
            episode("dup", subscribeTime + day),
            episode("dup", subscribeTime + day),
            episode("other", subscribeTime + day),
        )
        val classified = EpisodeClassifier.classifyNewEpisodes(f, emptySet(), subscribeTime)
        assertEquals(listOf("dup", "other"), classified.map { it.episode.guid })
    }

    @Test
    fun `blank guids are dropped`() {
        val f = feed(episode("", subscribeTime + day), episode("ok", subscribeTime + day))
        val classified = EpisodeClassifier.classifyNewEpisodes(f, emptySet(), subscribeTime)
        assertEquals(listOf("ok"), classified.map { it.episode.guid })
    }

    @Test
    fun `subsequent checks only report episodes that are still unknown`() {
        val baseline = EpisodeClassifier.baseline(feed(episode("old-1", subscribeTime - day)))
        var known = baseline.map { it.episode.guid }.toSet()

        // Check 2 finds one new episode.
        val check2 = EpisodeClassifier.classifyNewEpisodes(
            feed(episode("old-1", subscribeTime - day), episode("new-1", subscribeTime + day)),
            known,
            subscribeTime,
        )
        assertEquals(listOf("new-1"), check2.map { it.episode.guid })
        known = known + check2.map { it.episode.guid }

        // Check 3 sees the same feed plus one more: only the newest one is reported.
        val check3 = EpisodeClassifier.classifyNewEpisodes(
            feed(
                episode("old-1", subscribeTime - day),
                episode("new-1", subscribeTime + day),
                episode("new-2", subscribeTime + 2 * day),
            ),
            known,
            subscribeTime,
        )
        assertEquals(listOf("new-2"), check3.map { it.episode.guid })
    }
}

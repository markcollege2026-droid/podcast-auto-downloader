package com.example.podcastfetcher.domain

import com.example.podcastfetcher.data.model.EpisodeStatus
import com.example.podcastfetcher.data.model.ParsedEpisode
import com.example.podcastfetcher.data.model.ParsedFeed

/** An episode from a feed together with the status it should get in the local database. */
data class ClassifiedEpisode(
    val episode: ParsedEpisode,
    val status: EpisodeStatus,
)

/**
 * Pure "only since I installed" logic. No Android or database dependencies so it can be
 * unit tested directly.
 *
 * Rules:
 *  1. When the user subscribes, every episode already in the feed is recorded as IGNORED_OLD
 *     (the baseline). Those never reach the Inbox and never notify.
 *  2. On later checks, an episode is NEW only when its GUID is unknown to the database.
 *  3. As a safety net, an unknown GUID whose pubDate is earlier than the subscription time
 *     is also IGNORED_OLD (e.g. a feed that added an old episode late).
 */
object EpisodeClassifier {

    /** The baseline recorded at subscribe time: everything becomes IGNORED_OLD. */
    fun baseline(feed: ParsedFeed): List<ClassifiedEpisode> =
        dedupeByGuid(feed.episodes).map { ClassifiedEpisode(it, EpisodeStatus.IGNORED_OLD) }

    /**
     * Classifies the episodes of a feed fetched after subscribing.
     *
     * @param knownGuids every GUID already stored for the podcast (baseline + previously seen)
     * @param subscribedAt epoch millis when the user subscribed
     */
    fun classifyNewEpisodes(
        feed: ParsedFeed,
        knownGuids: Set<String>,
        subscribedAt: Long,
    ): List<ClassifiedEpisode> {
        val seen = knownGuids.toMutableSet()
        val result = ArrayList<ClassifiedEpisode>()
        for (episode in dedupeByGuid(feed.episodes)) {
            if (!seen.add(episode.guid)) continue // already known (or duplicated in the feed)
            val isNew = episode.pubDate == null || episode.pubDate >= subscribedAt
            result += ClassifiedEpisode(
                episode = episode,
                status = if (isNew) EpisodeStatus.NEW else EpisodeStatus.IGNORED_OLD,
            )
        }
        return result
    }

    /** Keeps the first occurrence of every GUID; episodes without a GUID are dropped. */
    fun dedupeByGuid(episodes: List<ParsedEpisode>): List<ParsedEpisode> {
        val seen = HashSet<String>(episodes.size)
        return episodes.filter { it.guid.isNotBlank() && seen.add(it.guid) }
    }
}

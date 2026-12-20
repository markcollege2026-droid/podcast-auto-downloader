package com.example.podcastfetcher.domain

import com.example.podcastfetcher.domain.model.FeedItem

/**
 * Decides which feed items are new. An item is new when its GUID has never been stored.
 * Duplicate GUIDs inside one feed are reported only once, in feed order.
 */
object NewEpisodeDetector {
    fun findNew(items: List<FeedItem>, knownGuids: Set<String>): List<FeedItem> {
        val seen = HashSet<String>()
        val result = mutableListOf<FeedItem>()
        for (item in items) {
            if (item.guid in knownGuids) continue
            if (!seen.add(item.guid)) continue
            result += item
        }
        return result
    }
}

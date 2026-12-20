package com.example.podcastfetcher.domain.model

/** Lifecycle of one episode's audio file. */
enum class EpisodeStatus { DISCOVERED, DOWNLOADING, DOWNLOADED, FAILED }

/** What to do with the episodes that were already in the feed on the first successful fetch. */
enum class FirstRunChoice { FUTURE_ONLY, LATEST_N, ALL }

/** Check intervals offered in Settings. Values are minutes; 15 is WorkManager's minimum. */
enum class CheckInterval(val minutes: Long, val label: String) {
    M15(15, "Every 15 minutes"),
    M30(30, "Every 30 minutes"),
    H1(60, "Every hour"),
    H3(180, "Every 3 hours"),
    H6(360, "Every 6 hours"),
    H12(720, "Every 12 hours"),
    H24(1440, "Every 24 hours");

    companion object {
        fun fromMinutes(minutes: Long): CheckInterval = entries.firstOrNull { it.minutes == minutes } ?: H1
    }
}

/** One <item> of the feed that has a usable audio enclosure. */
data class FeedItem(
    val guid: String,
    val title: String,
    val link: String?,
    val pubDateMillis: Long?,
    val enclosureUrl: String,
    val enclosureType: String?,
    val enclosureLength: Long?,
)

data class ParsedFeed(
    val title: String?,
    val items: List<FeedItem>,
)

/** Persisted user settings plus bookkeeping about the single supported feed. */
data class AppSettings(
    val feedUrl: String = "",
    val intervalMinutes: Long = CheckInterval.H1.minutes,
    val wifiOnly: Boolean = true,
    val chargingOnly: Boolean = false,
    val podcastTitle: String? = null,
    val etag: String? = null,
    val lastModified: String? = null,
    val lastCheckMillis: Long? = null,
    val lastError: String? = null,
    /** False until the user answers the first-run question for the initial feed snapshot. */
    val firstRunDone: Boolean = false,
)

/** UI- and domain-facing view of an episode row. */
data class Episode(
    val guid: String,
    val title: String,
    val pubDateMillis: Long?,
    val enclosureUrl: String,
    val enclosureType: String?,
    val status: EpisodeStatus,
    val pendingFirstRun: Boolean,
    val fileUri: String?,
    val fileName: String?,
    val errorMessage: String?,
)

/** Result of a conditional feed request. */
sealed interface FeedFetchResult {
    data object NotModified : FeedFetchResult
    data class Fetched(
        val feed: ParsedFeed,
        val etag: String?,
        val lastModified: String?,
    ) : FeedFetchResult

    data class Failed(val message: String, val retryable: Boolean) : FeedFetchResult
}

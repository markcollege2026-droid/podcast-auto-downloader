package com.example.podcastfetcher.data.model

/** Status flow of an episode row in the local database. */
enum class EpisodeStatus {
    /** Part of the baseline recorded when the podcast was subscribed. Never shown in the Inbox. */
    IGNORED_OLD,

    /** Discovered after subscribing and not handled yet: this is what the Inbox shows. */
    NEW,

    /** User knocked it off the Inbox. Kept in the DB so it never comes back as "new". */
    DISMISSED,

    /** A download worker is currently running for this episode. */
    DOWNLOADING,

    /** The file exists locally. */
    DOWNLOADED,

    /** The download failed. The Inbox/Downloaded tab offers a Retry action. */
    FAILED,

    /** The user shared the file and picked a target; the file is kept until resolved. */
    SHARE_PENDING,

    /** The user confirmed the transfer and the local file was deleted. Row is kept. */
    SHARED_AND_DELETED,
}

/** A parsed item from an RSS/Atom feed. Pure data, no Android dependencies. */
data class ParsedEpisode(
    val guid: String,
    val guidIsSynthetic: Boolean = false,
    val title: String,
    val description: String? = null,
    val pubDate: Long? = null,
    val audioUrl: String? = null,
    val mimeType: String? = null,
    val sizeBytes: Long? = null,
    val durationSec: Long? = null,
    val artworkUrl: String? = null,
    val link: String? = null,
)

/** The parsed channel of an RSS/Atom feed. */
data class ParsedFeed(
    val title: String?,
    val author: String? = null,
    val artworkUrl: String? = null,
    val link: String? = null,
    val episodes: List<ParsedEpisode> = emptyList(),
)

/** One hit from the iTunes Search API after filtering out results without a feed URL. */
data class PodcastSearchResult(
    val collectionId: Long?,
    val title: String,
    val author: String?,
    val artworkUrl: String?,
    val feedUrl: String,
)

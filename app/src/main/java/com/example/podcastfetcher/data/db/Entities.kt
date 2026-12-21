package com.example.podcastfetcher.data.db

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation
import com.example.podcastfetcher.data.model.EpisodeStatus

@Entity(
    tableName = "podcasts",
    indices = [Index(value = ["feedUrl"], unique = true)],
)
data class PodcastEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val author: String?,
    val artworkUrl: String?,
    val feedUrl: String,
    val etag: String? = null,
    val lastModified: String? = null,
    val subscribedAt: Long,
    val lastCheckedAt: Long? = null,
    /** Last error message from a feed check, cleared on success. Shown in Subscriptions. */
    val lastError: String? = null,
)

@Entity(
    tableName = "episodes",
    foreignKeys = [
        ForeignKey(
            entity = PodcastEntity::class,
            parentColumns = ["id"],
            childColumns = ["podcastId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["podcastId", "guid"], unique = true),
        Index(value = ["status"]),
        Index(value = ["podcastId", "status"]),
    ],
)
data class EpisodeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val podcastId: Long,
    val guid: String,
    val title: String,
    val description: String?,
    val pubDate: Long?,
    val audioUrl: String?,
    val mimeType: String?,
    val sizeBytes: Long?,
    val durationSec: Long?,
    val status: EpisodeStatus,
    val localPath: String? = null,
    val discoveredAt: Long,
    val sharedTarget: String? = null,
    /** Why a download or check failed; null when there is no error. */
    val errorMessage: String? = null,
    /** When the share chooser reported a target; drives the "did it send?" prompt. */
    val sharePendingSince: Long? = null,
    /** Episode-level artwork (itunes:image) if the feed provides one. */
    val artworkUrl: String? = null,
    /** Web page for the episode (link / itunes:link), if any. */
    val link: String? = null,
)

/** Relation wrapper so the UI can render podcast name and artwork next to an episode. */
data class EpisodeWithPodcastEntity(
    @Embedded val episode: EpisodeEntity,
    @Relation(parentColumn = "podcastId", entityColumn = "id")
    val podcast: PodcastEntity?,
)

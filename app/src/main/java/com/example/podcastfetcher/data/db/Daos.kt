package com.example.podcastfetcher.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.example.podcastfetcher.data.model.EpisodeStatus
import kotlinx.coroutines.flow.Flow

@Dao
interface PodcastDao {

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(podcast: PodcastEntity): Long

    @Update
    suspend fun update(podcast: PodcastEntity)

    @Query("SELECT * FROM podcasts WHERE id = :id")
    suspend fun getById(id: Long): PodcastEntity?

    @Query("SELECT * FROM podcasts WHERE feedUrl = :feedUrl")
    suspend fun getByFeedUrl(feedUrl: String): PodcastEntity?

    @Query("SELECT * FROM podcasts ORDER BY title COLLATE NOCASE ASC")
    fun observeAll(): Flow<List<PodcastEntity>>

    @Query("SELECT * FROM podcasts ORDER BY id ASC")
    suspend fun getAll(): List<PodcastEntity>

    @Query("SELECT * FROM podcasts WHERE id = :id")
    fun observeById(id: Long): Flow<PodcastEntity?>

    @Query("DELETE FROM podcasts WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query(
        "UPDATE podcasts SET etag = :etag, lastModified = :lastModified, " +
            "lastCheckedAt = :checkedAt, lastError = NULL WHERE id = :id",
    )
    suspend fun updateCheckState(
        id: Long,
        etag: String?,
        lastModified: String?,
        checkedAt: Long,
    )

    @Query("UPDATE podcasts SET lastCheckedAt = :checkedAt, lastError = :error WHERE id = :id")
    suspend fun updateCheckError(id: Long, checkedAt: Long, error: String?)

    @Query(
        "UPDATE podcasts SET title = :title, author = :author, artworkUrl = :artworkUrl, " +
            "lastCheckedAt = :checkedAt, lastError = NULL WHERE id = :id",
    )
    suspend fun updateMetadata(
        id: Long,
        title: String,
        author: String?,
        artworkUrl: String?,
        checkedAt: Long,
    )
}

@Dao
interface EpisodeDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(episode: EpisodeEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(episodes: List<EpisodeEntity>): List<Long>

    @Update
    suspend fun update(episode: EpisodeEntity)

    @Query("SELECT * FROM episodes WHERE id = :id")
    suspend fun getById(id: Long): EpisodeEntity?

    @Query("SELECT * FROM episodes WHERE id = :id")
    fun observeById(id: Long): Flow<EpisodeEntity?>

    @Query("SELECT * FROM episodes WHERE podcastId = :podcastId ORDER BY pubDate DESC")
    suspend fun getByPodcast(podcastId: Long): List<EpisodeEntity>

    @Query("SELECT guid FROM episodes WHERE podcastId = :podcastId")
    suspend fun getGuidsForPodcast(podcastId: Long): List<String>

    @Query("SELECT * FROM episodes WHERE status = :status ORDER BY pubDate DESC, discoveredAt DESC")
    fun observeByStatus(status: EpisodeStatus): Flow<List<EpisodeEntity>>

    @Query("SELECT * FROM episodes WHERE status IN (:statuses)")
    suspend fun getByStatuses(statuses: List<EpisodeStatus>): List<EpisodeEntity>

    @Query(
        "SELECT * FROM episodes WHERE status IN (:statuses) " +
            "ORDER BY COALESCE(pubDate, discoveredAt) DESC, id DESC",
    )
    fun observeByStatuses(statuses: List<EpisodeStatus>): Flow<List<EpisodeEntity>>

    @Query("UPDATE episodes SET status = :status, errorMessage = :error WHERE id = :id")
    suspend fun setStatus(id: Long, status: EpisodeStatus, error: String? = null)

    @Query(
        "UPDATE episodes SET status = :status, errorMessage = :error, " +
            "pubDate = :pubDate, title = :title, audioUrl = :audioUrl, " +
            "sizeBytes = :sizeBytes, mimeType = :mimeType, durationSec = :durationSec " +
            "WHERE id = :id",
    )
    suspend fun updateResolvedMetadata(
        id: Long,
        status: EpisodeStatus,
        error: String?,
        pubDate: Long?,
        title: String,
        audioUrl: String?,
        sizeBytes: Long?,
        mimeType: String?,
        durationSec: Long?,
    )

    @Query(
        "UPDATE episodes SET status = :status, localPath = :localPath, errorMessage = NULL " +
            "WHERE id = :id",
    )
    suspend fun setDownloaded(id: Long, status: EpisodeStatus, localPath: String)

    @Query("UPDATE episodes SET localPath = NULL, errorMessage = NULL WHERE id = :id")
    suspend fun clearLocalPath(id: Long)

    @Query("UPDATE episodes SET localPath = :path WHERE id = :id")
    suspend fun setLocalPath(id: Long, path: String?)

    @Query(
        "UPDATE episodes SET status = :status, localPath = NULL, sharedTarget = :target, " +
            "sharePendingSince = :pendingSince WHERE id = :id",
    )
    suspend fun markShared(
        id: Long,
        status: EpisodeStatus,
        target: String?,
        pendingSince: Long?,
    )

    @Query(
        "UPDATE episodes SET status = :status, localPath = NULL, sharePendingSince = NULL " +
            "WHERE id = :id",
    )
    suspend fun markSharedAndDeleted(id: Long, status: EpisodeStatus)

    @Query("UPDATE episodes SET sharePendingSince = NULL WHERE id = :id")
    suspend fun clearSharePendingSince(id: Long)

    @Query("UPDATE episodes SET sharedTarget = :target WHERE id = :id")
    suspend fun setSharedTarget(id: Long, target: String?)

    @Query(
        "UPDATE episodes SET status = :status WHERE podcastId = :podcastId AND status = :from",
    )
    suspend fun bulkSetStatus(
        podcastId: Long,
        from: EpisodeStatus,
        status: EpisodeStatus,
    ): Int

    @Query("UPDATE episodes SET status = :status WHERE status = :from")
    suspend fun bulkSetStatusAll(from: EpisodeStatus, status: EpisodeStatus): Int

    @Query("SELECT * FROM episodes WHERE status = :status")
    suspend fun getByStatus(status: EpisodeStatus): List<EpisodeEntity>

    @Query(
        "SELECT COALESCE(SUM(sizeBytes), 0) FROM episodes " +
            "WHERE status IN (:statuses) AND localPath IS NOT NULL",
    )
    fun observeDownloadedSize(statuses: List<EpisodeStatus>): Flow<Long>

    @Query("SELECT localPath FROM episodes WHERE localPath IS NOT NULL")
    suspend fun getAllLocalPaths(): List<String>

    @Query("SELECT * FROM episodes")
    suspend fun getAll(): List<EpisodeEntity>

    @Transaction
    @Query(
        "SELECT * FROM episodes WHERE status IN (:statuses) " +
            "ORDER BY COALESCE(pubDate, discoveredAt) DESC, id DESC",
    )
    fun observeWithPodcast(statuses: List<EpisodeStatus>): Flow<List<EpisodeWithPodcastEntity>>
}

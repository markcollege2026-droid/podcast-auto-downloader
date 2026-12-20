package com.example.podcastfetcher.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface EpisodeDao {

    @Query("SELECT * FROM episodes ORDER BY COALESCE(pubDateMillis, discoveredAtMillis) DESC")
    fun observeAll(): Flow<List<EpisodeEntity>>

    @Query("SELECT COUNT(*) FROM episodes WHERE pendingFirstRun = 1")
    fun observePendingCount(): Flow<Int>

    @Query("SELECT * FROM episodes WHERE guid = :guid LIMIT 1")
    suspend fun get(guid: String): EpisodeEntity?

    @Query("SELECT * FROM episodes WHERE pendingFirstRun = 1 ORDER BY COALESCE(pubDateMillis, discoveredAtMillis) DESC")
    suspend fun pending(): List<EpisodeEntity>

    @Query("SELECT guid FROM episodes")
    suspend fun allGuids(): List<String>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(episodes: List<EpisodeEntity>): List<Long>

    @Query("UPDATE episodes SET pendingFirstRun = 0 WHERE pendingFirstRun = 1")
    suspend fun clearPending()

    @Query("UPDATE episodes SET status = :status, errorMessage = :error WHERE guid = :guid")
    suspend fun setStatus(guid: String, status: String, error: String?)

    @Query(
        "UPDATE episodes SET status = 'DOWNLOADED', fileUri = :fileUri, fileName = :fileName, " +
            "errorMessage = NULL, downloadedAtMillis = :atMillis WHERE guid = :guid"
    )
    suspend fun markDownloaded(guid: String, fileUri: String, fileName: String, atMillis: Long)

    @Query(
        "UPDATE episodes SET status = 'DISCOVERED', fileUri = NULL, fileName = NULL, " +
            "downloadedAtMillis = NULL, errorMessage = NULL WHERE guid = :guid"
    )
    suspend fun clearFile(guid: String)
}

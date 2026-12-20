package com.example.podcastfetcher.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** One row per episode GUID ever seen in the feed. */
@Entity(tableName = "episodes", indices = [Index(value = ["status"])])
data class EpisodeEntity(
    @PrimaryKey val guid: String,
    val title: String,
    val link: String?,
    val pubDateMillis: Long?,
    val enclosureUrl: String,
    val enclosureType: String?,
    val enclosureLength: Long?,
    /** One of EpisodeStatus names. */
    val status: String,
    /** True for episodes from the first snapshot, until the first-run choice is applied. */
    val pendingFirstRun: Boolean,
    val discoveredAtMillis: Long,
    val fileUri: String?,
    val fileName: String?,
    val errorMessage: String?,
    val downloadedAtMillis: Long?,
)

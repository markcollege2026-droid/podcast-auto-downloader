package com.example.podcastfetcher.domain

import com.example.podcastfetcher.domain.model.FirstRunChoice

/**
 * Applies the user's answer to the first-run question to the episodes found on the first fetch.
 * Episodes are sorted newest first, so "latest N" takes the N most recent ones.
 */
class ApplyFirstRunChoice(
    private val repository: PodcastRepository,
    private val work: WorkQueue,
) {
    suspend operator fun invoke(choice: FirstRunChoice, latestCount: Int) {
        val pending = repository.pendingEpisodes()
        val toDownload = when (choice) {
            FirstRunChoice.FUTURE_ONLY -> emptyList()
            FirstRunChoice.LATEST_N -> pending.take(latestCount.coerceIn(MIN_LATEST, MAX_LATEST))
            FirstRunChoice.ALL -> pending
        }
        repository.clearPendingFlags()
        repository.markFirstRunDone()
        toDownload.forEach { work.enqueueDownload(it.guid, replace = false) }
    }

    companion object {
        const val MIN_LATEST = 1
        const val MAX_LATEST = 20
    }
}

/** Manual episode actions: download or retry, and delete the local file. */
class EpisodeActions(
    private val repository: PodcastRepository,
    private val work: WorkQueue,
    private val files: EpisodeFileStore,
) {
    /** Queues a download; used for FAILED retries and for manual downloads. */
    suspend fun queueDownload(guid: String) {
        work.enqueueDownload(guid, replace = true)
    }

    /** Deletes the stored audio file and returns the episode to DISCOVERED (it stays seen). */
    suspend fun deleteFile(guid: String) {
        val episode = repository.episode(guid) ?: return
        episode.fileUri?.let { files.delete(it) }
        repository.clearFile(guid)
    }
}

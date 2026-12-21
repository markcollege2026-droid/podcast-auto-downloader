package com.example.podcastfetcher.data.repo

import com.example.podcastfetcher.core.EpisodeStorage
import com.example.podcastfetcher.data.db.EpisodeDao
import com.example.podcastfetcher.data.db.EpisodeWithPodcastEntity
import com.example.podcastfetcher.data.db.PodcastDao
import com.example.podcastfetcher.data.model.EpisodeStatus
import com.example.podcastfetcher.domain.ShareDecision
import com.example.podcastfetcher.domain.ShareStateMachine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

/** Every state change an episode can go through from the UI, notifications and workers. */
class EpisodeRepository(
    private val episodeDao: EpisodeDao,
    private val podcastDao: PodcastDao,
    private val storage: EpisodeStorage,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {

    /** The tabs of the main screen. */
    enum class Tab(val statuses: List<EpisodeStatus>) {
        INBOX(listOf(EpisodeStatus.NEW, EpisodeStatus.DOWNLOADING, EpisodeStatus.FAILED)),
        DOWNLOADED(listOf(EpisodeStatus.DOWNLOADED, EpisodeStatus.SHARE_PENDING)),
        DISMISSED(listOf(EpisodeStatus.DISMISSED)),
    }

    fun observeTab(tab: Tab): Flow<List<EpisodeWithPodcastEntity>> =
        episodeDao.observeWithPodcast(tab.statuses)

    fun observeEpisode(id: Long): Flow<com.example.podcastfetcher.data.db.EpisodeEntity?> =
        episodeDao.observeById(id)

    suspend fun episodeOnce(id: Long) = episodeDao.getById(id)

    /** Inbox list in the order the UI shows it (newest first). */
    fun observeInboxOnly(): Flow<List<EpisodeWithPodcastEntity>> =
        episodeDao.observeWithPodcast(listOf(EpisodeStatus.NEW))

    suspend fun dismiss(episodeId: Long) {
        val episode = episodeDao.getById(episodeId) ?: return
        if (episode.status == EpisodeStatus.NEW || episode.status == EpisodeStatus.FAILED) {
            episodeDao.setStatus(episodeId, EpisodeStatus.DISMISSED, null)
        }
    }

    suspend fun restore(episodeId: Long) {
        val episode = episodeDao.getById(episodeId) ?: return
        if (episode.status == EpisodeStatus.DISMISSED) {
            episodeDao.setStatus(episodeId, EpisodeStatus.NEW, null)
        }
    }

    /** Marks every NEW episode as DISMISSED. Returns how many rows changed. */
    suspend fun dismissAllNew(podcastId: Long? = null): Int =
        if (podcastId == null) {
            episodeDao.bulkSetStatusAll(EpisodeStatus.NEW, EpisodeStatus.DISMISSED)
        } else {
            episodeDao.bulkSetStatus(podcastId, EpisodeStatus.NEW, EpisodeStatus.DISMISSED)
        }

    suspend fun markDownloading(episodeId: Long) {
        val episode = episodeDao.getById(episodeId) ?: return
        if (episode.status == EpisodeStatus.NEW || episode.status == EpisodeStatus.FAILED ||
            episode.status == EpisodeStatus.DISMISSED
        ) {
            episodeDao.setStatus(episodeId, EpisodeStatus.DOWNLOADING, null)
        }
    }

    suspend fun markFailed(episodeId: Long, message: String) {
        episodeDao.setStatus(episodeId, EpisodeStatus.FAILED, message)
    }

    suspend fun markDownloaded(episodeId: Long, localPath: String) {
        episodeDao.setDownloaded(episodeId, EpisodeStatus.DOWNLOADED, localPath)
    }

    /** Puts a FAILED/DOWNLOADING episode back into the Inbox without a file. */
    suspend fun resetToNew(episodeId: Long) {
        episodeDao.clearLocalPath(episodeId)
        episodeDao.setStatus(episodeId, EpisodeStatus.NEW, null)
    }

    // ---- Sharing ----------------------------------------------------------------

    /**
     * Records which share target the user picked. The file is kept: other apps read it while
     * the transfer is in progress, so deletion can only happen after the user confirms.
     */
    suspend fun onShareTargetSelected(episodeId: Long, componentName: String?) {
        val episode = episodeDao.getById(episodeId) ?: return
        val next = ShareStateMachine.onShareTargetSelected(episode.status)
        val pendingSince = if (next == EpisodeStatus.SHARE_PENDING) clock() else null
        episodeDao.setSharedTarget(episodeId, componentName)
        if (next == EpisodeStatus.SHARE_PENDING) {
            episodeDao.markShared(episodeId, next, componentName, pendingSince)
        }
    }

    /** Applies the answer from the "Did the episode send successfully?" sheet. */
    suspend fun resolveShare(episodeId: Long, decision: ShareDecision) {
        val episode = episodeDao.getById(episodeId) ?: return
        val resolution = ShareStateMachine.resolve(episode.status, decision)
        when {
            resolution.deleteFile -> {
                withContext(Dispatchers.IO) { storage.delete(episode.localPath) }
                episodeDao.markSharedAndDeleted(episodeId, resolution.status)
            }
            resolution.status == EpisodeStatus.DOWNLOADED -> {
                // "No, keep it": clear the pending marker so the prompt goes away.
                episodeDao.setStatus(episodeId, EpisodeStatus.DOWNLOADED, null)
                episodeDao.clearSharePendingSince(episodeId)
            }
            ShareDecision.ASK_LATER == decision -> {
                // Keep the row as-is; the user can resolve it later from the Downloaded tab.
            }
            else -> Unit
        }
    }

    // ---- Deleting ---------------------------------------------------------------

    /**
     * Manual "Delete file". The row is kept as SHARED_AND_DELETED so the episode is never
     * re-added to the Inbox and its GUID stays known.
     */
    suspend fun deleteLocalFile(episodeId: Long): Boolean {
        val episode = episodeDao.getById(episodeId) ?: return false
        val deleted = withContext(Dispatchers.IO) { storage.delete(episode.localPath) }
        episodeDao.markSharedAndDeleted(episodeId, EpisodeStatus.SHARED_AND_DELETED)
        return deleted
    }

    /** Deletes a file whose episode was removed from the DB (e.g. podcast unsubscribed). */
    suspend fun deleteFileForPath(path: String?) {
        withContext(Dispatchers.IO) { storage.delete(path) }
    }

    suspend fun storageBytes(): Long = withContext(Dispatchers.IO) { storage.totalBytes() }

    /**
     * Removes files in the episode directory that no database row points at.
     *
     * Every existing episode contributes both its final file (when it has one) and its
     * `.part` file — an unfinished transfer must survive this cleanup, otherwise the next
     * app start would delete the very file the downloader resumes from (and could race an
     * actively running transfer). Only files whose episode no longer exists are garbage.
     */
    suspend fun cleanupOrphans() {
        withContext(Dispatchers.IO) {
            val titles = podcastDao.getAll().associateBy({ it.id }, { it.title })
            val referenced = buildSet {
                for (path in episodeDao.getAllLocalPaths()) {
                    add(path)
                    add(storage.tempFileFor(java.io.File(path)).absolutePath)
                }
                for (episode in episodeDao.getAll()) {
                    val target = storage.targetFile(episode, titles[episode.podcastId])
                    add(target.absolutePath)
                    add(storage.tempFileFor(target).absolutePath)
                }
            }
            storage.deleteOrphans(referenced)
        }
    }

    /**
     * Puts episodes stuck in DOWNLOADING back into the Inbox when their download work is no
     * longer queued or running (the user cancelled and the process died before the reset, the
     * work was cancelled on a previous run, …). Episodes whose work is still alive are left
     * alone: WorkManager will deliver the result.
     *
     * @param workActive returns true while the episode's unique download work is not finished.
     */
    suspend fun recoverInterruptedDownloads(workActive: suspend (Long) -> Boolean) {
        for (episode in episodeDao.getByStatus(EpisodeStatus.DOWNLOADING)) {
            if (!workActive(episode.id)) resetToNew(episode.id)
        }
    }

    suspend fun podcastFor(podcastId: Long) = podcastDao.getById(podcastId)
}

package com.example.podcastfetcher.domain

import com.example.podcastfetcher.data.model.EpisodeStatus

/** The three answers offered by the "Did the episode send successfully?" sheet. */
enum class ShareDecision {
    YES_DELETE,
    NO_KEEP,
    ASK_LATER,
}

/** What resolving the share prompt does to an episode. */
data class ShareResolution(
    val status: EpisodeStatus,
    /** True when the local file must be removed from disk. */
    val deleteFile: Boolean,
)

/**
 * Pure state machine for the "shared but not sure it arrived" flow.
 *
 * Android cannot tell us whether a Quick Share / Bluetooth transfer finished: the target app
 * reads our file while the transfer runs. So after the chooser reports a target we move to
 * SHARE_PENDING and keep the file, then ask the user.
 */
object ShareStateMachine {

    /** Called when the share chooser reports which target the user picked. */
    fun onShareTargetSelected(current: EpisodeStatus): EpisodeStatus =
        if (current == EpisodeStatus.DOWNLOADED || current == EpisodeStatus.FAILED) {
            EpisodeStatus.SHARE_PENDING
        } else {
            current
        }

    /** Applies the user's answer to the "did it send?" sheet. */
    fun resolve(current: EpisodeStatus, decision: ShareDecision): ShareResolution = when (decision) {
        ShareDecision.YES_DELETE -> when (current) {
            EpisodeStatus.SHARE_PENDING, EpisodeStatus.DOWNLOADED ->
                ShareResolution(EpisodeStatus.SHARED_AND_DELETED, deleteFile = true)
            // Nothing to delete (e.g. a baseline episode): leave the row alone.
            else -> ShareResolution(current, deleteFile = false)
        }

        ShareDecision.NO_KEEP -> when (current) {
            // Back to a normal downloaded episode; the file stays.
            EpisodeStatus.SHARE_PENDING -> ShareResolution(EpisodeStatus.DOWNLOADED, deleteFile = false)
            else -> ShareResolution(current, deleteFile = false)
        }

        ShareDecision.ASK_LATER -> ShareResolution(current, deleteFile = false)
    }

    /**
     * Statuses that count as "downloaded and shareable".
     */
    fun isDownloaded(status: EpisodeStatus): Boolean =
        status == EpisodeStatus.DOWNLOADED || status == EpisodeStatus.SHARE_PENDING

    /**
     * Auto-delete policy for the "Delete automatically after sharing" setting.
     *
     * The file is only removed once BOTH conditions hold:
     *  - at least [delayMillis] (2 minutes) have passed since the chooser reported a target, and
     *  - the app has been resumed at least once since then, so the transfer had a chance to run
     *    while the user was still in the other app.
     */
    fun shouldAutoDelete(
        status: EpisodeStatus,
        sharePendingSince: Long?,
        now: Long,
        appResumedSinceShare: Boolean,
        delayMillis: Long = AUTO_DELETE_DELAY_MS,
    ): Boolean {
        if (status != EpisodeStatus.SHARE_PENDING) return false
        if (sharePendingSince == null) return false
        if (!appResumedSinceShare) return false
        return now - sharePendingSince >= delayMillis
    }

    const val AUTO_DELETE_DELAY_MS = 2 * 60 * 1000L
    const val PROMPT_DELAY_MS = 60 * 1000L
}

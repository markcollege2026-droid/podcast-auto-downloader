package com.example.podcastfetcher

import com.example.podcastfetcher.data.model.EpisodeStatus
import com.example.podcastfetcher.domain.ShareDecision
import com.example.podcastfetcher.domain.ShareStateMachine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShareStateMachineTest {

    @Test
    fun `selecting a share target moves a downloaded episode to share pending`() {
        assertEquals(
            EpisodeStatus.SHARE_PENDING,
            ShareStateMachine.onShareTargetSelected(EpisodeStatus.DOWNLOADED),
        )
    }

    @Test
    fun `selecting a target on a non downloaded episode leaves the status alone`() {
        assertEquals(
            EpisodeStatus.NEW,
            ShareStateMachine.onShareTargetSelected(EpisodeStatus.NEW),
        )
        assertEquals(
            EpisodeStatus.SHARED_AND_DELETED,
            ShareStateMachine.onShareTargetSelected(EpisodeStatus.SHARED_AND_DELETED),
        )
    }

    @Test
    fun `yes deletes the file and marks shared and deleted`() {
        val resolution = ShareStateMachine.resolve(EpisodeStatus.SHARE_PENDING, ShareDecision.YES_DELETE)
        assertEquals(EpisodeStatus.SHARED_AND_DELETED, resolution.status)
        assertTrue(resolution.deleteFile)
    }

    @Test
    fun `no keeps the file and returns to downloaded`() {
        val resolution = ShareStateMachine.resolve(EpisodeStatus.SHARE_PENDING, ShareDecision.NO_KEEP)
        assertEquals(EpisodeStatus.DOWNLOADED, resolution.status)
        assertFalse(resolution.deleteFile)
    }

    @Test
    fun `ask me later changes nothing`() {
        val resolution = ShareStateMachine.resolve(EpisodeStatus.SHARE_PENDING, ShareDecision.ASK_LATER)
        assertEquals(EpisodeStatus.SHARE_PENDING, resolution.status)
        assertFalse(resolution.deleteFile)
    }

    @Test
    fun `yes on an episode that was never shared does nothing`() {
        val resolution = ShareStateMachine.resolve(EpisodeStatus.NEW, ShareDecision.YES_DELETE)
        assertEquals(EpisodeStatus.NEW, resolution.status)
        assertFalse(resolution.deleteFile)
    }

    @Test
    fun `full flow pending to deleted`() {
        var status = EpisodeStatus.DOWNLOADED
        status = ShareStateMachine.onShareTargetSelected(status)
        assertEquals(EpisodeStatus.SHARE_PENDING, status)
        val resolution = ShareStateMachine.resolve(status, ShareDecision.YES_DELETE)
        status = resolution.status
        assertEquals(EpisodeStatus.SHARED_AND_DELETED, status)
        assertTrue(resolution.deleteFile)
    }

    @Test
    fun `full flow pending to kept and shared again`() {
        var status = ShareStateMachine.onShareTargetSelected(EpisodeStatus.DOWNLOADED)
        status = ShareStateMachine.resolve(status, ShareDecision.NO_KEEP).status
        assertEquals(EpisodeStatus.DOWNLOADED, status)
        // Sharing again starts a new pending cycle.
        assertEquals(EpisodeStatus.SHARE_PENDING, ShareStateMachine.onShareTargetSelected(status))
    }

    @Test
    fun `auto delete waits for the delay and for the app to be resumed`() {
        val pendingSince = 1_000_000L
        val twoMinutes = ShareStateMachine.AUTO_DELETE_DELAY_MS

        // Too early, even though the app was resumed.
        assertFalse(
            ShareStateMachine.shouldAutoDelete(
                status = EpisodeStatus.SHARE_PENDING,
                sharePendingSince = pendingSince,
                now = pendingSince + 60_000L,
                appResumedSinceShare = true,
            ),
        )
        // Late enough, but the app was never resumed after sharing.
        assertFalse(
            ShareStateMachine.shouldAutoDelete(
                status = EpisodeStatus.SHARE_PENDING,
                sharePendingSince = pendingSince,
                now = pendingSince + twoMinutes + 1,
                appResumedSinceShare = false,
            ),
        )
        // Late enough and resumed: delete.
        assertTrue(
            ShareStateMachine.shouldAutoDelete(
                status = EpisodeStatus.SHARE_PENDING,
                sharePendingSince = pendingSince,
                now = pendingSince + twoMinutes,
                appResumedSinceShare = true,
            ),
        )
    }

    @Test
    fun `auto delete ignores episodes that are not share pending`() {
        assertFalse(
            ShareStateMachine.shouldAutoDelete(
                status = EpisodeStatus.DOWNLOADED,
                sharePendingSince = 0L,
                now = Long.MAX_VALUE,
                appResumedSinceShare = true,
            ),
        )
        assertFalse(
            ShareStateMachine.shouldAutoDelete(
                status = EpisodeStatus.SHARE_PENDING,
                sharePendingSince = null,
                now = Long.MAX_VALUE,
                appResumedSinceShare = true,
            ),
        )
    }

    @Test
    fun `only downloaded and share pending count as downloaded`() {
        assertTrue(ShareStateMachine.isDownloaded(EpisodeStatus.DOWNLOADED))
        assertTrue(ShareStateMachine.isDownloaded(EpisodeStatus.SHARE_PENDING))
        assertFalse(ShareStateMachine.isDownloaded(EpisodeStatus.NEW))
        assertFalse(ShareStateMachine.isDownloaded(EpisodeStatus.SHARED_AND_DELETED))
        assertFalse(ShareStateMachine.isDownloaded(EpisodeStatus.FAILED))
    }
}

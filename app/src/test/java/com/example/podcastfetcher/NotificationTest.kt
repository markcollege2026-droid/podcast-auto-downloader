package com.example.podcastfetcher

import android.Manifest
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.podcastfetcher.core.Notifications
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Area I — notifications: channels, id allocation and the permission gate.
 *
 * The share flow itself is covered by [ShareStateMachineTest]; this class pins the parts the
 * user sees when an episode arrives: the channels exist, ids never collide, and nothing is
 * posted when the notification permission was denied.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationTest {

    private lateinit var context: Context
    private lateinit var manager: NotificationManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        manager = context.getSystemService(NotificationManager::class.java)!!
        manager.cancelAll()
    }

    @Test
    fun `both channels are created with the right importance`() {
        Notifications.ensureChannels(context)

        val newEpisodes = manager.getNotificationChannel(Notifications.CHANNEL_NEW_EPISODES)
        val downloads = manager.getNotificationChannel(Notifications.CHANNEL_DOWNLOADS)

        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, newEpisodes.importance)
        assertEquals(NotificationManager.IMPORTANCE_LOW, downloads.importance)
        assertTrue("new episodes may badge", newEpisodes.canShowBadge())
        assertFalse("download progress must not badge", downloads.canShowBadge())
    }

    @Test
    fun `creating the channels twice is harmless`() {
        Notifications.ensureChannels(context)
        val first = manager.getNotificationChannel(Notifications.CHANNEL_NEW_EPISODES)

        Notifications.ensureChannels(context)

        assertEquals(first, manager.getNotificationChannel(Notifications.CHANNEL_NEW_EPISODES))
        assertEquals(2, manager.notificationChannels.size)
    }

    @Test
    fun `notification ids are stable and never collide across kinds`() {
        assertEquals(Notifications.newEpisodeId(1L), Notifications.newEpisodeId(1L))
        assertEquals(Notifications.downloadId(1L), Notifications.downloadId(1L))

        assertNotEquals("the group summary needs its own id",
            Notifications.SUMMARY_ID, Notifications.newEpisodeId(1L))
        assertNotEquals("episode and download notifications are separate",
            Notifications.newEpisodeId(1L), Notifications.downloadId(1L))
        assertNotEquals("different episodes get different notifications",
            Notifications.newEpisodeId(1L), Notifications.newEpisodeId(2L))
    }

    @Test
    fun `ids stay inside their allocated range for large databases`() {
        val episodeId = 1_000_000_000L
        assertTrue(Notifications.newEpisodeId(episodeId) >= 10_000)
        assertTrue(Notifications.newEpisodeId(episodeId) < 110_000)
        assertTrue(Notifications.downloadId(episodeId) >= 200_000)
        assertTrue(Notifications.downloadId(episodeId) < 300_000)
    }

    @Test
    fun `new-episode and download notification ids can never collide`() {
        // Regression: both ids used to be 100_000-wide ranges only 10_000 apart, so episode
        // N's new-episode notification replaced episode (N-10_000)'s download notification.
        val episodeIds = listOf(1L, 9_999L, 10_000L, 10_001L, 99_999L, 100_000L, 123_456L, 987_654L)
        for (episode in episodeIds) {
            for (other in episodeIds) {
                assertNotEquals(
                    "new-episode of $episode must not replace the download of $other",
                    Notifications.newEpisodeId(episode),
                    Notifications.downloadId(other),
                )
            }
            assertTrue(Notifications.newEpisodeId(episode) in 10_000..109_999)
            assertTrue(Notifications.downloadId(episode) in 200_000..299_999)
        }
        assertNotEquals("the summary keeps its own id", Notifications.SUMMARY_ID, Notifications.newEpisodeId(1L))
        assertNotEquals("the summary keeps its own id", Notifications.SUMMARY_ID, Notifications.downloadId(1L))
    }

    @Test
    fun `the permission gate reflects the runtime grant`() {
        assertFalse("POST_NOTIFICATIONS is not granted by default on API 34",
            Notifications.canPostNotifications(context))

        shadowOf(context.applicationContext as Application)
            .grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

        assertTrue(Notifications.canPostNotifications(context))
    }

    @Test
    fun `nothing is posted while the permission is denied`() {
        val notification = Notifications.builder(context, Notifications.CHANNEL_NEW_EPISODES)
            .setContentTitle("New episode")
            .build()

        Notifications.notifyIfAllowed(context, Notifications.newEpisodeId(7L), notification)

        assertTrue("a denied permission must post nothing",
            manager.activeNotifications.isEmpty())
    }

    @Test
    fun `posting is allowed once the permission is granted and cancel removes it`() {
        shadowOf(context.applicationContext as Application)
            .grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notification = Notifications.builder(context, Notifications.CHANNEL_NEW_EPISODES)
            .setContentTitle("New episode")
            .build()
        val id = Notifications.newEpisodeId(7L)

        Notifications.notifyIfAllowed(context, id, notification)
        assertEquals(1, manager.activeNotifications.size)

        Notifications.cancel(context, id)
        assertTrue("cancel must remove the notification", manager.activeNotifications.isEmpty())
    }

    @Test
    fun `the builder targets the requested channel`() {
        val notification = Notifications.builder(context, Notifications.CHANNEL_DOWNLOADS)
            .setContentTitle("Downloading")
            .build()

        assertEquals(Notifications.CHANNEL_DOWNLOADS, notification.channelId)
        assertEquals("Downloading", notification.extras.getString(android.app.Notification.EXTRA_TITLE))
    }
}

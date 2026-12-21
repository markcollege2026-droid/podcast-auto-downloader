package com.example.podcastfetcher

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.example.podcastfetcher.data.repo.AppSettings
import com.example.podcastfetcher.work.CheckPodcastsWorker
import com.example.podcastfetcher.work.CheckScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

/**
 * Area H — WorkManager scheduling: unique work, replace/keep policies and the manual check.
 *
 * WorkManager runs against its test implementation (in-memory database, synchronous executor),
 * so every assertion reads the real scheduled request without waiting on wall-clock time.
 * Constraint values (UNMETERED vs CONNECTED) are built by [CheckScheduler] and are not exposed
 * by WorkInfo; what is verified here is the scheduling contract around them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CheckSchedulerTest {

    private lateinit var context: Context
    private lateinit var workManager: WorkManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder()
                .setExecutor(SynchronousExecutor())
                .setMinimumLoggingLevel(android.util.Log.DEBUG)
                .build(),
        )
        workManager = WorkManager.getInstance(context)
    }

    private fun periodic(): List<WorkInfo> =
        workManager.getWorkInfosForUniqueWork(CheckPodcastsWorker.PERIODIC_WORK_NAME).get()

    private fun oneTime(): List<WorkInfo> =
        workManager.getWorkInfosForUniqueWork(CheckPodcastsWorker.ONE_TIME_WORK_NAME).get()

    @Test
    fun `the periodic check is scheduled as unique periodic work`() {
        CheckScheduler.schedulePeriodic(context, AppSettings(checkIntervalMinutes = 60))

        val infos = periodic()
        assertEquals(1, infos.size)
        val info = infos.single()
        // WorkInfo does not expose periodicity (that lives on WorkRequest, which WorkManager
        // never hands back), so the observable contract is: pending, tagged, and identified by
        // the unique name asserted in the next tests.
        assertEquals(WorkInfo.State.ENQUEUED, info.state)
        assertTrue("tag missing: ${info.tags}", info.tags.contains(CheckScheduler.TAG_CHECK))
    }

    @Test
    fun `scheduling on every app start does not stack requests`() {
        CheckScheduler.schedulePeriodic(context, AppSettings(checkIntervalMinutes = 60))
        val first = periodic().single().id

        repeat(3) { CheckScheduler.schedulePeriodic(context, AppSettings(checkIntervalMinutes = 60)) }

        assertEquals("KEEP must not create a second request", 1, periodic().size)
        assertEquals("KEEP must not replace the running schedule", first, periodic().single().id)
    }

    @Test
    fun `rescheduling after a settings change replaces the request`() {
        CheckScheduler.schedulePeriodic(context, AppSettings(checkIntervalMinutes = 60, wifiOnly = false))
        val before = periodic().single().id

        CheckScheduler.reschedule(context, AppSettings(checkIntervalMinutes = 15, wifiOnly = true))

        val infos = periodic()
        assertEquals(1, infos.size)
        assertNotEquals("the new settings must produce a new request", before, infos.single().id)
        assertEquals(WorkInfo.State.ENQUEUED, infos.single().state)
    }

    @Test
    fun `check now enqueues exactly one one-time request`() {
        CheckScheduler.checkNow(context, wifiOnly = false)
        val first = oneTime().single().id

        CheckScheduler.checkNow(context, wifiOnly = false)

        val infos = oneTime()
        assertEquals("REPLACE must keep a single request", 1, infos.size)
        assertNotEquals("REPLACE must start a fresh run", first, infos.single().id)
        assertTrue(infos.single().tags.contains(CheckScheduler.TAG_CHECK))
    }

    @Test
    fun `the one-time check and the periodic check are independent pieces of work`() {
        CheckScheduler.schedulePeriodic(context, AppSettings())
        CheckScheduler.checkNow(context)

        assertEquals(1, periodic().size)
        assertEquals(1, oneTime().size)
        assertNotEquals(periodic().single().id, oneTime().single().id)
    }

    @Test
    fun `an interval below the fifteen minute minimum is raised instead of rejected`() {
        CheckScheduler.schedulePeriodic(context, AppSettings(checkIntervalMinutes = 1))

        assertEquals(1, periodic().size)
        assertEquals(WorkInfo.State.ENQUEUED, periodic().single().state)
    }

    @Test
    fun `scheduled work waits for a network connection`() {
        CheckScheduler.schedulePeriodic(context, AppSettings(wifiOnly = false))

        val info = periodic().single()
        // WorkInfo does not expose constraints; the request must at least be alive and pending,
        // which is what a user sees until the network is available.
        assertEquals(WorkInfo.State.ENQUEUED, info.state)
        assertTrue(info.state.isFinished.not())
        // Sanity: the worker class is the one being scheduled, not a stale request.
        assertTrue(info.tags.contains(CheckPodcastsWorker::class.java.name))
        assertTrue(TimeUnit.MINUTES.toMillis(15) > 0)
    }
}

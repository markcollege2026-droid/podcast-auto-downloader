package com.example.podcastfetcher

import androidx.work.Configuration
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import androidx.test.core.app.ApplicationProvider
import com.example.podcastfetcher.data.db.EpisodeEntity
import com.example.podcastfetcher.data.db.PodcastEntity
import com.example.podcastfetcher.data.model.EpisodeStatus
import com.example.podcastfetcher.work.DownloadEpisodeWorker
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Area G — download-worker orchestration against the real WorkManager (test implementation),
 * the real [DownloadEpisodeWorker] and the real app container/database.
 *
 * What is exercised here is the production wiring: unique-work cancellation must reset the
 * episode row to NEW, must not be swallowed into a FAILED result, must keep the .part file,
 * and a later attempt must resume at exactly that offset. Startup recovery is run through the
 * same WorkManager lookup the application uses, not a stubbed predicate.
 *
 * Scope notes (no over-claiming): process death is NOT simulated — the recovery scenarios
 * synthesise the "row left DOWNLOADING" state in-process, which is what a killed process
 * leaves behind, while the work-state lookup is the real one. Runs on Robolectric SDK 30,
 * which both isolates the app's static singletons from other suites and gives API 30 (the
 * reporter's Android 11 device class) runtime coverage on the JVM; the emulator jobs cover
 * API 30/34 with real instrumentation.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class DownloadEpisodeWorkerTest {

    private lateinit var server: MockWebServer
    private lateinit var workManager: WorkManager
    private val container get() = ApplicationProvider.getApplicationContext<PodcastFetcherApp>().container
    private var guidCounter = 0

    @Before
    fun setUp() {
        // Creates the application (and its startup coroutine: periodic check, orphan cleanup,
        // recovery) before any of this test's files exist. The grace period lets that one-shot
        // coroutine finish so it cannot delete or reset anything this test then relies on.
        val app = ApplicationProvider.getApplicationContext<PodcastFetcherApp>()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            app,
            Configuration.Builder()
                .setExecutor(SynchronousExecutor())
                .setMinimumLoggingLevel(android.util.Log.DEBUG)
                .build(),
        )
        workManager = WorkManager.getInstance(app)
        Thread.sleep(2_000)
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
    }

    // ------------------------------------------------------------------ helpers

    /** The exact lookup PodcastFetcherApp.onCreate passes to recoverInterruptedDownloads. */
    private fun productionWorkLookup(): suspend (Long) -> Boolean = { episodeId ->
        workManager.getWorkInfosForUniqueWork(DownloadEpisodeWorker.workName(episodeId))
            .get()
            .any { !it.state.isFinished }
    }

    private fun insertEpisode(
        status: EpisodeStatus,
        audioUrl: String?,
        sizeBytes: Long? = null,
    ): Long = runBlocking {
        val podcastId = container.database.podcastDao().insert(
            PodcastEntity(
                title = "Worker Test Podcast",
                author = null,
                artworkUrl = null,
                feedUrl = "https://feeds.example.com/worker-${guidCounter}.xml",
                subscribedAt = 1_000L,
            ),
        )
        container.database.episodeDao().insert(
            EpisodeEntity(
                podcastId = podcastId,
                guid = "worker-guid-${guidCounter++}",
                title = "Worker Episode",
                description = null,
                pubDate = null,
                audioUrl = audioUrl,
                mimeType = "audio/mpeg",
                sizeBytes = sizeBytes,
                durationSec = null,
                status = status,
                discoveredAt = 1_000L,
            ),
        )
    }

    private fun episodeStatus(id: Long): EpisodeStatus? =
        runBlocking { container.episodeRepository.episodeOnce(id) }?.status

    private fun downloadRequest(episodeId: Long) = OneTimeWorkRequestBuilder<DownloadEpisodeWorker>()
        .setInputData(workDataOf(DownloadEpisodeWorker.KEY_EPISODE_ID to episodeId))
        .addTag(DownloadEpisodeWorker.TAG)
        .build()

    private fun enqueueAsync(episodeId: Long) = thread(name = "enqueue-$episodeId") {
        workManager.enqueueUniqueWork(
            DownloadEpisodeWorker.workName(episodeId),
            ExistingWorkPolicy.KEEP,
            downloadRequest(episodeId),
        ).result.get()
    }

    private fun awaitState(episodeId: Long, want: WorkInfo.State, timeoutMs: Long = 15_000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val states = workManager.getWorkInfosForUniqueWork(DownloadEpisodeWorker.workName(episodeId)).get()
            if (states.isEmpty()) throw AssertionError("no work record for episode $episodeId")
            if (states.any { it.state == want }) return
            Thread.sleep(50)
        }
        val states = workManager.getWorkInfosForUniqueWork(DownloadEpisodeWorker.workName(episodeId)).get()
        throw AssertionError("work for $episodeId never reached $want (have ${states.map { it.state }})")
    }

    private fun awaitFileBytes(file: java.io.File, timeoutMs: Long = 15_000): Long {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (file.exists() && file.length() > 0) return file.length()
            Thread.sleep(50)
        }
        throw AssertionError("${file.name} never started filling (exists=${file.exists()})")
    }

    // ------------------------------------------------------------------ tests

    @Test
    fun `cancelling the unique work resets the episode to NEW and a later attempt resumes the partial`() {
        val payload = ByteArray(192 * 1024) { it.toByte() }
        // Throttled so the transfer is guaranteed to be in flight when the cancel arrives.
        server.enqueue(
            MockResponse().apply {
                setResponseCode(200)
                setHeader("Content-Type", "audio/mpeg")
                setBody(Buffer().write(payload))
                throttleBody(16, 300, TimeUnit.MILLISECONDS)
            },
        )

        val episodeId = insertEpisode(
            status = EpisodeStatus.NEW,
            audioUrl = server.url("/audio.mp3").toString(),
            sizeBytes = payload.size.toLong(),
        )
        val episode = runBlocking { container.episodeRepository.episodeOnce(episodeId) }!!
        val finalFile = container.storage.targetFile(episode, "Worker Test Podcast")
        val partFile = container.storage.tempFileFor(finalFile)

        val worker = enqueueAsync(episodeId)
        val firstRequest = server.takeRequest(30, TimeUnit.SECONDS)
            ?: throw AssertionError("the worker never issued its download request")
        assertEquals("the first attempt must not ask for a resume", null, firstRequest.getHeader("Range"))
        val partialLength = awaitFileBytes(partFile)

        // The production cancel path (notification action, inbox button, …).
        workManager.cancelUniqueWork(DownloadEpisodeWorker.workName(episodeId))
        worker.join(TimeUnit.SECONDS.toMillis(30))
        assertTrue("the worker must exit after cancellation", !worker.isAlive)

        // Cancellation is not swallowed: the work ends CANCELLED, never FAILED or SUCCEEDED.
        val states = workManager.getWorkInfosForUniqueWork(DownloadEpisodeWorker.workName(episodeId)).get()
        assertEquals("exactly one work record", 1, states.size)
        assertEquals(WorkInfo.State.CANCELLED, states.single().state)

        // The orchestration contract: the row goes back to the Inbox instead of staying
        // stuck in DOWNLOADING (the reset runs NonCancellable inside the cancelled worker).
        assertEquals("the episode must be back in the Inbox", EpisodeStatus.NEW, episodeStatus(episodeId))

        // The partial download survives the cancel…
        assertTrue("the .part file must be preserved", partFile.exists())
        assertEquals("the .part must keep the bytes already streamed", partialLength, partFile.length())

        // …and the next attempt resumes at exactly that offset, then completes.
        val total = payload.size
        server.enqueue(
            MockResponse().apply {
                setResponseCode(206)
                setHeader("Content-Range", "bytes $partialLength-${total - 1}/$total")
                setBody(Buffer().write(payload.copyOfRange(partialLength.toInt(), total)))
            },
        )
        workManager.enqueueUniqueWork(
            DownloadEpisodeWorker.workName(episodeId),
            ExistingWorkPolicy.KEEP,
            downloadRequest(episodeId),
        ).result.get() // synchronous executor: returns when the run finishes

        val resumeRequest = server.takeRequest()
        assertEquals(
            "the second attempt must resume at the preserved offset",
            "bytes=$partialLength-",
            resumeRequest.getHeader("Range"),
        )
        assertEquals("the resumed download must finish", EpisodeStatus.DOWNLOADED, episodeStatus(episodeId))
        assertTrue("the final file must exist", finalFile.exists())
        assertArrayEquals("the final file must be the complete payload", payload, finalFile.readBytes())
    }

    @Test
    fun `startup recovery resets DOWNLOADING when work is absent or finished and preserves active work`() {
        // (a) Absent work: the row says DOWNLOADING but no unique work exists at all —
        // the classic "cancelled on a previous run" state.
        val absentId = insertEpisode(status = EpisodeStatus.DOWNLOADING, audioUrl = null)
        runBlocking { container.episodeRepository.recoverInterruptedDownloads(productionWorkLookup()) }
        assertEquals("no work means the row goes back to the Inbox", EpisodeStatus.NEW, episodeStatus(absentId))

        // (b) Finished work: the work already ended (here: a failed run) while the row was
        // left DOWNLOADING — synthesised in-process, which is what a killed process leaves.
        val finishedId = insertEpisode(
            status = EpisodeStatus.NEW,
            audioUrl = server.url("/gone.mp3").toString(),
        )
        server.enqueue(MockResponse().setResponseCode(404))
        workManager.enqueueUniqueWork(
            DownloadEpisodeWorker.workName(finishedId),
            ExistingWorkPolicy.KEEP,
            downloadRequest(finishedId),
        ).result.get()
        runBlocking { container.episodeRepository.markDownloading(finishedId) } // row says DOWNLOADING
        runBlocking { container.episodeRepository.recoverInterruptedDownloads(productionWorkLookup()) }
        assertEquals("finished work means the row goes back to the Inbox", EpisodeStatus.NEW, episodeStatus(finishedId))

        // (c) Active work: a download is genuinely running; recovery must not touch the row.
        val payload = ByteArray(64 * 1024) { it.toByte() }
        server.enqueue(
            MockResponse().apply {
                setResponseCode(200)
                setHeader("Content-Type", "audio/mpeg")
                setBody(Buffer().write(payload))
                throttleBody(16, 300, TimeUnit.MILLISECONDS)
            },
        )
        val activeId = insertEpisode(
            status = EpisodeStatus.NEW,
            audioUrl = server.url("/slow.mp3").toString(),
            sizeBytes = payload.size.toLong(),
        )
        val worker = enqueueAsync(activeId)
        awaitState(activeId, WorkInfo.State.RUNNING)

        runBlocking { container.episodeRepository.recoverInterruptedDownloads(productionWorkLookup()) }
        assertEquals(
            "live work must keep the row in DOWNLOADING until WorkManager reports the result",
            EpisodeStatus.DOWNLOADING,
            episodeStatus(activeId),
        )

        // Cleanup: cancel the live run so the worker exits before the suite moves on.
        workManager.cancelUniqueWork(DownloadEpisodeWorker.workName(activeId))
        worker.join(TimeUnit.SECONDS.toMillis(30))
        assertTrue("the active worker must exit after cancellation", !worker.isAlive)
    }
}

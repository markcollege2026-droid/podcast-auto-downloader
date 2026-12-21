package com.example.podcastfetcher

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.podcastfetcher.data.api.FeedFetcher
import com.example.podcastfetcher.data.api.PodcastSearchEngine
import com.example.podcastfetcher.data.api.PodcastSearchSource
import com.example.podcastfetcher.data.db.AppDatabase
import com.example.podcastfetcher.data.db.PodcastEntity
import com.example.podcastfetcher.data.model.PodcastSearchResult
import com.example.podcastfetcher.data.repo.PodcastRepository
import com.example.podcastfetcher.data.repo.SubscribeResult
import com.example.podcastfetcher.ui.search.SearchScreen
import com.example.podcastfetcher.ui.search.SearchViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Regression for the reported defect: a failed Subscribe kept the detail sheet open, but the
 * reason was only rendered in the snackbar — which the modal sheet covers — and
 * consumeMessage() cleared it after its display window. The user saw a silent no-op.
 *
 * The test drives the real SearchScreen with a fake directory (so a result row exists) and a
 * repository whose subscribe always fails with a deterministic reason. It then waits out the
 * snackbar's lifetime: before the fix the only copy of the message was the hidden snackbar and
 * it disappeared; after the fix the sheet itself keeps the reason visible while still open.
 */
@RunWith(AndroidJUnit4::class)
class SubscribeFailureVisibilityTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    /** Polls [condition] until it holds; a final unsuppressed run surfaces the real failure. */
    private fun eventually(timeoutMs: Long, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            try {
                if (condition()) return
            } catch (_: Throwable) {
                // Transient empty hierarchy (navigation/recreation): keep polling.
            }
            Thread.sleep(100)
        }
        condition() // final run: throws the underlying error if the screen is really broken
    }

    /** One deterministic directory hit, so the detail sheet can be opened without network. */
    private class FakeDirectory : PodcastSearchSource {
        override val name = "Fake"
        override suspend fun search(term: String, limit: Int): List<PodcastSearchResult> = listOf(
            PodcastSearchResult(
                collectionId = null,
                title = "Fake Show",
                author = null,
                artworkUrl = null,
                feedUrl = "https://feeds.example.com/fake.xml",
            ),
        )
    }

    /** Subscribe always fails with a deterministic, recognisable reason. */
    private class FailingRepository(db: AppDatabase) : PodcastRepository(
        podcastDao = db.podcastDao(),
        episodeDao = db.episodeDao(),
        feedFetcher = FeedFetcher(OkHttpClient()),
    ) {
        override val podcasts: Flow<List<PodcastEntity>> = MutableStateFlow(emptyList())

        override suspend fun subscribe(
            feedUrl: String,
            titleHint: String?,
            authorHint: String?,
            artworkHint: String?,
        ): SubscribeResult = SubscribeResult.Failure("directory refused this feed")
    }

    @Test
    fun aFailedSubscribeKeepsTheReasonVisibleWhileTheSheetIsOpen() {
        val viewModel = SearchViewModel(
            ApplicationProvider.getApplicationContext(),
            FailingRepository(db),
            PodcastSearchEngine(listOf(FakeDirectory())),
        )
        compose.setContent { SearchScreen(viewModel = viewModel, onBack = {}) }

        eventually(15_000) {
            compose.onNode(hasSetTextAction()).performTextInput("fake")
            true
        }
        eventually(15_000) {
            compose.onAllNodesWithText("Fake Show").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Fake Show").performClick()
        compose.waitForIdle() // let the sheet finish animating before tapping through it

        eventually(15_000) {
            compose.onAllNodesWithText("Subscribe").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Subscribe").performClick()

        eventually(15_000) {
            compose.onAllNodesWithText("Could not subscribe", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }

        // Wait out the snackbar's display window (~4 s): pre-fix, consumeMessage() then
        // cleared the only copy of the reason, which had been hidden behind the sheet.
        Thread.sleep(6_000)

        compose.onNodeWithText("Could not subscribe", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Find a podcast").assertExists() // the detail sheet is still open
    }
}

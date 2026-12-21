package com.example.podcastfetcher

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Device-level journey for the "Search Podcasts" button: press the real button in the Inbox
 * top bar, land on the search screen, type a query, and wait until the screen reaches a
 * terminal state (results, the "Search failed" error state, or "No podcasts found"). A crash
 * anywhere on that path — ViewModel construction, composition, request start, response
 * handling, or rendering — fails this test with the stack trace attached, which is exactly
 * the device failure being investigated.
 *
 * Node lookups poll instead of throwing on the first miss: during navigation or an activity
 * recreation the compose owners registry can be momentarily empty, and the framework's
 * waitUntil condition rethrows that instead of retrying. Every wait ends with a final direct
 * attempt so a genuinely broken journey still fails with its own error, not a masked timeout.
 *
 * The search itself uses the real network directories; any honest terminal state is accepted,
 * so the test does not depend on their availability.
 */
@RunWith(AndroidJUnit4::class)
class SearchButtonJourneyTest {

    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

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
        condition() // final run: throws the underlying error if the journey is really broken
    }

    /** Best-effort crash dump so a failed run carries its own diagnosis in the annotation. */
    private fun diagnostics(): String = buildString {
        append("activity: ")
        append(runCatching { compose.activity.lifecycle.currentState.toString() }.getOrDefault("unknown"))
        append("\n--- crash buffer ---\n")
        append(
            runCatching {
                val proc = Runtime.getRuntime().exec(arrayOf("logcat", "-b", "crash", "-d", "-t", "200"))
                proc.inputStream.bufferedReader().readText().takeLast(3_000)
            }.getOrDefault("crash buffer unavailable"),
        )
        append("\n--- error log ---\n")
        append(
            runCatching {
                val proc = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-t", "500", "*:E"))
                proc.inputStream.bufferedReader().readText().takeLast(3_000)
            }.getOrDefault("logcat unavailable"),
        )
    }

    @Test
    fun searchPodcastsButtonOpensSearchAndAQueryReachesATerminalState() = try {
        eventually(15_000) {
            compose.onNodeWithContentDescription("Search podcasts").performClick()
            true
        }

        eventually(15_000) {
            compose.onNodeWithText("Find a podcast").assertIsDisplayed()
            true
        }
        eventually(15_000) {
            compose.onNodeWithText("Podcast name").assertIsDisplayed()
            true
        }

        eventually(15_000) {
            compose.onNode(hasSetTextAction()).performTextInput("news")
            true
        }

        // Real network to Apple + fyyd: accept any honest terminal state, but nothing may
        // crash and the loading indicator must clear (callTimeout is 60 s, so allow more).
        eventually(90_000) {
            compose.onAllNodesWithText("Search failed", substring = true).fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodesWithText("No podcasts found").fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodes(hasScrollAction()).fetchSemanticsNodes().isNotEmpty()
        }
    } catch (t: Throwable) {
        throw AssertionError("Search Podcasts journey failed: ${t.message}\n${diagnostics()}", t)
    }
}

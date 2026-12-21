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
 * The search itself uses the real network directories; any honest terminal state is accepted,
 * so the test does not depend on their availability.
 */
@RunWith(AndroidJUnit4::class)
class SearchButtonJourneyTest {

    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun searchPodcastsButtonOpensSearchAndAQueryReachesATerminalState() {
        compose.onNodeWithContentDescription("Search podcasts").performClick()

        compose.onNodeWithText("Find a podcast").assertIsDisplayed()
        compose.onNodeWithText("Podcast name").assertIsDisplayed()

        compose.onNode(hasSetTextAction()).performTextInput("news")

        // callTimeout in the search engine is 60 s, so allow slightly more before declaring
        // the screen stuck. The loading indicator clearing into one of these states is the
        // "no hang" half of the contract.
        compose.waitUntil(90_000) {
            compose.onAllNodesWithText("Search failed", substring = true).fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodesWithText("No podcasts found").fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodes(hasScrollAction()).fetchSemanticsNodes().isNotEmpty()
        }
    }
}

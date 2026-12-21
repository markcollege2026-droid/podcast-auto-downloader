package com.example.podcastfetcher

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.podcastfetcher.core.Notifications
import com.example.podcastfetcher.data.repo.EpisodeRepository
import com.example.podcastfetcher.ui.inbox.InboxScreen
import com.example.podcastfetcher.ui.inbox.InboxViewModel
import com.example.podcastfetcher.ui.search.SearchScreen
import com.example.podcastfetcher.ui.search.SearchViewModel
import com.example.podcastfetcher.ui.settings.SettingsScreen
import com.example.podcastfetcher.ui.settings.SettingsViewModel
import com.example.podcastfetcher.ui.subscriptions.SubscriptionsScreen
import com.example.podcastfetcher.ui.subscriptions.SubscriptionsViewModel
import com.example.podcastfetcher.ui.theme.PodcastFetcherTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Single activity; all screens are Compose destinations behind Navigation Compose. */
class MainActivity : ComponentActivity() {

    private val container: AppContainer by lazy { (application as PodcastFetcherApp).container }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            // Nothing to do either way: notifications are best-effort and the app works without.
            lifecycleScope.launch {
                container.settingsRepository.setNotificationsPromptShown(true)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIntent(intent)
        askForNotificationPermissionIfNeeded()

        setContent {
            PodcastFetcherTheme {
                PodcastFetcherNavHost()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        // Tells the share flow that the user has been back in the app since sharing, which is a
        // precondition for the "delete automatically after sharing" option.
        container.onAppResumed()
    }

    /** Records that the app opened from a notification and opens the requested tab. */
    private fun handleIntent(intent: Intent?) {
        val episodeId = intent?.getLongExtra(Notifications.EXTRA_EPISODE_ID, -1L) ?: -1L
        val requestedTab = intent?.getStringExtra(EXTRA_OPEN_TAB)
        if (episodeId > 0 || requestedTab != null) {
            pendingTab = when (requestedTab) {
                TAB_DOWNLOADED -> EpisodeRepository.Tab.DOWNLOADED
                TAB_DISMISSED -> EpisodeRepository.Tab.DISMISSED
                else -> pendingTab
            }
            if (episodeId > 0) pendingEpisodeId = episodeId
        }
    }

    /**
     * Asks for POST_NOTIFICATIONS on API 33+ once, the first time the app is opened.
     */
    private fun askForNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (Notifications.canPostNotifications(this)) return
        lifecycleScope.launch {
            val settings = container.settingsRepository.settings.first()
            if (settings.notificationsPromptShown) return@launch
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    companion object {
        const val EXTRA_OPEN_TAB = "com.example.podcastfetcher.extra.OPEN_TAB"
        const val TAB_INBOX = "inbox"
        const val TAB_DOWNLOADED = "downloaded"
        const val TAB_DISMISSED = "dismissed"

        /** Set from a notification intent; consumed by the Inbox screen once it is composed. */
        @Volatile
        var pendingTab: EpisodeRepository.Tab? = null

        @Volatile
        var pendingEpisodeId: Long? = null
    }
}

private object Routes {
    const val INBOX = "inbox"
    const val SEARCH = "search"
    const val SUBSCRIPTIONS = "subscriptions"
    const val SETTINGS = "settings"
}

@Composable
private fun PodcastFetcherNavHost() {
    val navController = rememberNavController()
    NavHost(navController = navController, startDestination = Routes.INBOX) {
        composable(Routes.INBOX) {
            val viewModel: InboxViewModel = viewModel()
            // Consume a tab/episode request that came from a notification tap.
            androidx.compose.runtime.LaunchedEffect(Unit) {
                MainActivity.pendingTab?.let { tab ->
                    viewModel.selectTab(tab)
                    MainActivity.pendingTab = null
                }
                MainActivity.pendingEpisodeId = null
            }
            InboxScreen(
                viewModel = viewModel,
                onOpenSearch = { navController.navigate(Routes.SEARCH) },
                onOpenSubscriptions = { navController.navigate(Routes.SUBSCRIPTIONS) },
                onOpenSettings = { navController.navigate(Routes.SETTINGS) },
            )
        }
        composable(Routes.SEARCH) {
            val viewModel: SearchViewModel = viewModel()
            SearchScreen(viewModel = viewModel, onBack = { navController.popBackStack() })
        }
        composable(Routes.SUBSCRIPTIONS) {
            val viewModel: SubscriptionsViewModel = viewModel()
            SubscriptionsScreen(
                viewModel = viewModel,
                onBack = { navController.popBackStack() },
                onOpenSearch = { navController.navigate(Routes.SEARCH) },
            )
        }
        composable(Routes.SETTINGS) {
            val viewModel: SettingsViewModel = viewModel()
            SettingsScreen(viewModel = viewModel, onBack = { navController.popBackStack() })
        }
    }
}

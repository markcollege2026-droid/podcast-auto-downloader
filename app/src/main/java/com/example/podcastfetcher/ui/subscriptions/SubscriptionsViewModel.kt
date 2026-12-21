package com.example.podcastfetcher.ui.subscriptions

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.podcastfetcher.PodcastFetcherApp
import com.example.podcastfetcher.core.EpisodeStorage
import com.example.podcastfetcher.data.db.PodcastEntity
import com.example.podcastfetcher.data.model.EpisodeStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SubscriptionItem(
    val podcast: PodcastEntity,
    val inboxCount: Int,
    val downloadedCount: Int,
    val isChecking: Boolean,
)

data class SubscriptionsUiState(
    val items: List<SubscriptionItem> = emptyList(),
    val message: String? = null,
)

class SubscriptionsViewModel(application: Application) : AndroidViewModel(application) {

    private val container = (application as PodcastFetcherApp).container

    private val message = MutableStateFlow<String?>(null)
    private val checkingFlow = MutableStateFlow<Set<Long>>(emptySet())

    val state: StateFlow<SubscriptionsUiState> = combine(
        container.podcastRepository.podcasts,
        container.database.episodeDao().observeByStatus(EpisodeStatus.NEW),
        container.database.episodeDao().observeByStatus(EpisodeStatus.DOWNLOADED),
        checkingFlow,
    ) { podcasts, newEpisodes, downloaded, checking ->
        val newByPodcast = newEpisodes.groupingBy { it.podcastId }.eachCount()
        val downloadedByPodcast = downloaded.groupingBy { it.podcastId }.eachCount()
        SubscriptionsUiState(
            items = podcasts.map { podcast ->
                SubscriptionItem(
                    podcast = podcast,
                    inboxCount = newByPodcast[podcast.id] ?: 0,
                    downloadedCount = downloadedByPodcast[podcast.id] ?: 0,
                    isChecking = podcast.id in checking,
                )
            },
        )
    }.combine(message) { state, msg -> state.copy(message = msg) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SubscriptionsUiState())

    fun unsubscribe(podcastId: Long) {
        viewModelScope.launch {
            // Delete local files that belonged to this podcast before cascading the rows.
            val paths = container.database.episodeDao().getByPodcast(podcastId)
                .mapNotNull { it.localPath }
            val storage = EpisodeStorage(getApplication())
            paths.forEach { storage.delete(it) }
            container.podcastRepository.unsubscribe(podcastId)
            message.value = "Unsubscribed"
        }
    }

    fun checkPodcastNow(podcastId: Long) {
        viewModelScope.launch {
            checkingFlow.value = checkingFlow.value + podcastId
            val outcome = container.podcastRepository.checkPodcast(podcastId)
            checkingFlow.value = checkingFlow.value - podcastId
            message.value = when {
                outcome == null -> "Podcast not found"
                outcome.error != null -> "Check failed: ${outcome.error}"
                outcome.notModified -> "No changes"
                outcome.newEpisodes.isEmpty() -> "No new episodes"
                else -> "${outcome.newEpisodes.size} new episode(s)"
            }
        }
    }

    fun consumeMessage() {
        message.value = null
    }
}

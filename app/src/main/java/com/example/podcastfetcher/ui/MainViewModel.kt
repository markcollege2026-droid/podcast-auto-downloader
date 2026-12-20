package com.example.podcastfetcher.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.podcastfetcher.AppContainer
import com.example.podcastfetcher.domain.model.Episode
import com.example.podcastfetcher.domain.model.FirstRunChoice
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class MainUiState(
    val podcastTitle: String? = null,
    val hasFeed: Boolean = false,
    val firstRunDone: Boolean = false,
    val lastCheckMillis: Long? = null,
    val nextCheckMillis: Long? = null,
    val lastError: String? = null,
    val pendingFirstRunCount: Int = 0,
    val episodes: List<Episode> = emptyList(),
    val message: String? = null,
)

class MainViewModel(private val container: AppContainer) : ViewModel() {

    private val repository = container.repository
    private val _state = MutableStateFlow(MainUiState())
    val state: StateFlow<MainUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            combine(
                repository.observeSettings(),
                repository.observeEpisodes(),
                repository.observePendingCount(),
            ) { settings, episodes, pending ->
                MainUiState(
                    podcastTitle = settings.podcastTitle,
                    hasFeed = settings.feedUrl.isNotBlank(),
                    firstRunDone = settings.firstRunDone,
                    lastCheckMillis = settings.lastCheckMillis,
                    lastError = settings.lastError,
                    pendingFirstRunCount = pending,
                    episodes = episodes,
                )
            }.collect { fresh ->
                _state.update { fresh.copy(nextCheckMillis = it.nextCheckMillis, message = it.message) }
            }
        }
        viewModelScope.launch {
            while (isActive) {
                val next = container.workScheduler.nextPeriodicCheckMillis()
                _state.update { it.copy(nextCheckMillis = next) }
                delay(REFRESH_NEXT_CHECK_MS)
            }
        }
    }

    fun checkNow() {
        container.workQueue.requestCheckNow()
        _state.update { it.copy(message = "Check queued") }
    }

    fun download(guid: String) {
        viewModelScope.launch {
            container.episodeActions.queueDownload(guid)
            _state.update { it.copy(message = "Download queued") }
        }
    }

    fun deleteFile(guid: String) {
        viewModelScope.launch {
            container.episodeActions.deleteFile(guid)
            _state.update { it.copy(message = "File deleted") }
        }
    }

    fun applyFirstRun(choice: FirstRunChoice, latestCount: Int) {
        viewModelScope.launch {
            container.applyFirstRunChoice(choice, latestCount)
            _state.update { it.copy(message = "Downloads queued according to your choice") }
        }
    }

    fun dismissMessage() {
        _state.update { it.copy(message = null) }
    }

    private companion object {
        const val REFRESH_NEXT_CHECK_MS = 30_000L
    }
}

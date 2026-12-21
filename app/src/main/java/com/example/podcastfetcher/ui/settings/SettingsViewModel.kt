package com.example.podcastfetcher.ui.settings

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.podcastfetcher.PodcastFetcherApp
import com.example.podcastfetcher.data.repo.AppSettings
import com.example.podcastfetcher.work.CheckScheduler
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SettingsUiState(
    val settings: AppSettings = AppSettings(),
    val storageBytes: Long = 0L,
    val downloadedCount: Int = 0,
    val canPostNotifications: Boolean = true,
)

class SettingsViewModel(application: Application) : AndroidViewModel(application) {

    private val container = (application as PodcastFetcherApp).container

    private val storageFlow = kotlinx.coroutines.flow.MutableStateFlow(0L)

    val state: StateFlow<SettingsUiState> = combine(
        container.settingsRepository.settings,
        storageFlow,
    ) { settings, storage ->
        SettingsUiState(
            settings = settings,
            storageBytes = storage,
            downloadedCount = 0,
            canPostNotifications = com.example.podcastfetcher.core.Notifications.canPostNotifications(getApplication()),
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SettingsUiState())

    init {
        refreshStorage()
    }

    fun refreshStorage() {
        viewModelScope.launch {
            storageFlow.value = runCatching { container.storage.totalBytes() }.getOrDefault(0L)
        }
    }

    fun setCheckInterval(minutes: Int) {
        viewModelScope.launch {
            container.settingsRepository.setCheckIntervalMinutes(minutes)
            rescheduleChecks()
        }
    }

    fun setWifiOnly(enabled: Boolean) {
        viewModelScope.launch {
            container.settingsRepository.setWifiOnly(enabled)
            rescheduleChecks()
        }
    }

    fun setOnlyWhileCharging(enabled: Boolean) {
        viewModelScope.launch { container.settingsRepository.setOnlyWhileCharging(enabled) }
    }

    fun setAutoDownload(enabled: Boolean) {
        viewModelScope.launch { container.settingsRepository.setAutoDownload(enabled) }
    }

    fun setAutoDeleteAfterShare(enabled: Boolean) {
        viewModelScope.launch { container.settingsRepository.setAutoDeleteAfterShare(enabled) }
    }

    private suspend fun rescheduleChecks() {
        CheckScheduler.reschedule(getApplication(), container.settingsRepository.current())
    }
}

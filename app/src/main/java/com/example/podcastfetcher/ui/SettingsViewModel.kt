package com.example.podcastfetcher.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.podcastfetcher.AppContainer
import com.example.podcastfetcher.domain.FeedUrlValidator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SettingsForm(
    val url: String = "",
    val intervalMinutes: Long = 60,
    val wifiOnly: Boolean = true,
    val chargingOnly: Boolean = false,
    val urlError: String? = null,
    val loaded: Boolean = false,
    val saved: Boolean = false,
)

class SettingsViewModel(private val container: AppContainer) : ViewModel() {

    private val _form = MutableStateFlow(SettingsForm())
    val form: StateFlow<SettingsForm> = _form.asStateFlow()

    init {
        viewModelScope.launch {
            val s = container.repository.settings()
            _form.value = SettingsForm(
                url = s.feedUrl,
                intervalMinutes = s.intervalMinutes,
                wifiOnly = s.wifiOnly,
                chargingOnly = s.chargingOnly,
                loaded = true,
            )
        }
    }

    fun onUrlChange(value: String) = _form.update { it.copy(url = value, urlError = null, saved = false) }

    fun onIntervalChange(minutes: Long) = _form.update { it.copy(intervalMinutes = minutes, saved = false) }

    fun onWifiOnlyChange(value: Boolean) = _form.update { it.copy(wifiOnly = value, saved = false) }

    fun onChargingOnlyChange(value: Boolean) = _form.update { it.copy(chargingOnly = value, saved = false) }

    fun save() {
        val form = _form.value
        val error = FeedUrlValidator.validate(form.url)
        if (error != null) {
            _form.update { it.copy(urlError = error, saved = false) }
            return
        }
        viewModelScope.launch {
            val url = FeedUrlValidator.normalize(form.url)
            container.repository.saveConfig(url, form.intervalMinutes, form.wifiOnly, form.chargingOnly)
            container.workScheduler.reschedulePeriodicCheck(container.repository.settings())
            container.workQueue.requestCheckNow()
            _form.update { it.copy(url = url, saved = true) }
        }
    }
}

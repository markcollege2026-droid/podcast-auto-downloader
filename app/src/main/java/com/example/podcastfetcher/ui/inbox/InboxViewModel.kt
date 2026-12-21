package com.example.podcastfetcher.ui.inbox

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.podcastfetcher.PodcastFetcherApp
import com.example.podcastfetcher.data.db.EpisodeEntity
import com.example.podcastfetcher.data.db.EpisodeWithPodcastEntity
import com.example.podcastfetcher.data.repo.AppSettings
import com.example.podcastfetcher.data.repo.EpisodeRepository
import com.example.podcastfetcher.data.repo.SettingsRepository
import com.example.podcastfetcher.domain.ShareDecision
import com.example.podcastfetcher.domain.ShareStateMachine
import com.example.podcastfetcher.work.CheckScheduler
import com.example.podcastfetcher.work.DownloadEpisodeWorker
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

/** State of the main screen (Inbox / Downloaded / Dismissed). */
data class InboxUiState(
    val tab: EpisodeRepository.Tab = EpisodeRepository.Tab.INBOX,
    val episodes: List<EpisodeWithPodcastEntity> = emptyList(),
    val podcastCount: Int = 0,
    val settings: AppSettings = AppSettings(),
    val storageBytes: Long = 0L,
    val isChecking: Boolean = false,
    val message: String? = null,
)

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class InboxViewModel(application: Application) : AndroidViewModel(application) {

    private val container = (application as PodcastFetcherApp).container
    private val repository: EpisodeRepository = container.episodeRepository

    private val tab = MutableStateFlow(EpisodeRepository.Tab.INBOX)
    private val checking = MutableStateFlow(false)
    private val message = MutableStateFlow<String?>(null)

    private val episodesFlow = tab.flatMapLatest { current -> repository.observeTab(current) }

    val uiState: StateFlow<InboxUiState> = combine(
        tab,
        episodesFlow,
        container.podcastRepository.podcasts,
        container.settingsRepository.settings,
        checking,
    ) { currentTab, episodes, podcasts, settings, isChecking ->
        InboxUiState(
            tab = currentTab,
            episodes = episodes,
            podcastCount = podcasts.size,
            settings = settings,
            storageBytes = runCatching { container.storage.totalBytes() }.getOrDefault(0L),
            isChecking = isChecking,
        )
    }.combine(message) { state, msg -> state.copy(message = msg) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), InboxUiState())

    /** Episodes in SHARE_PENDING that still need an answer, newest first. */
    val sharePendingEpisodes: StateFlow<List<EpisodeWithPodcastEntity>> =
        repository.observeTab(EpisodeRepository.Tab.DOWNLOADED)
            .map { list -> list.filter { it.episode.status == com.example.podcastfetcher.data.model.EpisodeStatus.SHARE_PENDING } }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Episodes the user answered "Ask me later" for; they stay out of the automatic sheet. */
    private val snoozedShares = MutableStateFlow<Set<Long>>(emptySet())

    private val clockTicker: Flow<Unit> = flow {
        while (true) {
            emit(Unit)
            delay(1_000)
        }
    }

    /**
     * The episode the "Did it send?" sheet should ask about right now, or null.
     *
     * The sheet appears as soon as the app is resumed after sharing, or after 60 seconds if the
     * app never left the foreground. Episodes the user deferred with "Ask me later" are skipped
     * (they keep the Resolve badge in the Downloaded tab instead).
     */
    val sharePromptEpisodeId: StateFlow<Long?> = combine(
        sharePendingEpisodes,
        clockTicker,
        snoozedShares,
    ) { episodes, _, snoozed ->
        val now = System.currentTimeMillis()
        episodes.firstOrNull { item ->
            val episode = item.episode
            if (episode.id in snoozed) return@firstOrNull false
            val resumedSinceShare = container.hasBeenResumedSinceShare(episode.id)
            val waitedLongEnough = episode.sharePendingSince?.let {
                now - it >= ShareStateMachine.PROMPT_DELAY_MS
            } ?: true
            resumedSinceShare || waitedLongEnough
        }?.episode?.id
    }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun snoozeSharePrompt(episodeId: Long) {
        snoozedShares.value = snoozedShares.value + episodeId
    }

    init {
        // Drives the opt-in "delete automatically after sharing" option: every 15 seconds the
        // SHARE_PENDING episodes are checked against the 2-minute + app-resumed rule.
        viewModelScope.launch {
            while (true) {
                delay(AUTO_DELETE_POLL_MS)
                runCatching {
                    val settings = container.settingsRepository.current()
                    if (!settings.autoDeleteAfterShare) return@runCatching
                    sharePendingEpisodes.value.forEach { item ->
                        maybeAutoDelete(item.episode)
                    }
                }
            }
        }
    }

    fun selectTab(newTab: EpisodeRepository.Tab) {
        tab.value = newTab
    }

    fun checkNow() {
        if (checking.value) return
        viewModelScope.launch {
            checking.value = true
            CheckScheduler.checkNow(getApplication(), container.settingsRepository.current().wifiOnly)
            delay(1_500)
            checking.value = false
            message.value = "Checking feeds in the background…"
        }
    }

    fun download(episodeId: Long) {
        viewModelScope.launch {
            repository.markDownloading(episodeId)
            // A download the user asked for explicitly ignores "Only while charging".
            DownloadEpisodeWorker.enqueue(getApplication(), episodeId)
        }
    }

    fun cancelDownload(episodeId: Long) {
        DownloadEpisodeWorker.cancel(getApplication(), episodeId)
    }

    fun dismiss(episodeId: Long) {
        viewModelScope.launch { repository.dismiss(episodeId) }
    }

    fun restore(episodeId: Long) {
        viewModelScope.launch { repository.restore(episodeId) }
    }

    fun dismissAll() {
        viewModelScope.launch {
            val count = repository.dismissAllNew()
            message.value = if (count > 0) "Dismissed $count episode(s)" else "Nothing to dismiss"
        }
    }

    fun deleteFile(episodeId: Long) {
        viewModelScope.launch {
            repository.deleteLocalFile(episodeId)
            container.clearSharePrompt(episodeId)
            message.value = "File deleted"
        }
    }

    fun resolveShare(episodeId: Long, decision: ShareDecision) {
        viewModelScope.launch {
            repository.resolveShare(episodeId, decision)
            when (decision) {
                ShareDecision.ASK_LATER -> snoozeSharePrompt(episodeId)
                else -> {
                    container.clearSharePrompt(episodeId)
                    snoozedShares.value = snoozedShares.value - episodeId
                }
            }
            message.value = when (decision) {
                ShareDecision.YES_DELETE -> "File deleted"
                ShareDecision.NO_KEEP -> "File kept"
                ShareDecision.ASK_LATER -> "You can resolve it from the Downloaded tab"
            }
        }
    }

    /** Applies the "delete automatically after sharing" policy to one episode, if it applies. */
    fun maybeAutoDelete(episode: EpisodeEntity) {
        viewModelScope.launch {
            val settings = container.settingsRepository.current()
            if (!settings.autoDeleteAfterShare) return@launch
            val shouldDelete = ShareStateMachine.shouldAutoDelete(
                status = episode.status,
                sharePendingSince = episode.sharePendingSince,
                now = System.currentTimeMillis(),
                appResumedSinceShare = container.hasBeenResumedSinceShare(episode.id),
            )
            if (shouldDelete) {
                repository.resolveShare(episode.id, ShareDecision.YES_DELETE)
                container.clearSharePrompt(episode.id)
                message.value = "Deleted after sharing"
            }
        }
    }

    fun consumeMessage() {
        message.value = null
    }

    suspend fun updateSettings(transform: suspend (SettingsRepository) -> Unit) {
        transform(container.settingsRepository)
    }

    fun fileFor(episode: EpisodeEntity): File? = container.storage.fileForPath(episode.localPath)

    companion object {
        private const val AUTO_DELETE_POLL_MS = 15_000L
    }
}

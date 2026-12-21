package com.example.podcastfetcher.ui.inbox

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.podcastfetcher.core.ShareHelper
import com.example.podcastfetcher.data.db.EpisodeWithPodcastEntity
import com.example.podcastfetcher.data.model.EpisodeStatus
import com.example.podcastfetcher.data.repo.EpisodeRepository
import com.example.podcastfetcher.domain.ShareDecision
import com.example.podcastfetcher.ui.common.Artwork
import com.example.podcastfetcher.ui.common.Badge
import com.example.podcastfetcher.ui.common.Formatters
import com.example.podcastfetcher.ui.common.MessageState
import kotlinx.coroutines.launch
import androidx.compose.ui.res.painterResource
import com.example.podcastfetcher.R

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun InboxScreen(
    viewModel: InboxViewModel,
    onOpenSearch: () -> Unit,
    onOpenSubscriptions: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val pendingShares by viewModel.sharePendingEpisodes.collectAsStateWithLifecycle()
    val promptEpisodeId by viewModel.sharePromptEpisodeId.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var showDismissAllDialog by remember { mutableStateOf(false) }
    var deleteCandidate by remember { mutableStateOf<EpisodeWithPodcastEntity?>(null) }
    var sharePromptFor by remember { mutableStateOf<EpisodeWithPodcastEntity?>(null) }

    // Show the "did it send?" sheet once the app is resumed (or after 60 s if it never left),
    // for an episode that is SHARE_PENDING and was not deferred with "Ask me later".
    LaunchedEffect(promptEpisodeId, pendingShares) {
        val target = promptEpisodeId
        if (target == null) {
            sharePromptFor = null
        } else if (sharePromptFor == null) {
            sharePromptFor = pendingShares.firstOrNull { it.episode.id == target }
        }
    }

    // Transient messages from the ViewModel.
    LaunchedEffect(state.message) {
        state.message?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.consumeMessage()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Podcast Fetcher") },
                actions = {
                    IconButton(onClick = { viewModel.checkNow() }, enabled = !state.isChecking) {
                        if (state.isChecking) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(painterResource(R.drawable.ic_refresh), contentDescription = "Check now")
                        }
                    }
                    IconButton(onClick = onOpenSearch) {
                        Icon(painterResource(R.drawable.ic_cloud_download), contentDescription = "Search podcasts")
                    }
                    IconButton(onClick = onOpenSubscriptions) {
                        Icon(painterResource(R.drawable.ic_inbox), contentDescription = "Subscriptions")
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(painterResource(R.drawable.ic_settings), contentDescription = "Settings")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            TabRow(selectedTabIndex = state.tab.ordinal) {
                EpisodeRepository.Tab.entries.forEach { tab ->
                    val label = when (tab) {
                        EpisodeRepository.Tab.INBOX -> "Inbox"
                        EpisodeRepository.Tab.DOWNLOADED -> "Downloaded"
                        EpisodeRepository.Tab.DISMISSED -> "Dismissed"
                    }
                    Tab(
                        selected = state.tab == tab,
                        onClick = { viewModel.selectTab(tab) },
                        text = { Text(label) },
                    )
                }
            }

            when {
                state.podcastCount == 0 -> {
                    MessageState(
                        icon = painterResource(R.drawable.ic_cloud_download),
                        title = "No subscriptions yet",
                        body = "Search for a podcast by name and subscribe. The app finds its RSS feed for you.",
                        actionLabel = "Search podcasts",
                        onAction = onOpenSearch,
                        modifier = Modifier.weight(1f),
                    )
                }
                state.episodes.isEmpty() -> {
                    val (icon, title, body) = when (state.tab) {
                        EpisodeRepository.Tab.INBOX -> Triple(
                            painterResource(R.drawable.ic_check_circle),
                            "Inbox is empty",
                            "New episodes released since you subscribed will show up here. " +
                                "Interval: ${Formatters.intervalLabel(state.settings.checkIntervalMinutes)}.",
                        )
                        EpisodeRepository.Tab.DOWNLOADED -> Triple(
                            painterResource(R.drawable.ic_download),
                            "Nothing downloaded",
                            "Downloaded episodes live here until you share and delete them.",
                        )
                        EpisodeRepository.Tab.DISMISSED -> Triple(
                            painterResource(R.drawable.ic_delete_sweep),
                            "Nothing dismissed",
                            "Episodes you knock off the Inbox can be restored from here.",
                        )
                    }
                    MessageState(icon = icon, title = title, body = body, modifier = Modifier.weight(1f))
                }
                else -> {
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (state.tab == EpisodeRepository.Tab.INBOX) {
                            item(key = "inbox-header") {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = "${state.episodes.size} episode(s) waiting",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    TextButton(onClick = { showDismissAllDialog = true }) {
                                        Icon(painterResource(R.drawable.ic_delete_sweep), contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Dismiss all")
                                    }
                                }
                            }
                        }
                        items(state.episodes, key = { it.episode.id }) { item ->
                            val dismissible = state.tab == EpisodeRepository.Tab.INBOX &&
                                (item.episode.status == EpisodeStatus.NEW ||
                                    item.episode.status == EpisodeStatus.FAILED)
                            SwipeToDismissWrapper(
                                enabled = dismissible,
                                onDismissed = {
                                    viewModel.dismiss(item.episode.id)
                                    scope.launch {
                                        val result = snackbarHostState.showSnackbar(
                                            message = "Dismissed \"${item.episode.title}\"",
                                            actionLabel = "Undo",
                                            duration = SnackbarDuration.Short,
                                        )
                                        if (result == SnackbarResult.ActionPerformed) {
                                            viewModel.restore(item.episode.id)
                                        }
                                    }
                                },
                            ) {
                            EpisodeCard(
                                item = item,
                                tab = state.tab,
                                onDownload = { viewModel.download(item.episode.id) },
                                onCancel = { viewModel.cancelDownload(item.episode.id) },
                                onDismiss = {
                                    viewModel.dismiss(item.episode.id)
                                    scope.launch {
                                        val result = snackbarHostState.showSnackbar(
                                            message = "Dismissed \"${item.episode.title}\"",
                                            actionLabel = "Undo",
                                            duration = SnackbarDuration.Short,
                                        )
                                        if (result == SnackbarResult.ActionPerformed) {
                                            viewModel.restore(item.episode.id)
                                        }
                                    }
                                },
                                onRestore = { viewModel.restore(item.episode.id) },
                                onShare = {
                                    val file = viewModel.fileFor(item.episode)
                                    val chooser = if (file != null) {
                                        ShareHelper.buildChooser(
                                            context = context,
                                            episodeId = item.episode.id,
                                            file = file,
                                            mimeType = item.episode.mimeType,
                                            title = item.episode.title,
                                        )
                                    } else {
                                        null
                                    }
                                    if (chooser == null) {
                                        scope.launch {
                                            snackbarHostState.showSnackbar("The file is no longer on this device")
                                        }
                                    } else {
                                        context.startActivity(chooser)
                                    }
                                },
                                onPlay = {
                                    val file = viewModel.fileFor(item.episode)
                                    if (file != null && file.exists()) {
                                        runCatching {
                                            context.startActivity(
                                                ShareHelper.buildPlayIntent(context, file, item.episode.mimeType),
                                            )
                                        }
                                    }
                                },
                                onDelete = { deleteCandidate = item },
                                onResolveShare = { sharePromptFor = item },
                            )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showDismissAllDialog) {
        AlertDialog(
            onDismissRequest = { showDismissAllDialog = false },
            title = { Text("Dismiss all episodes?") },
            text = { Text("Every episode in the Inbox will be marked as dismissed. You can restore them from the Dismissed tab.") },
            confirmButton = {
                TextButton(onClick = {
                    showDismissAllDialog = false
                    viewModel.dismissAll()
                }) { Text("Dismiss all") }
            },
            dismissButton = {
                TextButton(onClick = { showDismissAllDialog = false }) { Text("Cancel") }
            },
        )
    }

    deleteCandidate?.let { candidate ->
        AlertDialog(
            onDismissRequest = { deleteCandidate = null },
            title = { Text("Delete the local file?") },
            text = { Text("\"${candidate.episode.title}\" will be removed from this device. The episode stays in your library so it never comes back to the Inbox.") },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.deleteFile(candidate.episode.id)
                    deleteCandidate = null
                }) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { deleteCandidate = null }) { Text("Cancel") }
            },
        )
    }

    sharePromptFor?.let { episode ->
        SharePromptSheet(
            episode = episode,
            onYesDelete = {
                viewModel.resolveShare(episode.episode.id, ShareDecision.YES_DELETE)
                sharePromptFor = null
            },
            onNoKeep = {
                viewModel.resolveShare(episode.episode.id, ShareDecision.NO_KEEP)
                sharePromptFor = null
            },
            onAskLater = {
                viewModel.resolveShare(episode.episode.id, ShareDecision.ASK_LATER)
                sharePromptFor = null
            },
        )
    }
}

@Composable
private fun EpisodeCard(
    item: EpisodeWithPodcastEntity,
    tab: EpisodeRepository.Tab,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
    onRestore: () -> Unit,
    onShare: () -> Unit,
    onPlay: () -> Unit,
    onDelete: () -> Unit,
    onResolveShare: () -> Unit,
) {
    val episode = item.episode
    val podcastTitle = item.podcast?.title ?: "Unknown podcast"
    val artworkUrl = episode.artworkUrl ?: item.podcast?.artworkUrl

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Artwork(url = artworkUrl, contentDescription = podcastTitle, size = 64.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = podcastTitle,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = episode.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                    val meta = buildList {
                        episode.pubDate?.let { add(Formatters.date(it)) }
                        episode.durationSec?.let { add(Formatters.duration(it)) }
                        episode.sizeBytes?.let { add(Formatters.bytes(it)) }
                    }.joinToString(" · ")
                    if (meta.isNotBlank()) {
                        Text(
                            text = meta,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    when (episode.status) {
                        EpisodeStatus.FAILED -> {
                            Spacer(Modifier.height(4.dp))
                            Badge(
                                text = "Failed" + (episode.errorMessage?.let { ": $it" } ?: ""),
                                error = true,
                            )
                        }
                        EpisodeStatus.DOWNLOADING -> {
                            Spacer(Modifier.height(6.dp))
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                        EpisodeStatus.SHARE_PENDING -> {
                            Spacer(Modifier.height(4.dp))
                            Badge(text = "Resolve: did it send?")
                        }
                        EpisodeStatus.DOWNLOADED -> {
                            Spacer(Modifier.height(4.dp))
                            Badge(text = "Downloaded")
                        }
                        else -> Unit
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                when (tab) {
                    EpisodeRepository.Tab.INBOX -> {
                        when (episode.status) {
                            EpisodeStatus.DOWNLOADING -> {
                                TextButton(onClick = onCancel) { Text("Cancel") }
                            }
                            EpisodeStatus.FAILED -> {
                                TextButton(onClick = onDismiss) { Text("Dismiss") }
                                FilledTonalButton(onClick = onDownload) {
                                    Icon(painterResource(R.drawable.ic_refresh), null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Retry")
                                }
                            }
                            else -> {
                                TextButton(onClick = onDismiss) { Text("Dismiss") }
                                FilledTonalButton(onClick = onDownload) {
                                    Icon(painterResource(R.drawable.ic_download), null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Download")
                                }
                            }
                        }
                    }
                    EpisodeRepository.Tab.DOWNLOADED -> {
                        if (episode.status == EpisodeStatus.SHARE_PENDING) {
                            Button(onClick = onResolveShare) { Text("Resolve") }
                        }
                        IconButton(onClick = onPlay) {
                            Icon(painterResource(R.drawable.ic_play), contentDescription = "Play in another app")
                        }
                        FilledTonalButton(onClick = onShare) {
                            Icon(painterResource(R.drawable.ic_share), null, Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Share")
                        }
                        IconButton(onClick = onDelete) {
                            Icon(painterResource(R.drawable.ic_delete), contentDescription = "Delete file")
                        }
                    }
                    EpisodeRepository.Tab.DISMISSED -> {
                        FilledTonalButton(onClick = onRestore) {
                            Icon(painterResource(R.drawable.ic_restore), null, Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Restore to Inbox")
                        }
                    }
                }
            }
        }
    }
}

/**
 * Swipe-left-to-dismiss wrapper used for Inbox rows. The card itself still has a Dismiss
 * button, so the gesture is a shortcut rather than the only way to dismiss.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun SwipeToDismissWrapper(
    enabled: Boolean,
    onDismissed: () -> Unit,
    content: @Composable () -> Unit,
) {
    if (!enabled) {
        content()
        return
    }
    val state = androidx.compose.material3.rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            if (value == androidx.compose.material3.SwipeToDismissBoxValue.EndToStart) {
                onDismissed()
                true
            } else {
                false
            }
        },
    )
    androidx.compose.material3.SwipeToDismissBox(
        state = state,
        enableDismissFromStartToEnd = false,
        enableDismissFromEndToStart = true,
        backgroundContent = {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 24.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_delete_sweep),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                )
            }
        },
    ) {
        content()
    }
}

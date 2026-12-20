package com.example.podcastfetcher.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.example.podcastfetcher.domain.model.Episode
import com.example.podcastfetcher.domain.model.EpisodeStatus
import com.example.podcastfetcher.domain.ApplyFirstRunChoice
import com.example.podcastfetcher.domain.model.FirstRunChoice
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(viewModel: MainViewModel, onOpenSettings: () -> Unit) {
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* granted or not: the app works either way, notifications are simply skipped */ }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    LaunchedEffect(state.message) {
        state.message?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.dismissMessage()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(state.podcastTitle ?: "Podcast Fetcher") },
                actions = { TextButton(onClick = onOpenSettings) { Text("Settings") } },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                StatusCard(state = state, onCheckNow = viewModel::checkNow, onOpenSettings = onOpenSettings)
            }

            if (state.hasFeed && !state.firstRunDone && state.pendingFirstRunCount > 0) {
                item {
                    FirstRunCard(
                        count = state.pendingFirstRunCount,
                        onChoose = viewModel::applyFirstRun,
                    )
                }
            }

            item {
                Text("Episodes", style = MaterialTheme.typography.titleMedium)
            }

            if (state.episodes.isEmpty()) {
                item {
                    Text(
                        if (state.hasFeed) "No episodes yet. Tap Check now or wait for the next scheduled check."
                        else "No feed configured yet.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }

            items(state.episodes, key = { it.guid }) { episode ->
                EpisodeCard(
                    episode = episode,
                    onDownload = { viewModel.download(episode.guid) },
                    onRetry = { viewModel.download(episode.guid) },
                    onDeleteFile = { viewModel.deleteFile(episode.guid) },
                )
            }
        }
    }
}

@Composable
private fun StatusCard(state: MainUiState, onCheckNow: () -> Unit, onOpenSettings: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                state.podcastTitle ?: if (state.hasFeed) "Podcast (title not loaded yet)" else "No podcast set",
                style = MaterialTheme.typography.titleLarge,
            )
            Text("Last check: ${formatDate(state.lastCheckMillis)}", style = MaterialTheme.typography.bodyMedium)
            Text(
                "Next check: ${state.nextCheckMillis?.let { formatDate(it) } ?: "not scheduled"}",
                style = MaterialTheme.typography.bodyMedium,
            )
            state.lastError?.let {
                Text("Last error: $it", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onCheckNow, enabled = state.hasFeed) { Text("Check now") }
                OutlinedButton(onClick = onOpenSettings) { Text("Settings") }
            }
        }
    }
}

@Composable
private fun FirstRunCard(count: Int, onChoose: (FirstRunChoice, Int) -> Unit) {
    var latestCount by remember { mutableIntStateOf(5) }
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Choose what to download", style = MaterialTheme.typography.titleMedium)
            Text(
                "The first check found $count episodes already in the feed. Nothing downloads until you choose.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Button(
                onClick = { onChoose(FirstRunChoice.FUTURE_ONLY, 0) },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Download only future episodes (default)") }

            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { latestCount = (latestCount - 1).coerceAtLeast(ApplyFirstRunChoice.MIN_LATEST) }) {
                    Text("-")
                }
                Text(
                    "$latestCount",
                    modifier = Modifier.padding(horizontal = 16.dp),
                    style = MaterialTheme.typography.titleMedium,
                )
                OutlinedButton(onClick = { latestCount = (latestCount + 1).coerceAtMost(ApplyFirstRunChoice.MAX_LATEST) }) {
                    Text("+")
                }
            }
            Button(
                onClick = { onChoose(FirstRunChoice.LATEST_N, latestCount) },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Download the latest $latestCount episodes") }
            OutlinedButton(
                onClick = { onChoose(FirstRunChoice.ALL, 0) },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Download everything") }
        }
    }
}

@Composable
private fun EpisodeCard(
    episode: Episode,
    onDownload: () -> Unit,
    onRetry: () -> Unit,
    onDeleteFile: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                episode.title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(formatDate(episode.pubDateMillis), style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                AssistChip(onClick = {}, label = { Text(statusLabel(episode)) })
                episode.fileName?.let {
                    Spacer(Modifier.width(8.dp))
                    Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            episode.errorMessage?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            when {
                episode.status == EpisodeStatus.FAILED -> TextButton(onClick = onRetry) { Text("Retry") }
                episode.status == EpisodeStatus.DISCOVERED && !episode.pendingFirstRun ->
                    TextButton(onClick = onDownload) { Text("Download") }
                episode.status == EpisodeStatus.DOWNLOADED -> TextButton(onClick = onDeleteFile) { Text("Delete file") }
            }
        }
    }
}

private fun statusLabel(episode: Episode): String = when {
    episode.pendingFirstRun -> "AWAITING CHOICE"
    else -> episode.status.name
}

internal fun formatDate(millis: Long?): String =
    millis?.let { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it)) }
        ?: "never"

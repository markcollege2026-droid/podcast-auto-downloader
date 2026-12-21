package com.example.podcastfetcher.ui.subscriptions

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
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.podcastfetcher.data.db.PodcastEntity
import com.example.podcastfetcher.ui.common.Artwork
import com.example.podcastfetcher.ui.common.Formatters
import com.example.podcastfetcher.ui.common.MessageState
import androidx.compose.ui.res.painterResource
import com.example.podcastfetcher.R

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SubscriptionsScreen(
    viewModel: SubscriptionsViewModel,
    onBack: () -> Unit,
    onOpenSearch: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var unsubscribeCandidate by remember { mutableStateOf<PodcastEntity?>(null) }

    LaunchedEffect(state.message) {
        state.message?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.consumeMessage()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Subscriptions") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = "Back")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        if (state.items.isEmpty()) {
            MessageState(
                icon = painterResource(R.drawable.ic_podcasts),
                title = "No subscriptions",
                body = "Search for a podcast and subscribe; the RSS feed is discovered for you.",
                actionLabel = "Search podcasts",
                onAction = onOpenSearch,
                modifier = Modifier.fillMaxSize().padding(padding),
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
            ) {
                items(state.items, key = { it.podcast.id }) { item ->
                    val podcast = item.podcast
                    Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Column(Modifier.padding(12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Artwork(url = podcast.artworkUrl, contentDescription = podcast.title, size = 56.dp)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = podcast.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    podcast.author?.let {
                                        Text(
                                            text = it,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Text(
                                        text = "Subscribed ${Formatters.date(podcast.subscribedAt)} · checked ${Formatters.dateTime(podcast.lastCheckedAt)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        text = "${item.inboxCount} in Inbox · ${item.downloadedCount} downloaded",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    podcast.lastError?.let { error ->
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            text = "Last error: $error",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.error,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                if (item.isChecking) {
                                    androidx.compose.material3.CircularProgressIndicator(
                                        Modifier.size(20.dp),
                                        strokeWidth = 2.dp,
                                    )
                                } else {
                                    IconButton(onClick = { viewModel.checkPodcastNow(podcast.id) }) {
                                        Icon(painterResource(R.drawable.ic_refresh), contentDescription = "Check this podcast now")
                                    }
                                }
                                IconButton(onClick = { unsubscribeCandidate = podcast }) {
                                    Icon(painterResource(R.drawable.ic_unsubscribe), contentDescription = "Unsubscribe")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    unsubscribeCandidate?.let { podcast ->
        AlertDialog(
            onDismissRequest = { unsubscribeCandidate = null },
            title = { Text("Unsubscribe from ${podcast.title}?") },
            text = { Text("Its episodes and downloaded files are removed from this device.") },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.unsubscribe(podcast.id)
                    unsubscribeCandidate = null
                }) { Text("Unsubscribe") }
            },
            dismissButton = {
                TextButton(onClick = { unsubscribeCandidate = null }) { Text("Cancel") }
            },
        )
    }
}

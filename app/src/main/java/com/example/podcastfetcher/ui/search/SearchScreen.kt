package com.example.podcastfetcher.ui.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.podcastfetcher.data.model.PodcastSearchResult
import com.example.podcastfetcher.ui.common.Artwork
import com.example.podcastfetcher.ui.common.MessageState
import androidx.compose.ui.res.painterResource
import com.example.podcastfetcher.R

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(
    viewModel: SearchViewModel,
    onBack: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var selected by remember { mutableStateOf<PodcastSearchResult?>(null) }
    var showManualDialog by remember { mutableStateOf(false) }

    LaunchedEffect(state.message, selected) {
        val msg = state.message ?: return@LaunchedEffect
        // The detail sheet covers the snackbar area. While it is open the sheet renders the
        // message itself, so showing (and consuming) it here would clear the only copy the
        // user could have read.
        if (selected != null) return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.consumeMessage()
    }

    // A finished subscription closes its sheet: leaving it open hid the confirmation behind the
    // modal sheet and made a successful subscribe look like nothing happened.
    LaunchedEffect(state.subscribedFeedUrl) {
        if (state.subscribedFeedUrl != null) {
            selected = null
            viewModel.consumeSubscribedSignal()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Find a podcast") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = "Back")
                    }
                },
                actions = {
                    TextButton(onClick = { showManualDialog = true }) {
                        Text("RSS URL")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            OutlinedTextField(
                value = state.query,
                onValueChange = viewModel::onQueryChanged,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                label = { Text("Podcast name") },
                singleLine = true,
                leadingIcon = { Icon(painterResource(R.drawable.ic_search), contentDescription = null) },
                trailingIcon = {
                    if (state.query.isNotEmpty()) {
                        IconButton(onClick = { viewModel.onQueryChanged("") }) {
                            Icon(painterResource(R.drawable.ic_clear), contentDescription = "Clear")
                        }
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            )
            if (state.isLoading) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }

            when {
                state.error != null -> {
                    MessageState(
                        icon = painterResource(R.drawable.ic_search_off),
                        title = "Search failed",
                        body = state.error,
                        actionLabel = "Retry",
                        onAction = viewModel::retry,
                        modifier = Modifier.weight(1f),
                    )
                }
                state.results.isNotEmpty() -> {
                    LazyColumn(Modifier.fillMaxSize()) {
                        items(state.results, key = { it.feedUrl + it.title }) { result ->
                            val alreadySubscribed = result.feedUrl in state.subscribedFeedUrls
                            ListItem(
                                headlineContent = {
                                    Text(
                                        text = result.title,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        fontWeight = FontWeight.Medium,
                                    )
                                },
                                supportingContent = {
                                    Text(
                                        text = result.author ?: "Unknown author",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                leadingContent = {
                                    Artwork(url = result.artworkUrl, contentDescription = result.title, size = 56.dp)
                                },
                                trailingContent = if (alreadySubscribed) {
                                    { Text("Subscribed", style = MaterialTheme.typography.labelSmall) }
                                } else {
                                    null
                                },
                                modifier = Modifier.clickable { selected = result },
                            )
                        }
                    }
                }
                state.hasSearched && !state.isLoading && state.query.isNotBlank() -> {
                    MessageState(
                        icon = painterResource(R.drawable.ic_search_off),
                        title = "No podcasts found",
                        body = "Searched Apple's directory and fyyd. Try a different spelling or a shorter query. Only shows results that have an RSS feed.",
                        modifier = Modifier.weight(1f),
                    )
                }
                else -> {
                    MessageState(
                        icon = painterResource(R.drawable.ic_search),
                        title = "Search by name",
                        body = "Type a podcast name. The app searches Apple's directory and the open fyyd directory, then stores the feed URL for you.",
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }

    selected?.let { result ->
        PodcastDetailSheet(
            result = result,
            isSubscribing = state.subscribingFeedUrl == result.feedUrl,
            alreadySubscribed = result.feedUrl in state.subscribedFeedUrls,
            message = state.message,
            onSubscribe = { viewModel.subscribe(result) },
            onDismiss = { selected = null },
        )
    }

    if (showManualDialog) {
        ManualRssDialog(
            isBusy = state.subscribingFeedUrl != null,
            onConfirm = { url ->
                showManualDialog = false
                viewModel.subscribeManualUrl(url)
            },
            onDismiss = { showManualDialog = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PodcastDetailSheet(
    result: PodcastSearchResult,
    isSubscribing: Boolean,
    alreadySubscribed: Boolean,
    message: String?,
    onSubscribe: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Artwork(url = result.artworkUrl, contentDescription = result.title, size = 140.dp)
            Spacer(Modifier.height(16.dp))
            Text(
                text = result.title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
            result.author?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_link), contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = result.feedUrl,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(20.dp))
            if (alreadySubscribed) {
                Text("You are already subscribed.", style = MaterialTheme.typography.bodyMedium)
            } else {
                androidx.compose.material3.Button(
                    onClick = onSubscribe,
                    enabled = !isSubscribing,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (isSubscribing) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(if (isSubscribing) "Subscribing…" else "Subscribe")
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Existing episodes are marked as old and will not appear in your Inbox. " +
                        "Only episodes published after you subscribe are reported.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (message != null) {
                Spacer(Modifier.height(12.dp))
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun ManualRssDialog(
    isBusy: Boolean,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var url by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Enter RSS URL manually") },
        text = {
            Column {
                Text("The feed is fetched and parsed before subscribing. http:// and https:// only.")
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("Feed URL") },
                    singleLine = true,
                    enabled = !isBusy,
                    placeholder = { Text("https://example.com/feed.xml") },
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(url) },
                enabled = !isBusy && url.isNotBlank(),
            ) { Text(if (isBusy) "Checking…" else "Subscribe") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

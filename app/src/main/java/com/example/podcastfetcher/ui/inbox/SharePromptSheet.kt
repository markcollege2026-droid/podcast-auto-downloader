package com.example.podcastfetcher.ui.inbox

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.podcastfetcher.data.db.EpisodeWithPodcastEntity

/**
 * "Did the episode send successfully?" sheet.
 *
 * Android tells us which app the user shared to, but not whether a Quick Share or Bluetooth
 * transfer finished. The target app reads our file while transferring, so deleting right away
 * could corrupt the transfer. Hence we ask, and only delete on an explicit "Yes".
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SharePromptSheet(
    episode: EpisodeWithPodcastEntity,
    onYesDelete: () -> Unit,
    onNoKeep: () -> Unit,
    onAskLater: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onAskLater,
        sheetState = sheetState,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Text("Did the episode send successfully?", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(8.dp))
            Text(
                text = episode.episode.title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            episode.podcast?.title?.let { podcastTitle ->
                Text(
                    text = podcastTitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            episode.episode.sharedTarget?.let { target ->
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Shared to: $target",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(16.dp))
            Text(
                text = "Android cannot tell whether Quick Share or Bluetooth finished the transfer. " +
                    "If it did, the local file can be deleted to free up space.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(20.dp))
            Button(onClick = onYesDelete, modifier = Modifier.fillMaxWidth()) {
                Text("Yes, delete the file")
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = onNoKeep, modifier = Modifier.fillMaxWidth()) {
                Text("No, keep it")
            }
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onAskLater, modifier = Modifier.fillMaxWidth()) {
                Text("Ask me later")
            }
        }
    }
}

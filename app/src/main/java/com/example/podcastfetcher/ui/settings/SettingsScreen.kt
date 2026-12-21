package com.example.podcastfetcher.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.podcastfetcher.data.repo.AppSettings
import com.example.podcastfetcher.ui.common.Formatters
import com.example.podcastfetcher.ui.common.SectionHeader
import androidx.compose.ui.res.painterResource
import com.example.podcastfetcher.R

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onBack: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val settings = state.settings
    var showIntervalDialog by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        ) {
            SectionHeader("Background checks")
            Card(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Column(Modifier.padding(4.dp)) {
                    SettingRow(
                        title = "Check interval",
                        subtitle = "How often feeds are checked for new episodes: ${Formatters.intervalLabel(settings.checkIntervalMinutes)}",
                        onClick = { showIntervalDialog = true },
                        trailing = { Text("Change", color = MaterialTheme.colorScheme.primary) },
                    )
                    HorizontalDivider()
                    SettingSwitch(
                        title = "Wi-Fi only",
                        subtitle = "Only check feeds while connected to Wi-Fi (uses unmetered network constraint).",
                        checked = settings.wifiOnly,
                        onCheckedChange = viewModel::setWifiOnly,
                    )
                }
            }

            SectionHeader("Downloads")
            Card(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Column(Modifier.padding(4.dp)) {
                    SettingSwitch(
                        title = "Only while charging",
                        subtitle = "Queue automatic downloads until the device is charging.",
                        checked = settings.onlyWhileCharging,
                        onCheckedChange = viewModel::setOnlyWhileCharging,
                    )
                    HorizontalDivider()
                    SettingSwitch(
                        title = "Auto-download new episodes",
                        subtitle = "When a new episode is found, download it automatically. You are still notified.",
                        checked = settings.autoDownload,
                        onCheckedChange = viewModel::setAutoDownload,
                    )
                }
            }

            SectionHeader("Sharing")
            Card(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Column(Modifier.padding(4.dp)) {
                    SettingSwitch(
                        title = "Delete automatically after sharing (no confirmation)",
                        subtitle = "Deletes the local file 2 minutes after you pick a share target, and only after " +
                            "you have returned to the app at least once. Trade-off: Android cannot tell whether " +
                            "a Quick Share or Bluetooth transfer actually finished, so a slow transfer may still " +
                            "be cut off. Leave this off to be asked each time.",
                        checked = settings.autoDeleteAfterShare,
                        onCheckedChange = viewModel::setAutoDeleteAfterShare,
                    )
                }
            }

            SectionHeader("Storage")
            Card(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        text = "Downloaded files: ${Formatters.bytes(state.storageBytes)}",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Stored in the app's external files directory (no storage permission needed).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Notifications ${if (state.canPostNotifications) "allowed" else "blocked"}",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (state.canPostNotifications) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    )
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (showIntervalDialog) {
        AlertDialog(
            onDismissRequest = { showIntervalDialog = false },
            title = { Text("Check interval") },
            text = {
                Column {
                    AppSettings.INTERVAL_OPTIONS.forEach { option ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .selectable(
                                    selected = settings.checkIntervalMinutes == option,
                                    onClick = {
                                        viewModel.setCheckInterval(option)
                                        showIntervalDialog = false
                                    },
                                )
                                .padding(vertical = 4.dp),
                        ) {
                            RadioButton(
                                selected = settings.checkIntervalMinutes == option,
                                onClick = {
                                    viewModel.setCheckInterval(option)
                                    showIntervalDialog = false
                                },
                            )
                            Text(Formatters.intervalLabel(option))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showIntervalDialog = false }) { Text("Close") }
            },
        )
    }
}

@Composable
private fun SettingSwitch(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(8.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SettingRow(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    trailing: @Composable () -> Unit = {},
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = false, onClick = onClick)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(8.dp))
        trailing()
    }
}

package com.example.podcastfetcher.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.podcastfetcher.domain.model.CheckInterval

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(viewModel: SettingsViewModel, onBack: () -> Unit) {
    val form by viewModel.form.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = { TextButton(onClick = onBack) { Text("Back") } },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                value = form.url,
                onValueChange = viewModel::onUrlChange,
                label = { Text("Podcast RSS feed URL") },
                placeholder = { Text("https://example.com/feed.xml") },
                supportingText = { Text(form.urlError ?: "Only one feed is supported (https recommended)") },
                isError = form.urlError != null,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth(),
            )

            Text("Check interval", style = MaterialTheme.typography.titleMedium)
            CheckInterval.entries.forEach { option ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectable(
                            selected = form.intervalMinutes == option.minutes,
                            onClick = { viewModel.onIntervalChange(option.minutes) },
                            role = Role.RadioButton,
                        )
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = form.intervalMinutes == option.minutes, onClick = null)
                    Spacer(Modifier.width(8.dp))
                    Text(option.label)
                }
            }

            SettingSwitch(
                title = "Wi-Fi only",
                description = "Only download and check on unmetered networks",
                checked = form.wifiOnly,
                onCheckedChange = viewModel::onWifiOnlyChange,
            )
            SettingSwitch(
                title = "Only while charging",
                description = "Pause background work unless the device is charging",
                checked = form.chargingOnly,
                onCheckedChange = viewModel::onChargingOnlyChange,
            )

            Button(
                onClick = viewModel::save,
                enabled = form.loaded,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Save")
            }
            if (form.saved) {
                Text("Saved. A check has been queued.", style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun SettingSwitch(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(description, style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

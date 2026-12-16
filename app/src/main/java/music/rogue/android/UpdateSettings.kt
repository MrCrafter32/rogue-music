package music.rogue.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewmodel.compose.viewModel

@Composable
internal fun UpdateSettings(updates: Updates = viewModel()) {
    var options by remember { mutableStateOf(false) }
    Column {
        Text("Updates", style = MaterialTheme.typography.titleLarge)
        Row(Modifier.fillMaxWidth().clickable { options = true }.padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Automatic downloads", style = MaterialTheme.typography.titleMedium)
                Text(updates.mode.label, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null)
        }
        val update = updates.release
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Rogue ${updates.installed}", style = MaterialTheme.typography.titleMedium)
                val status = when {
                    updates.busy && updates.progress > 0f -> "Downloading ${(updates.progress * 100).toInt()}%"
                    updates.busy -> "Checking…"
                    update != null -> "Version ${update.version} available"
                    else -> updates.status
                }
                if (status != null) Text(status, style = MaterialTheme.typography.bodySmall)
            }
            OutlinedButton(enabled = !updates.busy, onClick = {
                if (update != null) updates.visible = true else updates.checkLatest()
            }) { Text(if (update != null) "View update" else "Check now") }
        }
    }
    if (options) MusicSheet("Automatic downloads", { options = false }) {
        DownloadMode.entries.forEach { mode ->
            SheetOption(mode.label, icon = { RadioButton(selected = updates.mode == mode, onClick = null) }) {
                updates.choose(mode)
                options = false
            }
        }
    }
}

@Composable
internal fun UpdatePrompt(updates: Updates = viewModel()) {
    val context = LocalContext.current
    LifecycleEventEffect(Lifecycle.Event.ON_START) { updates.checkLatest() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { updates.resume(context) }
    val release = updates.release ?: return
    if (!updates.visible) return
    AlertDialog(
        onDismissRequest = { updates.visible = false },
        title = { Text("Rogue ${release.version} is available") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(release.notes.ifBlank { "A new stable version of Rogue is available." },
                    Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()))
                updates.status?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (updates.busy) LinearProgressIndicator(progress = { updates.progress }, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            OutlinedButton(enabled = !updates.busy, onClick = { updates.installOrDownload(context) }) {
                Text(if (updates.ready) "Install" else "Download (${release.size / 1_000_000} MB)")
            }
        },
        dismissButton = {
            TextButton(onClick = { updates.visible = false }) { Text("Later") }
        },
    )
}

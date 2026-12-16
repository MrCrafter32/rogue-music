package music.rogue.android

import android.app.Application
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import music.rogue.core.Track
import org.json.JSONObject

private val deviceId = Regex("local-[a-f0-9]{32}")
internal fun isDeviceTrack(id: String) = deviceId.matches(id)
internal fun isPlayableId(id: String) = VIDEO_ID.matches(id) || isDeviceTrack(id)
private val Context.deviceRoot get() = File(noBackupFilesDir, "audio")
internal fun Context.deviceAudioFile(id: String) = File(deviceRoot, "$id/audio")

private fun Context.readImports(): List<Track> =
    deviceRoot.listFiles().orEmpty().filter { isDeviceTrack(it.name) }
        .sortedByDescending { it.lastModified() }.mapNotNull { dir ->
            runCatching {
                val data = JSONObject(File(dir, "info").readText())
                Track(dir.name, data.getString("title"), data.getString("artist"), null, null)
            }.getOrNull()
        }

private fun Context.importAudio(uri: Uri) {
    val id = "local-" + UUID.randomUUID().toString().replace("-", "")
    val pending = File(deviceRoot, ".$id")
    check(pending.mkdirs())
    try {
        val audio = File(pending, "audio")
        requireNotNull(contentResolver.openInputStream(uri)).use { input ->
            audio.outputStream().use { output -> input.copyTo(output) }
        }
        val metadata = MediaMetadataRetriever()
        val info = try {
            metadata.setDataSource(audio.path)
            require(metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes")
            val title = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                ?: contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                } ?: "Recording"
            val artist = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
            JSONObject().put("title", title).put("artist", artist ?: "On this phone")
        } finally {
            metadata.release()
        }
        File(pending, "info").writeText(info.toString())
        check(pending.renameTo(File(deviceRoot, id)))
    } finally {
        if (pending.exists()) pending.deleteRecursively()
    }
}

internal class DeviceLibraryModel(private val app: Application) : AndroidViewModel(app) {
    var tracks by mutableStateOf(emptyList<Track>())
        private set
    var busy by mutableStateOf(false)
        private set
    var failed by mutableStateOf(0)
        private set

    init { load(emptyList()) }

    fun load(files: List<Uri>) {
        if (busy) return
        busy = true
        failed = 0
        viewModelScope.launch {
            try {
                failed = withContext(Dispatchers.IO) {
                    files.count { uri -> runCatching { app.importAudio(uri) }.isFailure }
                }
                tracks = withContext(Dispatchers.IO) { app.readImports() }
            } finally {
                busy = false
            }
        }
    }
}

@Composable
internal fun DeviceLibrary(onPlay: (Track) -> Unit, model: DeviceLibraryModel = viewModel()) {
    var open by rememberSaveable { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        if (it.isNotEmpty()) model.load(it)
    }
    TextButton(onClick = { open = true }) { Text("On this phone") }
    if (!open) return
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text("On this phone") },
        text = {
            Column {
                Text("Music and recordings are copied into Rogue on this device. Uninstalling Rogue removes these copies.")
                if (model.failed > 0) Text("Couldn’t import ${model.failed} file(s).")
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(model.tracks, key = { it.videoId }) { track ->
                        Column(Modifier.fillMaxWidth().clickable {
                            open = false
                            onPlay(track)
                        }.padding(vertical = 10.dp)) {
                            Text(track.title, style = MaterialTheme.typography.titleMedium)
                            Text(track.artist, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !model.busy, onClick = { picker.launch(arrayOf("audio/*")) }) {
                Text(if (model.busy) "Loading…" else "Import audio")
            }
        },
        dismissButton = { TextButton(onClick = { open = false }) { Text("Close") } },
    )
}

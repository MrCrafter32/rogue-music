package music.rogue.android

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.ui.Alignment
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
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

private const val READ = Intent.FLAG_GRANT_READ_URI_PERMISSION

private val Context.audioIndex get() = getSharedPreferences("audio-index", Context.MODE_PRIVATE)

internal fun Context.deviceAudioUri(id: String): Uri {
    val location = audioIndex.getString(id, null)
    return if (location != null) Uri.parse(location) else Uri.fromFile(deviceAudioFile(id))
}

private fun Context.scanFolder(root: Uri, files: MutableMap<String, Pair<Track, Uri>>) {
    val pending = ArrayDeque<String>()
    val visited = mutableSetOf<String>()
    pending.add(DocumentsContract.getTreeDocumentId(root))
    val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
    while (pending.isNotEmpty()) {
        val parent = pending.removeFirst()
        if (!visited.add(parent)) continue
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(root, parent)
        checkNotNull(contentResolver.query(children, columns, null, null, null)).use { cursor ->
            while (cursor.moveToNext()) {
                val document = cursor.getString(0)
                val name = cursor.getString(1) ?: document.substringAfterLast('/')
                val type = cursor.getString(2).orEmpty()
                if (type == Document.MIME_TYPE_DIR) {
                    pending.add(document)
                } else if (type.startsWith("audio/")) {
                    val uri = DocumentsContract.buildDocumentUriUsingTree(root, document)
                    val key = UUID.nameUUIDFromBytes("${root.authority}:$document".toByteArray())
                    val id = "local-" + key.toString().replace("-", "")
                    files[id] = Track(id, name.substringBeforeLast('.'), parent.substringAfterLast('/').substringAfter(':'),
                        null, null) to uri
                }
            }
        }
    }
}

internal class DeviceLibraryModel(private val app: Application) : AndroidViewModel(app) {
    var tracks by mutableStateOf(emptyList<Track>())
        private set
    var folders by mutableStateOf(emptyList<Uri>())
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    init { refresh() }

    private var scanPending = false

    fun updateFolder(uri: Uri, add: Boolean) {
        try {
            if (add) app.contentResolver.takePersistableUriPermission(uri, READ)
            else app.contentResolver.releasePersistableUriPermission(uri, READ)
            refresh()
        } catch (_: SecurityException) {
            error = "Folder access failed. Choose the folder again."
        }
    }

    fun refresh() {
        if (busy) {
            scanPending = true
            return
        }
        busy = true
        error = null
        viewModelScope.launch {
            try {
                folders = app.contentResolver.persistedUriPermissions.filter {
                    it.isReadPermission && DocumentsContract.isTreeUri(it.uri)
                }.map { it.uri }
                val roots = folders
                val (songs, incomplete) = withContext(Dispatchers.IO) {
                    val files = mutableMapOf<String, Pair<Track, Uri>>()
                    var failed = false
                    for (root in roots) {
                        try {
                            app.scanFolder(root, files)
                        } catch (_: Exception) {
                            failed = true
                        }
                    }
                    val index = app.audioIndex.edit().clear()
                    files.forEach { (id, entry) -> index.putString(id, entry.second.toString()) }
                    check(index.commit())
                    (app.readImports() + files.values.map { it.first }).sortedBy { it.title.lowercase() } to failed
                }
                tracks = songs
                if (incomplete) error = "Some folders are unavailable. Check access and refresh."
            } catch (_: Exception) {
                error = "Couldn’t scan all folders. Check folder access and refresh."
            } finally {
                busy = false
                if (scanPending) {
                    scanPending = false
                    refresh()
                }
            }
        }
    }
}

@Composable
internal fun DeviceFolders(model: DeviceLibraryModel = viewModel()) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) {
        if (it != null) model.updateFolder(it, true)
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Local audio", style = MaterialTheme.typography.titleLarge)
        Text("Find songs from these folders in Library → On this phone.",
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        model.folders.forEach { root ->
            val path = DocumentsContract.getTreeDocumentId(root).removePrefix("primary:")
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(path.substringAfterLast('/'), style = MaterialTheme.typography.titleMedium)
                    if ('/' in path) Text(path, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(enabled = !model.busy, onClick = { model.updateFolder(root, false) }) {
                    Icon(Icons.Outlined.Close, "Remove folder $path")
                }
            }
        }
        model.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        TextButton(enabled = !model.busy, onClick = { picker.launch(null) }) {
            Icon(Icons.Outlined.Add, null)
            Text("Choose folder")
        }
    }
}

internal fun LazyListScope.deviceSongs(model: DeviceLibraryModel, onPlay: (Track) -> Unit) {
    val songs = model.tracks
    item {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(if (songs.size == 1) "1 track" else "${songs.size} tracks",
                Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            IconButton(enabled = !model.busy, onClick = model::refresh) {
                Icon(Icons.Outlined.Refresh, "Refresh")
            }
        }
        if (model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        model.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (songs.isEmpty() && !model.busy) {
            Text("Choose a music folder in Settings → Local audio.")
        }
    }
    items(songs, key = { it.videoId }) { track ->
        SheetOption(track.title, detail = track.artist, icon = {
            Icon(painterResource(R.drawable.symbol_play_arrow), null)
        }) { onPlay(track) }
    }
}

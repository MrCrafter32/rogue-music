package music.rogue.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import music.rogue.core.AccountCollection
import music.rogue.core.AccountException
import music.rogue.core.MusicItem
import music.rogue.core.PlaylistChange
import music.rogue.core.PlaylistTarget
import music.rogue.core.Track

@Composable
internal fun NowPlayingLibraryActions(track: Track, account: AccountModel, onRadio: () -> Unit, loadingRadio: Boolean) {
    var menu by remember(track.videoId) { mutableStateOf(false) }
    var dialog by remember(track.videoId) { mutableStateOf(false) }
    var message by remember(track.videoId) { mutableStateOf<String?>(null) }
    var saving by remember(track.videoId) { mutableStateOf(false) }
    val status by account.status.collectAsStateWithLifecycle()
    var liked by remember(track.videoId, status.connected, status.profile?.email) { mutableStateOf(false) }
    var updatedLocally by remember(track.videoId, status.connected, status.profile?.email) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(track.videoId, status.connected, status.profile?.email) {
        if (status.connected) {
            val result = try {
                account.isSongLiked(track.videoId)
            } catch (_: AccountException) {
                null
            } catch (_: IllegalStateException) {
                null
            }
            if (result != null && !updatedLocally) liked = result
        }
    }
    fun rate(shouldLike: Boolean) {
        menu = false
        saving = true
        scope.launch {
            message = libraryError {
                account.likeSong(track.videoId, shouldLike)
                updatedLocally = true
                liked = shouldLike
            }
                ?: if (shouldLike) "Added to Liked songs." else "Removed from Liked songs."
            saving = false
        }
    }
    IconButton(onClick = { rate(!liked) }, enabled = !saving) {
        Icon(if (liked) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
            contentDescription = if (liked) "Unlike song" else "Like song")
    }
    androidx.compose.foundation.layout.Box {
        IconButton(onClick = { menu = true }, enabled = !saving) {
            Icon(Icons.Outlined.MoreVert, contentDescription = "Song options")
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(
                text = { Text(if (loadingRadio) "Loading radio…" else "Start song radio") },
                enabled = !loadingRadio,
                onClick = { menu = false; onRadio() },
            )
            DropdownMenuItem(text = { Text("Add to playlist") }, onClick = { menu = false; dialog = true })
            DropdownMenuItem(text = { Text("Remove like") }, onClick = { rate(false) })
        }
    }
    if (dialog) AddToPlaylist(track, account) { dialog = false }
    message?.let { notice ->
        AlertDialog(
            onDismissRequest = { message = null },
            text = { Text(notice) },
            confirmButton = { TextButton(onClick = { message = null }) { Text("Done") } },
        )
    }
}

@Composable
internal fun PlaylistSwipe(
    track: Track, account: AccountModel, modifier: Modifier = Modifier, content: @Composable () -> Unit,
) {
    var showPicker by remember(track.videoId) { mutableStateOf(false) }
    val swipe = rememberSwipeToDismissBoxState(
        confirmValueChange = { target ->
            if (target == SwipeToDismissBoxValue.StartToEnd) showPicker = true
            false
        },
        positionalThreshold = { width -> width * .28f },
    )
    SwipeToDismissBox(
        state = swipe,
        modifier = modifier.semantics {
            customActions = listOf(CustomAccessibilityAction("Add to playlist") { showPicker = true; true })
        },
        enableDismissFromEndToStart = false,
        backgroundContent = {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterStart) {
                Icon(Icons.Outlined.Add, "Add to playlist", Modifier.graphicsLayer {
                    alpha = if (swipe.dismissDirection == SwipeToDismissBoxValue.StartToEnd) 1f else 0f
                })
            }
        },
    ) { content() }
    if (showPicker) AddToPlaylist(track, account) { showPicker = false }
}

@Composable
private fun AddToPlaylist(track: Track, account: AccountModel, close: () -> Unit) {
    var targets by remember { mutableStateOf<List<PlaylistTarget>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(track.videoId) {
        error = libraryError { targets = account.playlistTargets(track.videoId) }
    }
    AlertDialog(
        onDismissRequest = { if (!saving) close() },
        title = { Text("Add to playlist") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                when {
                    targets == null && error == null -> CircularProgressIndicator()
                    targets?.isEmpty() == true -> Text("YouTube Music returned no editable playlists.")
                    else -> LazyColumn(Modifier.heightIn(max = 320.dp)) {
                        items(targets.orEmpty(), key = { it.id }) { target ->
                            TextButton(modifier = Modifier.fillMaxWidth(), enabled = !saving && !target.containsTrack,
                                onClick = {
                                    saving = true
                                    scope.launch {
                                        error = libraryError {
                                            account.editPlaylist(target.id, PlaylistChange.Add(track.videoId))
                                        }
                                        saving = false
                                        if (error == null) close()
                                    }
                                },
                            ) { Text(if (target.containsTrack) "${target.title} · Added" else target.title) }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close, enabled = !saving) { Text("Close") } },
    )
}

@Composable
internal fun EditPlaylistDialog(
    model: AccountModel,
    playlist: AccountCollection,
    removing: MusicItem.Song?,
    close: () -> Unit,
) {
    var name by remember(playlist.id) { mutableStateOf(playlist.title) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = { if (!saving) close() },
        title = { Text(if (removing == null) "Rename playlist" else "Remove song?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (removing == null) {
                    OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Playlist name") },
                        enabled = !saving)
                } else {
                    Text(removing.track.title)
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = !saving && (removing != null || name.isNotBlank()), onClick = {
                val change = if (removing != null) {
                    PlaylistChange.Remove(removing.track.videoId, removing.playlistEntryId ?: return@TextButton)
                } else PlaylistChange.Rename(name)
                saving = true
                scope.launch {
                    error = libraryError { model.editPlaylist(playlist.id, change) }
                    saving = false
                    if (error == null) close()
                }
            }) { Text(if (removing == null) "Save" else "Remove") }
        },
        dismissButton = { TextButton(onClick = close, enabled = !saving) { Text("Cancel") } },
    )
}

private suspend fun libraryError(action: suspend () -> Unit): String? = try {
    action()
    null
} catch (error: CancellationException) {
    throw error
} catch (error: IllegalStateException) {
    error.message ?: "Couldn't update your library."
} catch (error: AccountException) {
    when (error) {
        is AccountException.Connection -> "Couldn't reach YouTube Music. Try again."
        is AccountException.Unauthorized -> "YouTube Music denied access. Check your sign-in and playlist permissions."
        is AccountException.Response -> "YouTube Music couldn't complete this request."
    }
}

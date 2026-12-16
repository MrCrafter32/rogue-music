package music.rogue.android

import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListPrefetchStrategy
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Switch
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Person
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.request.SuccessResult
import coil.size.Scale
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import music.rogue.core.AccountCollection
import music.rogue.core.MusicItem
import music.rogue.core.MusicSection
import music.rogue.core.Track

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AccountHome(
    model: AccountModel,
    listState: LazyListState,
    onConnect: () -> Unit,
    onPlay: (Track) -> Unit,
    onOpen: (AccountCollection) -> Unit,
    modifier: Modifier = Modifier,
) {
    val status by model.status.collectAsStateWithLifecycle()
    val home by model.home.collectAsStateWithLifecycle()
    val shelves = remember(status.connected) { mutableStateMapOf<Int, LazyListState>() }
    // Reserve two gaps and show about 60% of the third card on a phone.
    val cardWidth = ((LocalConfiguration.current.screenWidthDp.dp - 68.dp) / 2.6f)
        .coerceIn(80.dp, 220.dp)
    val artwork = rememberHomeArtwork(home.sections, listState, shelves, cardWidth)
    LaunchedEffect(status.connected, home.next, home.error) {
        if (status.connected && home.next != null && home.error == null) {
            snapshotFlow {
                val layout = listState.layoutInfo
                val last = layout.visibleItemsInfo.lastOrNull()?.index ?: -1
                layout.totalItemsCount > 1 && last >= layout.totalItemsCount - 3
            }.first { it }
            model.loadHome(more = true)
        }
    }
    AccountList(modifier, listState) {
        item(key = "home-heading") { AccountHeading("Home") }
        if (!status.connected) {
            item { ConnectAccount(status, "Sign in to see your YouTube Music recommendations.", onConnect) }
        } else {
            itemsIndexed(home.sections, key = { index, _ -> index },
                contentType = { _, _ -> "home-shelf" }) { index, section ->
                // Prepare the card slots as a shelf approaches; cover requests wait for the viewport.
                val prefetch = remember { LazyListPrefetchStrategy(nestedPrefetchItemCount = 3) }
                val shelfState = rememberLazyListState(prefetchStrategy = prefetch)
                DisposableEffect(shelves, index, shelfState) {
                    shelves[index] = shelfState
                    onDispose { shelves.remove(index) }
                }
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (section.title.isNotBlank()) {
                        Text(section.title, style = MaterialTheme.typography.titleLarge)
                    }
                    LazyRow(state = shelfState, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(section.items, contentType = { "home-card" }) { item ->
                            HomeCard(item, artwork, cardWidth) { openItem(item, onPlay, onOpen) }
                        }
                    }
                }
            }
            listFooter(home, "YouTube Music hasn't returned any recommendations.", showMore = false, load = model::loadHome)
        }
    }
}

@Composable
private fun rememberHomeArtwork(
    sections: List<MusicSection>,
    listState: LazyListState,
    shelves: Map<Int, LazyListState>,
    cardWidth: Dp,
): Map<String, ImageBitmap> {
    val context = LocalContext.current
    val coverPixels = with(LocalDensity.current) { cardWidth.roundToPx().coerceAtMost(384) }
    val artwork = remember(shelves, coverPixels) { mutableStateMapOf<String, ImageBitmap>() }
    val failures = remember(shelves, coverPixels) { mutableSetOf<String>() }
    var visibleUrls by remember { mutableStateOf(emptyList<String>()) }

    LaunchedEffect(sections, listState, shelves) {
        snapshotFlow {
            val viewport = listState.layoutInfo
            viewport.visibleItemsInfo.flatMap { row ->
                val index = row.key as? Int ?: return@flatMap emptyList()
                if (row.offset >= viewport.viewportEndOffset ||
                    row.offset + row.size <= viewport.viewportStartOffset
                ) return@flatMap emptyList()
                val items = sections.getOrNull(index)?.items.orEmpty()
                val shelf = shelves[index]?.layoutInfo ?: return@flatMap emptyList()
                shelf.visibleItemsInfo.mapNotNull { card ->
                    if (card.offset < shelf.viewportEndOffset &&
                        card.offset + card.size > shelf.viewportStartOffset
                    ) items.getOrNull(card.index)?.artwork() else null
                }
            }.distinct()
        }.collect { urls ->
            failures.retainAll(urls.toSet())
            visibleUrls = urls
        }
    }
    LaunchedEffect(context, coverPixels, artwork) {
        val loaded = ArrayDeque<String>()
        while (true) {
            val url = snapshotFlow {
                visibleUrls.firstOrNull { it !in artwork && it !in failures }
            }.filterNotNull().first()
            val request = ImageRequest.Builder(context)
                .data(url)
                .size(coverPixels)
                .scale(Scale.FILL)
                .build()
            val result = context.imageLoader.execute(request) as? SuccessResult
            val bitmap = (result?.drawable as? BitmapDrawable)?.bitmap
            if (bitmap == null) {
                if (url in visibleUrls) failures.add(url)
            } else {
                withFrameNanos { }
                if (loaded.size >= 48) {
                    loaded.firstOrNull { it !in visibleUrls }?.let { oldest ->
                        loaded.remove(oldest)
                        artwork.remove(oldest)
                    }
                }
                artwork[url] = bitmap.asImageBitmap()
                loaded.addLast(url)
            }
            if (listState.isScrollInProgress) delay(48)
        }
    }
    return artwork
}

private val globalChart = AccountCollection(GLOBAL_CHART_ID, "Top 100 Music Videos Global", "YouTube Charts", null)

private fun globalChartPreview(charts: MusicList): MusicSection? {
    val tracks = charts.sections.asSequence().flatMap { it.items.asSequence() }
        .filterIsInstance<MusicItem.Song>().take(12).toList()
    return if (tracks.isEmpty()) null else MusicSection("Trending globally", tracks)
}

internal fun LazyListScope.searchDiscoveryShelves(
    explore: MusicList,
    charts: MusicList,
    onPlay: (Track) -> Unit,
    onOpen: (AccountCollection) -> Unit,
    retry: () -> Unit,
) {
    val navigation = explore.sections.flatMap { it.items }.filterIsInstance<MusicItem.Collection>()
        .associateBy { it.collection.id }
    val moods = explore.sections.firstOrNull { section ->
        section.items.any {
            it is MusicItem.Collection && it.collection.id.startsWith("FEmusic_moods_and_genres_category:")
        }
    }
    val shelves = listOf(
        Triple("Moods & genres", moods, navigation["FEmusic_moods_and_genres"]?.collection),
        Triple("Trending globally", globalChartPreview(charts), globalChart),
        Triple("New releases", explore.sections.firstOrNull { it.title == "New albums & singles" },
            navigation["FEmusic_new_releases"]?.collection),
    )
    for ((title, shelf, destination) in shelves) {
        if (shelf == null && destination == null) continue
        item(key = "discovery:$title") {
            Column(Modifier.padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    if (destination != null) {
                        TextButton(onClick = { onOpen(destination) }) { Text("See all") }
                    }
                }
                if (shelf != null) LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(shelf.items) { entry ->
                        val open = { openItem(entry, onPlay, onOpen) }
                        if (entry is MusicItem.Collection && entry.collection.id.startsWith("FEmusic_")) {
                            FilterChip(selected = false, onClick = open, label = { Text(entry.collection.title) })
                        } else {
                            Column(Modifier.width(128.dp).clickable(onClick = open),
                                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                ItemArt(entry.artwork(), Modifier.size(128.dp))
                                ItemLabel(entry)
                            }
                        }
                    }
                }
            }
        }
    }
    if (explore.error != null || charts.error != null) {
        item(key = "discovery-retry") { TextButton(onClick = retry) { Text("Retry discovery") } }
    }
}

@Composable
fun AccountLibrary(
    model: AccountModel,
    kind: LibraryKind?,
    onKindChange: (LibraryKind?) -> Unit,
    onConnect: () -> Unit,
    onPlay: (Track) -> Unit,
    onOpen: (AccountCollection) -> Unit,
    modifier: Modifier = Modifier,
) {
    val status by model.status.collectAsStateWithLifecycle()
    val device: DeviceLibraryModel = androidx.lifecycle.viewmodel.compose.viewModel()
    val page = remember(kind, model) { kind?.let { model.library(it) } }
    val list = page?.collectAsStateWithLifecycle()?.value
    LaunchedEffect(kind, status.connected) {
        if (kind == null) device.refresh()
        else if (status.connected && page?.value?.sections?.isEmpty() == true) model.loadLibrary(kind)
    }
    val tabs = rememberLazyListState(initialFirstVisibleItemIndex = if (kind == null) 1 else 0)
    AccountList(modifier, spacing = if (kind == null) 6.dp else 16.dp) {
        item { AccountHeading("Library") }
        item {
            LazyRow(state = tabs, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(LibraryKind.entries.take(2) + listOf(null) + LibraryKind.entries.drop(2)) { option ->
                    FilterChip(selected = kind == option, onClick = { onKindChange(option) },
                        label = { Text(option?.title ?: "On this phone") })
                }
            }
        }
        if (kind == null) {
            deviceSongs(device, onPlay)
        } else if (!status.connected) {
            item { ConnectAccount(status, "Sign in to see your YouTube Music library.", onConnect) }
        } else if (list != null) {
            accountRows(list, onPlay = { track, _ -> onPlay(track) }, onOpen)
            listFooter(list, "There’s nothing in this part of your YouTube Music library yet.") { more ->
                model.loadLibrary(kind, more)
            }
        }
    }
}

@Composable
private fun AudioQualitySetting() {
    val preferences = LocalContext.current.getSharedPreferences(PLAYBACK_SETTINGS, android.content.Context.MODE_PRIVATE)
    var quality by remember(preferences) { mutableStateOf(preferences.audioQuality()) }
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clickable { open = true }.padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Audio quality", style = MaterialTheme.typography.titleMedium)
            Text(quality.title, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null)
    }
    if (open) MusicSheet("Audio quality", { open = false }, "Applies to new streams") {
        AudioQuality.entries.forEach { option ->
            SheetOption(option.title, detail = option.detail, icon = {
                androidx.compose.material3.RadioButton(selected = option == quality, onClick = null)
            }) {
                preferences.edit().putString(AUDIO_QUALITY, option.name).apply()
                quality = option
                open = false
            }
        }
    }
}

@Composable
internal fun SettingsScreen(
    model: AccountModel,
    playback: PlaybackModel,
    onConnect: () -> Unit,
) {
    val status by model.status.collectAsStateWithLifecycle()
    val player by playback.state.collectAsStateWithLifecycle()
    val sources by playback.lyricsSettings.collectAsStateWithLifecycle()
    var showSources by remember { mutableStateOf(false) }
    var retry by remember { mutableStateOf(0) }
    LaunchedEffect(status.connected, retry) { model.loadProfile() }
    val profile = status.profile
    var confirm by remember(status.connected) { mutableStateOf(false) }
    AccountList(Modifier.widthIn(max = 600.dp)) {
        item { AccountHeading("Settings") }
        item {
            Row(
                Modifier.fillMaxWidth().background(
                    MaterialTheme.colorScheme.onSurface.copy(alpha = .08f), RoundedCornerShape(20.dp)
                ).padding(20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Box(Modifier.size(64.dp).clip(CircleShape), contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Person, null, Modifier.size(44.dp))
                    profile?.photo?.let { url ->
                        AsyncImage(url, contentDescription = null, modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop)
                    }
                }
                Column(Modifier.weight(1f)) {
                    Text(profile?.name?.takeIf { it.isNotBlank() } ?: "YouTube Music",
                        style = MaterialTheme.typography.titleLarge)
                    val label = when {
                        status.connecting -> "Connecting…"
                        status.disconnecting -> "Signing out…"
                        status.connected -> profile?.email ?: "Signed in"
                        else -> "Signed out"
                    }
                    Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (status.profileFailed) {
                        TextButton(onClick = { retry++ }) { Text("Retry profile") }
                    }
                }
            }
        }
        item {
            Column {
                Text("Playback", style = MaterialTheme.typography.titleLarge)
                AudioQualitySetting()
                Row(Modifier.fillMaxWidth().toggleable(
                    value = player.autoplay, enabled = player.ready, role = Role.Switch,
                    onValueChange = playback::setAutoplay,
                ).padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Autoplay", style = MaterialTheme.typography.titleMedium)
                        Text("Play similar songs when the queue ends", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = player.autoplay, enabled = player.ready, onCheckedChange = null)
                }
                Row(Modifier.fillMaxWidth().clickable { showSources = true }.padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Lyrics sources", style = MaterialTheme.typography.titleMedium)
                        Text("${sources.enabled.size} enabled", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null)
                }
            }
        }
        item { DeviceFolders() }
        item { UpdateSettings() }
        if (status.connected) {
            item { TextButton(onClick = { confirm = true }) { Text("Sign out") } }
        } else {
            item { ConnectAccount(status, "Sign in to see your library and recommendations.", onConnect) }
        }
    }
    if (showSources) LyricsSourcesDialog(sources, playback) { showSources = false }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Sign out of Rogue?") },
            text = { Text("Sign in again to access your YouTube Music library and recommendations on this device.") },
            confirmButton = {
                TextButton(onClick = { confirm = false; model.disconnect() }) { Text("Sign out") }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
        )
    }
}

@Composable
fun AccountCollectionScreen(
    model: AccountModel,
    onBack: () -> Unit,
    onPlay: (List<Track>, Int) -> Unit,
    onOpen: (AccountCollection) -> Unit,
    ready: Boolean,
    onEnqueue: (Track, Boolean) -> Unit,
    listState: LazyListState,
    onRadio: (Track) -> Unit,
    loadingRadio: Boolean,
    modifier: Modifier = Modifier,
) {
    val collection by model.collection.collectAsStateWithLifecycle()
    val detail by model.detail.collectAsStateWithLifecycle()
    val cover = detail.artworkUrl ?: collection?.artworkUrl
    val isArtist = collection?.id?.startsWith("UC") == true
    val albumName = collection?.takeIf { it.id.startsWith("MPRE") || it.id.startsWith("VLOLAK5uy_") }?.title
    var renaming by remember(collection?.id) { mutableStateOf(false) }
    var removing by remember(collection?.id) { mutableStateOf<MusicItem.Song?>(null) }
    val entries = remember(detail.sections) { detail.sections.flatMap { it.items } }
    val tracks = remember(entries, cover, albumName) {
        entries.filterIsInstance<MusicItem.Song>().map { collectionTrack(it.track, cover, albumName) }
    }
    val thumbnails = if (albumName == null) rememberPlaylistArtwork(entries, listState) else emptyMap()
    LaunchedEffect(listState, detail.next, detail.error, detail.loading) {
        if (detail.next != null && detail.error == null && !detail.loading) {
            snapshotFlow {
                val layout = listState.layoutInfo
                val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: return@snapshotFlow false
                val prefetchRows = maxOf(16, layout.visibleItemsInfo.size * 2)
                lastVisible >= layout.totalItemsCount - prefetchRows
            }.first { it }
            model.loadCollection(more = true)
        }
    }
    AccountList(modifier, listState, spacing = 4.dp) {
        item(key = "collection-header") {
            Column(Modifier.padding(bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Go back")
                    }
                    AccountHeading(collection?.title.orEmpty(), Modifier.weight(1f))
                    if (detail.editable) {
                        TextButton(onClick = { renaming = true }) { Text("Rename") }
                    }
                }
                if (cover != null) {
                    val artworkModifier = Modifier.align(Alignment.CenterHorizontally).size(200.dp)
                    ItemArt(cover, if (isArtist) artworkModifier.clip(CircleShape) else artworkModifier,
                        contentDescription = if (isArtist) "Artist photo" else "Collection cover")
                }
                detail.reportedTrackCount?.let { total ->
                    val count = if (tracks.size.toUInt() == total) "$total tracks" else "${tracks.size} of $total tracks"
                    Text(count, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
                if (isArtist && tracks.isNotEmpty()) {
                    Button(onClick = { onRadio(tracks.first()) }, enabled = ready && !loadingRadio,
                        modifier = Modifier.align(Alignment.CenterHorizontally)) {
                        Text(if (loadingRadio) "Loading radio…" else "Start artist radio")
                    }
                }
            }
        }
        accountRows(detail, onPlay = { track, _ ->
            val index = tracks.indexOfFirst { it.videoId == track.videoId }
            if (index >= 0) onPlay(tracks, index)
        }, onOpen = onOpen) { song, queueIndex ->
            val track = collectionTrack(song.track, cover, albumName)
            PlaylistSwipe(track, model) {
                CollectionTrackRow(
                    track, number = queueIndex + 1, showArtwork = albumName == null, ready = ready,
                    artwork = thumbnails,
                    onPlay = {
                        if (tracks.getOrNull(queueIndex)?.videoId == track.videoId) onPlay(tracks, queueIndex)
                    },
                    onEnqueue = { next -> onEnqueue(track, next) },
                    onRemove = if (detail.editable && song.playlistEntryId != null) ({ removing = song }) else null,
                )
            }
        }
        listFooter(detail, "YouTube Music returned no items for this collection.", showMore = false, load = model::loadCollection)
    }
    val playlist = collection
    if (playlist != null && (renaming || removing != null)) {
        EditPlaylistDialog(model, playlist, removing) {
            renaming = false
            removing = null
        }
    }
}

private fun collectionTrack(track: Track, cover: String?, albumName: String?): Track {
    val withArtwork = track.withFallbackArtwork(cover)
    return if (withArtwork.album == null && albumName != null) withArtwork.copy(album = albumName) else withArtwork
}

@Composable
private fun CollectionTrackRow(
    track: Track,
    number: Int,
    showArtwork: Boolean,
    ready: Boolean,
    artwork: Map<String, ImageBitmap>,
    onPlay: () -> Unit,
    onEnqueue: (Boolean) -> Unit,
    onRemove: (() -> Unit)?,
) {
    Row(
        Modifier.fillMaxWidth()
            .clickable(enabled = ready, onClickLabel = "Play ${track.title}", onClick = onPlay)
            .padding(start = 4.dp, top = 4.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(number.toString(), Modifier.width(30.dp), style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (showArtwork) PlaylistRowArt(track.videoId, artwork)
        Column(Modifier.weight(1f)) {
            Text(track.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (track.artist.isNotBlank()) {
                Text(track.artist, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        TrackOptionsMenu(track.title, ready, { onEnqueue(true) }, { onEnqueue(false) }, onRemove)
    }
}

@Composable
private fun PlaylistRowArt(videoId: String, artwork: Map<String, ImageBitmap>) {
    val bitmap by remember(videoId, artwork) { derivedStateOf { artwork[videoId] } }
    val frame = Modifier.size(42.dp).clip(RoundedCornerShape(12.dp))
    val cover = bitmap
    if (cover == null) {
        Box(frame.background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
            WaveMark(Modifier.size(18.dp))
        }
    } else {
        Image(cover, contentDescription = null, modifier = frame, contentScale = ContentScale.Crop)
    }
}

@Composable
private fun rememberPlaylistArtwork(
    entries: List<MusicItem>, list: LazyListState,
): Map<String, ImageBitmap> {
    val context = LocalContext.current.applicationContext
    val pixels = with(LocalDensity.current) { 42.dp.roundToPx() }.coerceIn(48, 160)
    val artwork = remember(list, pixels) { mutableStateMapOf<String, ImageBitmap>() }
    val loaded = remember(artwork) { ArrayDeque<String>() }
    val failures = remember(artwork) { mutableSetOf<String>() }
    LaunchedEffect(entries, list, pixels) {
        snapshotFlow {
            if (list.isScrollInProgress) emptyList() else list.layoutInfo.visibleItemsInfo.mapNotNull { row ->
                val key = row.key as? String ?: return@mapNotNull null
                if (!key.startsWith(COLLECTION_TRACK_KEY)) return@mapNotNull null
                val index = key.removePrefix(COLLECTION_TRACK_KEY).toIntOrNull() ?: return@mapNotNull null
                entries.getOrNull(index) as? MusicItem.Song
            }.distinctBy { it.track.videoId }
        }.collectLatest { visible ->
            if (visible.isEmpty()) return@collectLatest
            delay(180)
            val visibleIds = visible.mapTo(mutableSetOf()) { it.track.videoId }
            failures.retainAll(visibleIds)
            for (song in visible) {
                val videoId = song.track.videoId
                if (videoId in artwork || videoId in failures) continue
                val request = ImageRequest.Builder(context)
                    .data(playlistThumbnailUrl(song, pixels))
                    .size(pixels)
                    .scale(Scale.FILL)
                    .diskCachePolicy(CachePolicy.DISABLED)
                    .build()
                val result = context.imageLoader.execute(request) as? SuccessResult
                val bitmap = (result?.drawable as? BitmapDrawable)?.bitmap
                if (bitmap == null) {
                    failures.add(videoId)
                    continue
                }
                withFrameNanos { }
                if (loaded.size >= 48) {
                    loaded.firstOrNull { it !in visibleIds }?.let { oldest ->
                        loaded.remove(oldest)
                        artwork.remove(oldest)
                    }
                }
                artwork[videoId] = bitmap.asImageBitmap()
                loaded.addLast(videoId)
            }
        }
    }
    return artwork
}

private const val COLLECTION_TRACK_KEY = "collection-track:"
private val googleThumbnailSize = Regex("=(?:w[0-9]+-h[0-9]+|s[0-9]+)(?=[-?#]|$)")

private fun playlistThumbnailUrl(song: MusicItem.Song, size: Int): String {
    song.track.artworkUrl?.let { source ->
        val host = Uri.parse(source).host.orEmpty()
        if ((host.endsWith(".googleusercontent.com") || host.endsWith(".ggpht.com")) &&
            googleThumbnailSize.containsMatchIn(source)
        ) {
            return googleThumbnailSize.replaceFirst(source, "=w$size-h$size")
        }
    }
    // Other hosts need a provider-supplied small variant. Never fetch their full-size image for a row.
    val target = size.toUInt()
    return song.thumbnails
        .filter { it.width <= target && it.height <= target }
        .maxByOrNull { minOf(it.width, it.height) }
        ?.url
        ?: "https://i.ytimg.com/vi/${song.track.videoId}/default.jpg"
}

@Composable
private fun AccountHeading(title: String, modifier: Modifier = Modifier) {
    Text(title, modifier = modifier, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun AccountList(
    modifier: Modifier,
    state: LazyListState = rememberLazyListState(),
    spacing: Dp = 16.dp,
    content: LazyListScope.() -> Unit,
) {
    LazyColumn(
        modifier.widthIn(max = 960.dp).fillMaxSize(),
        state = state,
        contentPadding = PaddingValues(start = 22.dp, top = 26.dp, end = 22.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(spacing),
        content = content,
    )
}

@Composable
private fun ConnectAccount(status: AccountState, message: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (status.connecting || status.disconnecting) {
            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
        } else {
            Text(message, style = MaterialTheme.typography.bodyLarge)
            status.message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(onClick = onClick) { Text("Sign in with YouTube Music") }
        }
    }
}

private fun LazyListScope.accountRows(
    data: MusicList,
    onPlay: (Track, Int) -> Unit,
    onOpen: (AccountCollection) -> Unit,
    songRow: (@Composable (MusicItem.Song, Int) -> Unit)? = null,
) {
    var offset = 0
    var songOffset = 0
    for (section in data.sections) {
        val sectionOffset = offset
        offset += section.items.size
        val songIndexes = if (songRow == null) null else IntArray(section.items.size) { index ->
            if (section.items[index] is MusicItem.Song) songOffset++ else -1
        }
        if (section.title.isNotBlank()) item { Text(section.title, style = MaterialTheme.typography.titleLarge) }
        itemsIndexed(section.items, key = if (songRow == null) null else { index, item ->
            if (item is MusicItem.Song) "$COLLECTION_TRACK_KEY${sectionOffset + index}"
            else "collection-item:${sectionOffset + index}"
        }, contentType = { _, item ->
            if (item is MusicItem.Song) "song" else "collection"
        }) { index, item ->
            if (songRow != null && songIndexes != null && item is MusicItem.Song) {
                songRow(item, songIndexes[index])
                return@itemsIndexed
            }
            Row(
                Modifier.fillMaxWidth().clickable {
                    openItem(item, { onPlay(it, sectionOffset + index) }, onOpen)
                }.padding(vertical = 3.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (item !is MusicItem.Collection || !item.collection.id.startsWith("FEmusic_")) {
                    ItemArt(item.artwork(), Modifier.size(52.dp))
                }
                ItemLabel(item, Modifier.weight(1f))
            }
        }
    }
}

private fun LazyListScope.listFooter(
    data: MusicList,
    empty: String,
    showMore: Boolean = true,
    load: (Boolean) -> Unit,
) {
    item(key = "account-list-footer") {
        when {
            data.loading -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            data.error != null -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(data.error, color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { load(data.sections.isNotEmpty() && data.next != null) }) { Text("Try again") }
            }
            showMore && data.next != null -> TextButton(onClick = { load(true) }) { Text("Show more") }
            data.sections.isEmpty() -> Text(empty, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun HomeCard(item: MusicItem, artwork: Map<String, ImageBitmap>, cardWidth: Dp, onClick: () -> Unit) {
    val labelHeight = with(LocalDensity.current) { 48.sp.toDp() }
    Column(
        Modifier.width(cardWidth).clickable(onClick = onClick),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        HomeCardArt(item.artwork(), artwork, Modifier.fillMaxWidth().aspectRatio(1f))
        ItemLabel(item, Modifier.heightIn(min = labelHeight))
    }
}

@Composable
private fun HomeCardArt(url: String?, artwork: Map<String, ImageBitmap>, modifier: Modifier) {
    val bitmap by remember(url, artwork) { derivedStateOf { url?.let(artwork::get) } }
    Box(
        modifier.clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        val cover = bitmap
        if (cover == null) {
            WaveMark(Modifier.size(18.dp))
        } else {
            Image(cover, contentDescription = null, modifier = Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        }
    }
}

@Composable
internal fun ItemArt(url: String?, modifier: Modifier, contentDescription: String? = null) {
    Box(
        modifier.clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        WaveMark(Modifier.size(18.dp))
        AsyncImage(url, contentDescription, modifier = Modifier.matchParentSize(), contentScale = ContentScale.Crop)
    }
}

private fun Track.withFallbackArtwork(url: String?): Track =
    if (artworkUrl == null && url != null) copy(artworkUrl = url) else this

@Composable
private fun ItemLabel(item: MusicItem, modifier: Modifier = Modifier) {
    val (title, subtitle) = when (item) {
        is MusicItem.Song -> item.track.title to item.track.artist
        is MusicItem.Collection -> item.collection.title to item.collection.subtitle
    }
    Column(modifier) {
        Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (subtitle.isNotBlank()) {
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

private fun MusicItem.artwork(): String? = when (this) {
    is MusicItem.Song -> track.artworkUrl
    is MusicItem.Collection -> collection.artworkUrl
}

private fun openItem(item: MusicItem, onPlay: (Track) -> Unit, onOpen: (AccountCollection) -> Unit) {
    when (item) {
        is MusicItem.Song -> onPlay(item.track)
        is MusicItem.Collection -> onOpen(item.collection)
    }
}

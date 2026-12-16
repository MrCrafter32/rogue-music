package music.rogue.android

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Search
import music.rogue.core.AccountCollection
import music.rogue.core.SearchCategory
import music.rogue.core.Track

private val palette = darkColorScheme(
    primary = Color(0xFFF1F1F1),
    onPrimary = Color(0xFF161210),
    background = Color(0xFF191714),
    surface = Color(0xFF191714),
    surfaceVariant = Color(0xFF2B2520),
    onSurface = Color(0xFFF6EEE6),
    onSurfaceVariant = Color(0xFFCDBDB0),
    outline = Color(0xFF8A7A6F),
    outlineVariant = Color(0xFF3E352E),
)

class MainActivity : ComponentActivity() {
    private var playerRequests by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.action == ACTION_SHOW_PLAYER) playerRequests++
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = palette) {
                Surface(Modifier.fillMaxSize()) {
                    RogueMusic(playerRequests, onPlayerRequestHandled = { playerRequests = 0 })
                    UpdatePrompt()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == ACTION_SHOW_PLAYER) playerRequests++
    }

    companion object {
        const val ACTION_SHOW_PLAYER = "music.rogue.android.SHOW_PLAYER"
    }
}

@Composable
private fun RogueMusic(
    playerRequests: Int,
    onPlayerRequestHandled: () -> Unit,
    model: SearchModel = viewModel(),
    playback: PlaybackModel = viewModel(),
    account: AccountModel = viewModel(),
) {
    val state by model.state.collectAsStateWithLifecycle()
    var searchInput by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    var searchCategory by rememberSaveable { mutableStateOf<SearchCategory?>(null) }
    val player by playback.state.collectAsStateWithLifecycle()
    val skippedTrack by playback.skippedTrack.collectAsStateWithLifecycle()
    val playbackNotices = remember { SnackbarHostState() }
    val radioScope = rememberCoroutineScope()
    var loadingRadio by remember { mutableStateOf(false) }
    LaunchedEffect(skippedTrack) {
        skippedTrack?.let {
            playbackNotices.showSnackbar("Skipped “$it”. Couldn't play this track.")
            playback.dismissSkippedTrack()
        }
    }
    val track = player.current
    val focus = LocalFocusManager.current
    val listState = rememberLazyListState()
    val homeListState = rememberLazyListState()
    val collection by account.collection.collectAsStateWithLifecycle()
    val collectionListState = key(collection?.id) { rememberLazyListState() }
    val parentCollections = remember { ArrayDeque<AccountCollection>() }
    val accountStatus by account.status.collectAsStateWithLifecycle()
    var activeTab by rememberSaveable { mutableStateOf("home") }
    var libraryKind by rememberSaveable { mutableStateOf<LibraryKind?>(LibraryKind.LIKES) }
    var screen by rememberSaveable { mutableStateOf("home") }
    var returnFromQueue by rememberSaveable { mutableStateOf("home") }
    var returnFromPlayer by rememberSaveable { mutableStateOf("home") }
    val openQueue = {
        returnFromQueue = screen
        screen = "queue"
    }
    val back = {
        screen = when (screen) {
            "queue" -> returnFromQueue
            "player" -> returnFromPlayer
            "collection" -> {
                val parent = parentCollections.removeLastOrNull()
                if (parent == null) activeTab else {
                    account.open(parent)
                    "collection"
                }
            }
            "signin" -> {
                account.cancelSignIn()
                activeTab
            }
            else -> {
                activeTab = "home"
                "home"
            }
        }
    }
    val play = { result: Track ->
        if (player.ready) {
            focus.clearFocus()
            returnFromPlayer = screen
            playback.play(result)
            screen = "player"
        }
    }
    val openCollection = { collection: AccountCollection ->
        if (screen == "collection") {
            account.collection.value?.let { parentCollections.addLast(it) }
        } else {
            parentCollections.clear()
        }
        account.open(collection)
        screen = "collection"
    }
    val startRadio: (Track) -> Unit = { seed ->
        if (player.ready && !loadingRadio) {
            loadingRadio = true
            val source = screen
            radioScope.launch {
                try {
                    val suggestions = playback.loadRadio(seed)
                    if (screen == source && suggestions.isNotEmpty()) {
                        playback.playCollection(listOf(seed) + suggestions, 0)
                        if (source != "player") returnFromPlayer = source
                        screen = "player"
                    } else if (screen == source) {
                        playbackNotices.showSnackbar("Couldn't load radio. Try again.")
                    }
                } finally {
                    loadingRadio = false
                }
            }
        }
    }
    LaunchedEffect(playerRequests) {
        if (playerRequests > 0) {
            if (screen != "player") {
                returnFromPlayer = screen
                screen = "player"
            }
            onPlayerRequestHandled()
        }
    }
    LaunchedEffect(accountStatus.connected) {
        if (accountStatus.connected && screen == "signin") screen = activeTab
    }
    BackHandler(enabled = screen != "home", onBack = back)

    val onHome = screen == "home"
    val fullBleedPlayer = screen == "player" && track != null
    CoverBackground(track?.artworkUrl, playing = player.playing,
        isScrolling = {
            (onHome && homeListState.isScrollInProgress) ||
                (screen == "collection" && collectionListState.isScrollInProgress)
        },
        freezeDuringScroll = screen == "collection",
    ) {
        Column(
            Modifier.fillMaxSize().windowInsetsPadding(
                if (fullBleedPlayer) WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
                else WindowInsets.safeDrawing,
            ).imePadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            AnimatedContent(
                targetState = screen,
                modifier = Modifier.fillMaxWidth().weight(1f).clipToBounds(),
                contentAlignment = Alignment.TopCenter,
                transitionSpec = {
                    val enteringPlayer = targetState == "player"
                    val leavingPlayer = initialState == "player"
                    val forward = if (targetState == "search" || leavingPlayer) -1 else 1
                    (fadeIn(tween(if (enteringPlayer) 340 else 260)) +
                        slideInVertically(tween(if (enteringPlayer) 420 else 280)) {
                            forward * it / if (enteringPlayer) 10 else 24
                        }).togetherWith(fadeOut(tween(180)) +
                        slideOutVertically(tween(if (leavingPlayer) 320 else 220)) {
                            -forward * it / if (leavingPlayer) 10 else 30
                        })
                },
                label = "Player navigation",
            ) { page ->
                if (page == "signin") {
                    GoogleWebSignIn(accountStatus, { if (screen == "signin") account.checkSession() }, back)
                } else if (page == "home") {
                    AccountHome(account, homeListState, { screen = "signin" }, play, openCollection)
                } else if (page == "account") {
                    SettingsScreen(account, playback) { screen = "signin" }
                } else if (page == "library") {
                    AccountLibrary(account, libraryKind, { libraryKind = it }, { screen = "signin" }, play, openCollection)
                } else if (page == "collection") {
                    AccountCollectionScreen(account, back, { tracks, index ->
                        if (player.ready) {
                            returnFromPlayer = screen
                            playback.playCollection(tracks, index)
                            screen = "player"
                        }
                    }, openCollection, player.ready, playback::enqueue, collectionListState, startRadio, loadingRadio)
                } else if (page == "player") {
                    if (track != null) {
                        TrackPlayer(track, player, playback, account, back, openQueue, Modifier.widthIn(max = 960.dp),
                            onRadio = { startRadio(track) }, loadingRadio = loadingRadio)
                    } else {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            TextButton(onClick = back) { Text("Back to browsing") }
                        }
                    }
                } else if (page == "queue") {
                    QueueScreen(player, playback, back, Modifier.widthIn(max = 760.dp))
                } else if (page == "search") {
                    Column(
                        modifier = Modifier.widthIn(max = 760.dp).fillMaxSize(),
                    ) {
                        val recentSearches by model.recentSearches.collectAsStateWithLifecycle()
                        val liveSuggestions by model.liveSuggestions.collectAsStateWithLifecycle()
                        val query = searchInput.text.trim()
                        val explore by account.explore.collectAsStateWithLifecycle()
                        val charts by account.charts.collectAsStateWithLifecycle()
                        LaunchedEffect(query.isEmpty()) {
                            if (query.isEmpty()) {
                                if (explore.sections.isEmpty()) account.loadExplore()
                                if (charts.sections.isEmpty()) account.loadCharts()
                            }
                        }
                        val suggestions = recentSearches.filter {
                            query.isEmpty() || (!it.equals(query, ignoreCase = true) && it.contains(query, ignoreCase = true))
                        }.take(if (query.isEmpty()) 12 else 3)
                        val providerSuggestions = if (query.isEmpty()) emptyList() else liveSuggestions.filter { live ->
                            !live.equals(query, ignoreCase = true) && suggestions.none { it.equals(live, ignoreCase = true) }
                        }
                        val topArtist = if (searchCategory == SearchCategory.ARTISTS) {
                            state.collections.firstOrNull { it.title.equals(query, ignoreCase = true) }
                                ?: state.collections.firstOrNull()
                        } else null
                        LaunchedEffect(query, searchCategory, topArtist?.id) {
                            if (query.isNotEmpty()) listState.requestScrollToItem(0)
                        }
                        val openResult: (AccountCollection) -> Unit = { result ->
                            model.recordSearch(query)
                            openCollection(result)
                        }
                        val chooseSuggestion: (String) -> Unit = { suggestion ->
                            focus.clearFocus()
                            searchInput = TextFieldValue(suggestion, androidx.compose.ui.text.TextRange(suggestion.length))
                            model.recordSearch(suggestion)
                            model.search(suggestion, searchCategory)
                        }
                        val submit = {
                            val query = searchInput.text
                            if (query.isNotBlank()) {
                                focus.clearFocus()
                                model.recordSearch(query)
                                model.search(query, searchCategory)
                            }
                        }
                        Column(Modifier.fillMaxWidth().padding(start = 22.dp, end = 22.dp, top = 22.dp)) {
                            Text("Search", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.height(12.dp))
                            val fieldTint = Color.White.copy(alpha = .10f)
                            TextField(
                                value = searchInput,
                                onValueChange = {
                                    val queryChanged = it.text != searchInput.text
                                    searchInput = it
                                    if (queryChanged) model.search(it.text, searchCategory, asYouType = true)
                                },
                                modifier = Modifier.fillMaxWidth(),
                                placeholder = { Text("Search YouTube Music", maxLines = 1) },
                                singleLine = true,
                                shape = RoundedCornerShape(14.dp),
                                colors = TextFieldDefaults.colors(
                                    focusedContainerColor = fieldTint,
                                    unfocusedContainerColor = fieldTint,
                                    focusedIndicatorColor = Color.Transparent,
                                    unfocusedIndicatorColor = Color.Transparent,
                                ),
                                leadingIcon = {
                                    IconButton(onClick = submit, enabled = searchInput.text.isNotBlank()) {
                                        Icon(Icons.Outlined.Search, contentDescription = "Search YouTube Music")
                                    }
                                },
                                trailingIcon = if (searchInput.text.isNotEmpty()) {
                                    {
                                        IconButton(onClick = {
                                            searchInput = TextFieldValue()
                                            model.clear()
                                        }) {
                                            Icon(Icons.Default.Close, contentDescription = "Clear search")
                                        }
                                    }
                                } else {
                                    {
                                        SongRecognitionButton(
                                            onOpen = { focus.clearFocus() },
                                            ready = player.ready,
                                            onPlay = play,
                                        )
                                    }
                                },
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(onSearch = { submit() }),
                            )
                            if (query.isNotEmpty()) {
                                Spacer(Modifier.height(6.dp))
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    items(listOf(null) + SearchCategory.entries) { category ->
                                        FilterChip(
                                            selected = searchCategory == category,
                                            border = null,
                                            colors = FilterChipDefaults.filterChipColors(
                                                containerColor = Color.White.copy(alpha = .06f),
                                                selectedContainerColor = Color.White.copy(alpha = .17f),
                                                selectedLabelColor = MaterialTheme.colorScheme.onSurface,
                                            ),
                                            label = { Text(category?.name?.lowercase()?.replaceFirstChar { it.uppercase() } ?: "Songs") },
                                            onClick = {
                                                if (searchCategory != category) {
                                                    searchCategory = category
                                                    submit()
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                            Box(Modifier.fillMaxWidth().height(8.dp), contentAlignment = Alignment.Center) {
                                if (state.loading) {
                                    LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
                                }
                            }
                        }
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 4.dp, bottom = 16.dp),
                        ) {
                            if (topArtist != null) {
                                item(key = topArtist.id) { CollectionResult(topArtist, openResult) }
                            }
                            if (suggestions.isNotEmpty()) {
                                item(key = "history-heading") {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(if (query.isEmpty()) "Recent searches" else "From recent searches",
                                            Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                                        if (query.isEmpty()) {
                                            TextButton(onClick = model::clearHistory) { Text("Clear history") }
                                        }
                                    }
                                }
                                items(suggestions, key = { "recent:$it" }) { suggestion ->
                                    Text(
                                        suggestion,
                                        Modifier.fillMaxWidth().clickable {
                                            chooseSuggestion(suggestion)
                                        }.padding(vertical = 12.dp),
                                        style = MaterialTheme.typography.bodyLarge,
                                    )
                                }
                            }
                            if (query.isEmpty()) {
                                searchDiscoveryShelves(explore, charts, play, openCollection) {
                                    account.loadExplore()
                                    account.loadCharts()
                                }
                            }
                            if (providerSuggestions.isNotEmpty()) {
                                item(key = "provider-heading") {
                                    Text("YouTube Music suggestions", style = MaterialTheme.typography.titleSmall)
                                }
                                items(providerSuggestions.take(if (topArtist == null) 5 else 3), key = { "provider:$it" }) { suggestion ->
                                    Text(suggestion, Modifier.fillMaxWidth().clickable {
                                        chooseSuggestion(suggestion)
                                    }.padding(vertical = 12.dp), style = MaterialTheme.typography.bodyLarge)
                                }
                            }
                            when {
                                player.error && !player.ready -> item(key = "service-error") {
                                    Text("Couldn't connect to the player.", color = MaterialTheme.colorScheme.error)
                                }
                                state.error != null -> item(key = "error") {
                                    Text(state.error.orEmpty(), color = MaterialTheme.colorScheme.error)
                                    TextButton(onClick = submit) { Text("Try again") }
                                }
                                state.searched && state.tracks.isEmpty() && state.collections.isEmpty() -> item(key = "empty") {
                                    Text("No results found. Try a different search.")
                                }
                                state.collections.isNotEmpty() -> {
                                    items(state.collections.filterNot { it.id == topArtist?.id }, key = { it.id }) { result ->
                                        CollectionResult(result, openResult)
                                    }
                                }
                                state.tracks.isNotEmpty() -> {
                                    items(state.tracks, key = { it.videoId }) { result ->
                                        PlaylistSwipe(result, account, Modifier.animateItem(fadeInSpec = tween(280), fadeOutSpec = tween(150))) {
                                            TrackRow(
                                                result, enabled = player.ready,
                                                onClick = {
                                                    model.recordSearch(query)
                                                    play(result)
                                                },
                                                onPlayNext = { playback.enqueue(result, next = true) },
                                                onAdd = { playback.enqueue(result, next = false) },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            SnackbarHost(playbackNotices) { notice ->
                Snackbar(notice, modifier = if (fullBleedPlayer) Modifier.navigationBarsPadding() else Modifier)
            }
            AnimatedVisibility(
                visible = track != null && screen != "signin" && screen != "player",
                modifier = Modifier.fillMaxWidth(),
                enter = fadeIn(tween(200)) + expandVertically(expandFrom = Alignment.Bottom, animationSpec = tween(300)),
                exit = fadeOut(tween(150)) + shrinkVertically(shrinkTowards = Alignment.Bottom, animationSpec = tween(280)),
            ) {
                if (track != null) {
                    PlaybackDock(
                        track, player, playback, expanded = false,
                        onExpand = {
                            if (screen != "queue" || returnFromQueue != "player") {
                                returnFromPlayer = screen
                            }
                            screen = "player"
                        },
                        onQueue = if (screen == "queue") back else openQueue,
                    )
                }
            }
            AnimatedVisibility(
                visible = screen in setOf("home", "search", "library", "account"),
                enter = expandVertically(expandFrom = Alignment.Bottom, animationSpec = tween(260)) + fadeIn(tween(180)),
                exit = shrinkVertically(shrinkTowards = Alignment.Bottom, animationSpec = tween(240)) + fadeOut(tween(160)),
            ) {
                BottomTabs(activeTab) { route ->
                    focus.clearFocus()
                    activeTab = route
                    screen = route
                }
            }
        }
    }
}

@Composable
private fun CollectionResult(result: AccountCollection, open: (AccountCollection) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { open(result) }.padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ItemArt(result.artworkUrl, Modifier.size(56.dp))
        Column(Modifier.weight(1f)) {
            Text(result.title, style = MaterialTheme.typography.titleSmall)
            Text(result.subtitle, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun BottomTabs(activeTab: String, onSelect: (String) -> Unit) {
    val tabs = listOf(
        Triple("home", "Home", Icons.Outlined.Home),
        Triple("search", "Search", Icons.Outlined.Search),
        Triple("library", "Library", Icons.AutoMirrored.Outlined.List),
        Triple("account", "Settings", Icons.Outlined.Settings),
    )
    Row(
        Modifier.widthIn(max = 540.dp).fillMaxWidth().height(58.dp).padding(horizontal = 12.dp, vertical = 4.dp)
            .selectableGroup(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for ((route, label, icon) in tabs) {
            val selected = activeTab == route
            Box(
                Modifier.weight(1f).height(54.dp).selectable(
                    selected = selected, role = Role.Tab, onClick = { onSelect(route) },
                ),
                contentAlignment = Alignment.Center,
            ) {
                val shape = RoundedCornerShape(10.dp)
                Box(
                    Modifier.size(37.dp).clip(shape)
                        .background(if (selected) Color.White.copy(alpha = .14f) else Color.Transparent),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(icon, contentDescription = label, modifier = Modifier.size(21.dp),
                        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = if (selected) 1f else .70f))
                }
            }
        }
    }
}

@Composable
private fun TrackRow(
    track: Track, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit,
    onPlayNext: () -> Unit, onAdd: () -> Unit,
) {
    Row(
        modifier = modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(
            enabled = enabled,
            onClickLabel = "Play ${track.title}",
            onClick = onClick,
        ).padding(horizontal = 8.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoverArt(track, Modifier.size(50.dp), corner = 8)
        Column(Modifier.weight(1f)) {
            Text(track.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (track.artist.isNotBlank()) {
                Text(
                    track.artist,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        TrackOptionsMenu(track.title, enabled, onPlayNext, onAdd)
    }
}

@Composable
internal fun TrackOptionsMenu(
    title: String, ready: Boolean, onPlayNext: () -> Unit, onAdd: () -> Unit, onRemove: (() -> Unit)? = null,
) {
    var menu by remember(title) { mutableStateOf(false) }
    Box {
        IconButton(onClick = { menu = true }, enabled = ready || onRemove != null) {
            Icon(Icons.Default.MoreVert, contentDescription = "Options for $title")
        }
        if (menu) MusicSheet(title, { menu = false }) {
            SheetOption("Play next", ready, icon = {
                Icon(painterResource(R.drawable.symbol_skip_next), null)
            }) { menu = false; onPlayNext() }
            SheetOption("Add to queue", ready, icon = {
                Icon(painterResource(R.drawable.symbol_queue_music), null)
            }) { menu = false; onAdd() }
            if (onRemove != null) {
                SheetOption("Remove from playlist", icon = { Icon(Icons.Default.Close, null) }) {
                    menu = false
                    onRemove()
                }
            }
        }
    }
}

@Composable
private fun QueueScreen(
    state: PlaybackState, playback: PlaybackModel, onBack: () -> Unit, modifier: Modifier,
) {
    val list = rememberLazyListState()
    var dragTarget by remember { mutableStateOf<Int?>(null) }
    LazyColumn(
        modifier.fillMaxWidth(),
        state = list,
        contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 12.dp, bottom = 16.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close queue")
                }
                Text("Queue", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                Text("Autoplay", Modifier.padding(end = 8.dp), style = MaterialTheme.typography.labelLarge)
                Switch(
                    checked = state.autoplay,
                    onCheckedChange = playback::setAutoplay,
                    modifier = Modifier.semantics { contentDescription = "Autoplay" },
                )
            }
        }
        if (state.queue.isEmpty()) item {
            Text("Your queue is empty.", Modifier.padding(vertical = 20.dp))
        }
        items(state.queue.size) { index ->
            val track = state.queue[index]
            val current = index == state.currentIndex
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                    .background(if (dragTarget == index) Color.White.copy(alpha = .14f)
                        else if (current) Color.White.copy(alpha = .07f) else Color.Transparent)
                    .clickable(onClickLabel = "Play ${track.title}") { playback.playAt(index) }
                    .padding(start = 8.dp, top = 9.dp, bottom = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CoverArt(track, Modifier.size(50.dp), corner = 8)
                Column(Modifier.weight(1f)) {
                    Text(
                        track.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        color = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        when {
                            current -> "Now playing · ${track.artist}"
                            index in state.autoplayIndices -> "Autoplay · ${track.artist}"
                            else -> track.artist
                        },
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (state.queue.size > 1) {
                    QueueDragHandle(index, state.queue.size, track.title, list, playback::moveQueueItem) {
                        dragTarget = it
                    }
                }
                IconButton(onClick = { playback.removeAt(index) }) {
                    Icon(Icons.Default.Close, contentDescription = "Remove ${track.title}")
                }
            }
        }
    }
}

@Composable
fun WaveMark(modifier: Modifier) {
    val color = MaterialTheme.colorScheme.primary
    Canvas(modifier) {
        val barWidth = size.width / 7f
        val heights = listOf(.38f, .7f, .94f, .48f)
        heights.forEachIndexed { index, fraction ->
            val height = size.height * fraction
            drawRoundRect(
                color,
                Offset(index * barWidth * 2, (size.height - height) / 2),
                Size(barWidth, height),
                CornerRadius(barWidth / 2),
            )
        }
    }
}

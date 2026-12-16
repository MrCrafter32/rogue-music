package music.rogue.android

import android.icu.text.Transliterator
import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Velocity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import music.rogue.core.LyricLine
import music.rogue.core.LyricsException
import music.rogue.core.ProvidedLyrics
import music.rogue.core.Track
import kotlin.math.abs

private sealed interface LyricsContent {
    data object Loading : LyricsContent
    data object Unavailable : LyricsContent
    data class Ready(val lyrics: ProvidedLyrics?) : LyricsContent
}

@Composable
internal fun NowPlayingLyrics(
    track: Track,
    state: PlaybackState,
    playback: PlaybackModel,
    list: LazyListState,
    modifier: Modifier,
    album: @Composable LazyItemScope.() -> Unit,
) {
    var retry by remember(track.videoId) { mutableIntStateOf(0) }
    var requested by remember(track.videoId) { mutableStateOf(false) }
    var showSources by remember { mutableStateOf(false) }
    val settings by playback.lyricsSettings.collectAsStateWithLifecycle()
    LaunchedEffect(track.videoId, list) {
        if (list.firstVisibleItemIndex > LyricsHeaderIndex) list.scrollToItem(LyricsHeaderIndex)
        snapshotFlow { list.layoutInfo.visibleItemsInfo.any { it.index >= LyricsHeaderIndex } }
            .first { it }
        requested = true
    }
    val content by key(track.videoId) {
        produceState<LyricsContent>(LyricsContent.Loading, requested, state.duration > 0, state.error, retry, settings, showSources) {
            if (showSources || !requested || (state.duration <= 0 && !state.error)) return@produceState
            value = LyricsContent.Loading
            value = try {
                LyricsContent.Ready(playback.lyrics(track, state.duration, settings))
            } catch (_: LyricsException) {
                LyricsContent.Unavailable
            }
        }
    }
    LyricsLines(content, track, state, playback, list, modifier, album, onRetry = { retry++ },
        onSources = { showSources = true }, sourcesEnabled = settings.requested.isNotEmpty())
    if (showSources) {
        LyricsSourcesDialog(settings, playback, onClose = { showSources = false })
    }
}

internal const val LyricsHeaderIndex = 1

internal fun LazyListState.lyricsHeaderDistance(): Int? {
    val layout = layoutInfo
    val header = layout.visibleItemsInfo.firstOrNull { it.index == LyricsHeaderIndex }
    return header?.let { it.offset - layout.viewportStartOffset }
        ?: 0.takeIf { firstVisibleItemIndex >= LyricsHeaderIndex }
}

internal fun LazyListState.isLyricsFullScreen(): Boolean = lyricsHeaderDistance()?.let { it <= 0 } == true

@Composable
private fun LyricsLines(
    content: LyricsContent,
    track: Track,
    state: PlaybackState,
    playback: PlaybackModel,
    list: LazyListState,
    modifier: Modifier,
    album: @Composable LazyItemScope.() -> Unit,
    onRetry: () -> Unit,
    onSources: () -> Unit,
    sourcesEnabled: Boolean,
) {
    val lyrics = (content as? LyricsContent.Ready)?.lyrics
    val lines = lyrics?.lines.orEmpty()
    val position = rememberPosition(playback, track.videoId, state.playing, state.positionRevision)
    var delayMs by remember(track.videoId) { mutableIntStateOf(playback.lyricDelay(track.videoId)) }
    var showTiming by remember(track.videoId) { mutableStateOf(false) }
    if (showTiming) {
        AlertDialog(
            onDismissRequest = { showTiming = false },
            title = { Text("Lyric timing") },
            text = {
                Column {
                    Text(if (delayMs == 0) "Original timing" else "${abs(delayMs)} ms ${if (delayMs > 0) "later" else "earlier"}")
                    Row {
                        TextButton(enabled = delayMs > -5_000, onClick = {
                            delayMs -= 100
                            playback.saveLyricDelay(track.videoId, delayMs)
                        }) { Text("Earlier") }
                        TextButton(enabled = delayMs < 5_000, onClick = {
                            delayMs += 100
                            playback.saveLyricDelay(track.videoId, delayMs)
                        }) { Text("Later") }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showTiming = false }) { Text("Done") } },
            dismissButton = { TextButton(onClick = {
                delayMs = 0
                playback.saveLyricDelay(track.videoId, 0)
            }) { Text("Reset") } },
        )
    }
    val latestLine by remember(lines, position, delayMs) {
        derivedStateOf {
            val time = position.value.toLong() - delayMs
            lines.indexOfLast { line -> line.startMs?.let { it <= time } == true }
        }
    }
    val viewingLyrics by remember(list) { derivedStateOf { list.isLyricsFullScreen() } }
    var autoFollow by remember(track.videoId) { mutableStateOf(true) }
    var catchUp by remember(track.videoId) { mutableStateOf(false) }
    val gestureStartedInLyrics = remember(list) { mutableStateOf<Boolean?>(null) }
    var enteringLyrics by remember(list) { mutableStateOf(false) }
    val density = LocalDensity.current
    val fastSwipe = with(density) { 360.dp.toPx() }
    val snapTravel = with(density) { 72.dp.toPx() }
    val manualScroll = remember(track.videoId, list, fastSwipe, snapTravel) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput || available.y == 0f) return Offset.Zero
                if (gestureStartedInLyrics.value == false) {
                    enteringLyrics = available.y < 0f
                    if (enteringLyrics) {
                        val roomBeforeSnap = list.lyricsHeaderDistance()?.let { (it - snapTravel).coerceAtLeast(0f) }
                        if (roomBeforeSnap != null && -available.y > roomBeforeSnap) {
                            return Offset(0f, available.y + roomBeforeSnap)
                        }
                    }
                }
                val mayPause = gestureStartedInLyrics.value ?: viewingLyrics
                if (autoFollow && mayPause) {
                    catchUp = false
                    autoFollow = false
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (!enteringLyrics) return Velocity.Zero
                enteringLyrics = false
                val remaining = list.lyricsHeaderDistance() ?: return Velocity.Zero
                if (available.y > 0f) return Velocity.Zero
                val settle = remaining <= list.layoutInfo.viewportSize.height / 2 || available.y < -fastSwipe
                if (!settle) return Velocity.Zero
                if (remaining > 0) {
                    list.animateScrollBy(remaining.toFloat(), tween(durationMillis = 280, easing = FastOutSlowInEasing))
                    if ((list.lyricsHeaderDistance() ?: 0) > 0) list.scrollToItem(LyricsHeaderIndex)
                }
                return Velocity(0f, available.y)
            }
        }
    }
    LaunchedEffect(latestLine, viewingLyrics, autoFollow) {
        if (latestLine >= 0 && viewingLyrics && autoFollow) {
            val activeItem = latestLine + LyricsHeaderIndex + 1
            if (catchUp) {
                val offset = if (latestLine < 3) 0 else -list.layoutInfo.viewportSize.height / 4
                list.animateScrollToItem(activeItem, offset)
                catchUp = false
                return@LaunchedEffect
            }
            snapshotFlow { list.isScrollInProgress }.first { !it }
            val viewport = list.layoutInfo
            val visible = viewport.visibleItemsInfo.firstOrNull { it.index == activeItem }
            val top = viewport.viewportSize.height / 4
            if (visible == null) {
                list.animateScrollToItem(activeItem, -top)
            } else if (visible.offset !in 0..top) {
                list.animateScrollBy(
                    (visible.offset - top).toFloat(),
                    tween(durationMillis = 360, easing = FastOutSlowInEasing),
                )
            }
        }
    }

    var romanize by remember(track.videoId) { mutableStateOf(false) }
    var translate by remember(track.videoId) { mutableStateOf(false) }
    val canRomanize = Build.VERSION.SDK_INT >= 29 && remember(lines) {
        lines.any { line ->
            line.text.codePoints().anyMatch { cp ->
                Character.isLetter(cp) && Character.UnicodeScript.of(cp) != Character.UnicodeScript.LATIN
            }
        }
    }
    val romanized by produceState<Map<String, String>>(emptyMap(), lines, romanize) {
        value = if (romanize && Build.VERSION.SDK_INT >= 29) withContext(Dispatchers.Default) {
            val latin = Transliterator.getInstance("Any-Latin")
            lines.associate { it.text to latin.transliterate(it.text) }
        } else emptyMap()
    }
    val language = Locale.getDefault().language
    val target = TranslateLanguage.fromLanguageTag(language) ?: TranslateLanguage.ENGLISH
    val translation by produceState<TranslationState>(TranslationState.Idle, lines, translate, target) {
        if (!translate || lines.isEmpty()) {
            value = TranslationState.Idle
            return@produceState
        }
        value = TranslationState.Loading
        value = try {
            translateLines(lines, target)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            TranslationState.Unavailable
        }
    }

    val translated = (translation as? TranslationState.Ready)?.lines.orEmpty()
    val canFollow = remember(lines) { lines.any { it.startMs != null } }
    val frost = animateFloatAsState(
        targetValue = if (autoFollow && canFollow) 1f else 0f,
        animationSpec = tween(260),
        label = "Lyrics frost",
    )
    Box(modifier) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().pointerInput(list) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    // One drag may pass from artwork into lyrics before the finger lifts.
                    gestureStartedInLyrics.value = list.isLyricsFullScreen()
                    enteringLyrics = false
                    try {
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Final)
                        } while (event.changes.any { it.pressed })
                    } finally {
                        gestureStartedInLyrics.value = null
                    }
                }
            }.nestedScroll(manualScroll).drawWithCache {
                val stops = arrayOf(
                    0f to Color.Transparent,
                    .35f to Color.Black.copy(alpha = .06f),
                    1f to Color.Black.copy(alpha = .22f),
                )
                val fullLyrics = Brush.verticalGradient(*stops)
                onDrawWithContent {
                    val strength = frost.value
                    if (strength > 0f) {
                        val albumBottom = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == 0 }
                            ?.let { (it.offset + it.size).coerceAtLeast(0).toFloat() }
                            ?: if (list.firstVisibleItemIndex >= LyricsHeaderIndex) 0f else size.height
                        if (albumBottom < size.height) {
                            val glass = if (albumBottom == 0f) fullLyrics
                                else Brush.verticalGradient(*stops, startY = albumBottom, endY = size.height)
                            drawRect(
                                glass,
                                topLeft = Offset(0f, albumBottom),
                                size = Size(size.width, size.height - albumBottom),
                                alpha = strength,
                            )
                        }
                    }
                    drawContent()
                }
            },
            state = list,
            contentPadding = PaddingValues(bottom = WindowInsets.safeDrawing.asPaddingValues().calculateBottomPadding()),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item(key = "album", content = album)
            item(key = "lyrics-header") {
                Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 12.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Lyrics", style = MaterialTheme.typography.titleLarge)
                        Row {
                            if (lines.any { it.startMs != null }) {
                                TextButton(onClick = { showTiming = true }) { Text("Timing") }
                            }
                            TextButton(onClick = onSources) { Text("Sources") }
                        }
                    }
                    when (content) {
                        LyricsContent.Loading -> CircularProgressIndicator(Modifier.padding(top = 12.dp))
                        LyricsContent.Unavailable -> {
                            Text("Couldn't load lyrics")
                            TextButton(onClick = onRetry) { Text("Try again") }
                        }
                        is LyricsContent.Ready -> if (lyrics == null) {
                            Text(if (sourcesEnabled) "Lyrics unavailable for this track" else "All lyrics sources are off")
                        } else {
                            LyricsCredit(lyrics)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (canRomanize) {
                                    FilterChip(romanize, { romanize = !romanize }, label = { Text("Romanize") })
                                }
                                FilterChip(translate, { translate = !translate }, label = { Text("Translate") })
                            }
                        }
                    }
                    val status = when (translation) {
                        TranslationState.Loading -> "Preparing translation…"
                        TranslationState.SameLanguage -> "Lyrics are already in your language"
                        TranslationState.Unavailable -> "Translation unavailable"
                        else -> null
                    }
                    if (status != null) Text(status, style = MaterialTheme.typography.labelMedium)
                }
            }
            itemsIndexed(lines) { index, line ->
                val time = line.startMs
                val active = index == latestLine
                val distance = abs(index - latestLine.coerceAtLeast(0))
                val color by animateColorAsState(
                    targetValue = when {
                        time == null -> MaterialTheme.colorScheme.onSurface
                        active -> Color.White
                        !autoFollow -> Color.White.copy(alpha = .58f)
                        distance <= 1 -> Color.White.copy(alpha = .55f)
                        else -> Color.White.copy(alpha = .40f)
                    },
                    animationSpec = tween(220),
                    label = "Lyric highlight",
                )
                val modifier = if (time == null) Modifier else Modifier
                    .clickable(onClickLabel = "Play from lyric") { playback.playFrom((time + delayMs).coerceAtLeast(0)) }
                    .semantics { if (active) stateDescription = "Current lyric" }
                val style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold)
                val blur by animateDpAsState(
                    targetValue = when {
                        !autoFollow || time == null || active -> 0.dp
                        distance <= 1 -> 1.3.dp
                        else -> 2.8.dp
                    },
                    animationSpec = tween(260),
                    label = "Lyric focus",
                )
                Column(modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 4.dp).blur(blur)) {
                    if (line.words.isNotEmpty()) {
                        val baseColor = if (active) Color.White.copy(alpha = if (autoFollow) .32f else .70f) else color
                        KaraokeHighlight(line, lines.getOrNull(index + 1)?.startMs, position, delayMs,
                            frost, active, baseColor, style)
                    } else {
                        Text(line.text, color = color, style = style)
                    }
                    if (romanize) romanized[line.text]?.takeUnless { it == line.text }?.let { text ->
                        Text(text, color = color, style = MaterialTheme.typography.bodyMedium)
                    }
                    if (translate) translated[line.text]?.takeUnless { it == line.text }?.let { text ->
                        Text(text, color = color, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            item(key = "lyrics-end") {
                Spacer(Modifier.fillParentMaxHeight(if (lines.size <= 12) 1f else .35f))
            }
        }
        if (!autoFollow && viewingLyrics && canFollow) {
            FilledTonalButton(
                onClick = { catchUp = true; autoFollow = true },
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 12.dp),
            ) {
                Text("Resume auto-scroll")
            }
        }
    }
}

@Composable
private fun LyricsCredit(lyrics: ProvidedLyrics) {
    val links = LocalUriHandler.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { links.openUri(lyrics.sourceUrl) }) {
            Text("Lyrics from ${lyrics.provider.title}", style = MaterialTheme.typography.labelMedium)
        }
        val name = lyrics.contributorName
        val profile = lyrics.contributorUrl
        if (name != null && profile != null) {
            TextButton(
                onClick = { links.openUri(profile) },
                modifier = Modifier.weight(1f, fill = false),
            ) {
                Text("Submitted by $name", style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
        }
    }
}

private sealed interface TranslationState {
    data object Idle : TranslationState
    data object Loading : TranslationState
    data object SameLanguage : TranslationState
    data object Unavailable : TranslationState
    data class Ready(val lines: Map<String, String>) : TranslationState
}

private suspend fun translateLines(lines: List<LyricLine>, target: String): TranslationState =
    withContext(Dispatchers.Default) {
        val identifier = LanguageIdentification.getClient()
        val source = try {
            val sample = lines.map(LyricLine::text).distinct().joinToString("\n").take(1600)
            TranslateLanguage.fromLanguageTag(identifier.identifyLanguage(sample).await())
        } finally {
            identifier.close()
        } ?: return@withContext TranslationState.Unavailable
        if (source == target) return@withContext TranslationState.SameLanguage
        val translator = Translation.getClient(
            TranslatorOptions.Builder().setSourceLanguage(source).setTargetLanguage(target).build(),
        )
        try {
            translator.downloadModelIfNeeded().await()
            TranslationState.Ready(lines.map(LyricLine::text).distinct().associateWith { text ->
                translator.translate(text).await()
            })
        } finally {
            translator.close()
        }
    }

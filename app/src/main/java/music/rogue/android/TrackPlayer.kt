package music.rogue.android

import android.net.Uri
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.Player
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import music.rogue.core.Track
import java.util.Locale
import kotlin.math.sin

@Composable
fun TrackPlayer(
    track: Track,
    state: PlaybackState,
    playback: PlaybackModel,
    account: AccountModel,
    onBack: () -> Unit,
    onQueue: () -> Unit,
    modifier: Modifier = Modifier,
    onRadio: () -> Unit,
    loadingRadio: Boolean,
) {
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val atLyrics by remember(list) { derivedStateOf { list.isLyricsFullScreen() } }
    Column(modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close Now Playing")
            }
            Text("Now playing", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            if (atLyrics) {
                TextButton(onClick = { scope.launch { list.animateScrollToItem(0) } }) { Text("Album art") }
            }
            if (!isDeviceTrack(track.videoId)) NowPlayingLibraryActions(track, account, onRadio, loadingRadio)
        }
        if (isDeviceTrack(track.videoId)) {
            NowPlayingAlbum(track, state, playback, Modifier.weight(1f))
            PlaybackDock(track, state, playback, expanded = true, onExpand = {}, onQueue = onQueue)
            return@Column
        }
        NowPlayingLyrics(track, state, playback, list, Modifier.fillMaxWidth().weight(1f)) {
            Column(Modifier.fillParentMaxHeight(.76f).fillMaxWidth()) {
                NowPlayingAlbum(track, state, playback, Modifier.weight(1f))
                PlaybackDock(track, state, playback, expanded = true, onExpand = {}, onQueue = onQueue,
                    onLyrics = { scope.launch { list.animateScrollToItem(LyricsHeaderIndex) } })
            }
        }
    }
}

@Composable
private fun NowPlayingAlbum(track: Track, state: PlaybackState, playback: PlaybackModel, modifier: Modifier) {
    BoxWithConstraints(modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 12.dp)) {
        if (maxWidth >= 656.dp) {
            Row(
                Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(36.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BoxWithConstraints(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                    NowPlayingCover(track, Modifier.size(minOf(maxWidth, maxHeight)))
                }
                NowPlayingDetails(track, state, playback, Modifier.weight(1f))
            }
        } else {
            Column(
                Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                BoxWithConstraints(Modifier.weight(1f, fill = false), contentAlignment = Alignment.Center) {
                    NowPlayingCover(track, Modifier.size(minOf(364.dp, maxWidth, maxHeight)))
                }
                NowPlayingDetails(
                    track, state, playback,
                    Modifier.widthIn(max = 480.dp).fillMaxWidth().padding(top = 12.dp),
                    centered = true,
                )
            }
        }
    }
}

@Composable
private fun NowPlayingCover(track: Track, modifier: Modifier) {
    Crossfade(track, modifier, animationSpec = tween(380), label = "Album cover") { cover ->
        val shape = RoundedCornerShape(18.dp)
        CoverArt(
            cover,
            Modifier.fillMaxWidth().aspectRatio(1f)
                .shadow(26.dp, shape, clip = false, ambientColor = Color.Black, spotColor = Color.Black)
                .border(1.dp, Color.White.copy(alpha = .12f), shape),
            corner = 18,
            large = true,
        )
    }
}

@Composable
private fun NowPlayingDetails(
    track: Track,
    state: PlaybackState,
    playback: PlaybackModel,
    modifier: Modifier,
    centered: Boolean = false,
) {
    val alignment = if (centered) Alignment.CenterHorizontally else Alignment.Start
    val textAlign = if (centered) TextAlign.Center else TextAlign.Start
    Column(modifier, horizontalAlignment = alignment, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        AnimatedContent(track, contentKey = { it.videoId }, transitionSpec = {
            (fadeIn(tween(260)) + slideInVertically(tween(330)) { it / 3 })
                .togetherWith(fadeOut(tween(150)) + slideOutVertically(tween(200)) { -it / 3 })
        }, label = "Track details") { details ->
            Column(horizontalAlignment = alignment, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(details.title, style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold, textAlign = textAlign,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (details.artist.isNotBlank()) {
                    Text(details.artist, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = textAlign,
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (state.error) {
            Text("Couldn't play the track.", color = MaterialTheme.colorScheme.error)
            TextButton(onClick = playback::retry) { Text("Try again") }
            if (isDeviceTrack(track.videoId)) return
            val uriHandler = LocalUriHandler.current
            val watchUrl = Uri.parse("https://music.youtube.com/watch").buildUpon()
                .appendQueryParameter("v", track.videoId).build().toString()
            TextButton(onClick = { uriHandler.openUri(watchUrl) }) { Text("Open in YouTube Music") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaybackDock(
    track: Track,
    state: PlaybackState,
    playback: PlaybackModel,
    expanded: Boolean,
    onExpand: () -> Unit,
    onQueue: () -> Unit,
    onLyrics: (() -> Unit)? = null,
) {
    val position by rememberPosition(playback, track.videoId, state.playing, state.positionRevision)
    var scrubPosition by remember(track.videoId) { mutableStateOf<Float?>(null) }
    var seekPreview by remember(track.videoId) { mutableStateOf<Float?>(null) }
    LaunchedEffect(seekPreview) {
        if (seekPreview != null) {
            delay(180)
            seekPreview = null
        }
    }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        val elapsed = (scrubPosition ?: seekPreview ?: position).toLong().coerceIn(0, state.duration)
        val activeColor = MaterialTheme.colorScheme.primary
        val inactiveColor = MaterialTheme.colorScheme.onSurface.copy(alpha = .17f)
        val fraction = (elapsed.toFloat() / state.duration.coerceAtLeast(1L)).coerceIn(0f, 1f)
        val controls = Modifier.widthIn(max = 510.dp).fillMaxWidth().padding(horizontal = 22.dp)
        if (expanded) {
            Row(
                controls,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onLyrics != null) PlayerAction(R.drawable.symbol_lyrics, "Open lyrics", onClick = onLyrics)
                PlayerAction(R.drawable.symbol_shuffle, if (state.shuffle) "Shuffle on" else "Shuffle off",
                    selected = state.shuffle, onClick = playback::toggleShuffle)
                val repeatOne = state.repeatMode == Player.REPEAT_MODE_ONE
                val repeating = state.repeatMode != Player.REPEAT_MODE_OFF
                PlayerAction(if (repeatOne) R.drawable.symbol_repeat_one else R.drawable.symbol_repeat,
                    when (state.repeatMode) {
                        Player.REPEAT_MODE_ONE -> "Repeat one"
                        Player.REPEAT_MODE_ALL -> "Repeat all"
                        else -> "Repeat off"
                    },
                    selected = repeating, onClick = playback::cycleRepeat)
                PlayerAction(R.drawable.symbol_queue_music, "Open queue", onClick = onQueue)
            }
        }
        Slider(
            value = elapsed.toFloat(),
            onValueChange = { scrubPosition = it },
            onValueChangeFinished = {
                scrubPosition?.let {
                    seekPreview = it
                    playback.seek(it.toLong())
                }
                scrubPosition = null
            },
            valueRange = 0f..state.duration.coerceAtLeast(1L).toFloat(),
            enabled = state.duration > 0 && !state.error,
            modifier = (if (expanded) controls else Modifier.fillMaxWidth()).height(22.dp)
                .semantics { contentDescription = "Track position" },
            thumb = {
                if (expanded) Box(Modifier.size(4.dp, 16.dp)
                    .background(if (state.duration > 0) activeColor else inactiveColor, CircleShape))
                else Box(Modifier.size(0.dp))
            },
            track = {
                Canvas(Modifier.fillMaxWidth().height(22.dp)) {
                    val line = 2.dp.toPx()
                    val width = size.width * fraction
                    val rtl = layoutDirection == LayoutDirection.Rtl
                    if (expanded) {
                        val center = size.height / 2
                        drawLine(inactiveColor, Offset(0f, center), Offset(size.width, center), line, StrokeCap.Round)
                        if (width > 0f) {
                            fun screenX(x: Float) = if (rtl) size.width - x else x
                            val amplitude = 2.dp.toPx()
                            val period = 16.dp.toPx()
                            val phase = elapsed / 190f
                            val points = (width / 2.dp.toPx()).toInt().coerceAtLeast(1)
                            val wave = Path().apply {
                                moveTo(screenX(0f), center)
                                for (index in 1..points) {
                                    val x = width * index / points
                                    val edge = (minOf(x, width - x) / 5.dp.toPx()).coerceIn(0f, 1f)
                                    val y = center + edge * amplitude * sin(x / period * 6.283185f - phase)
                                    lineTo(screenX(x), y)
                                }
                            }
                            drawPath(wave, activeColor, style = Stroke(width = line, cap = StrokeCap.Round))
                        }
                    } else {
                        drawRect(inactiveColor, size = Size(size.width, line))
                        val start = if (rtl) size.width - width else 0f
                        drawRect(activeColor, Offset(start, 0f), Size(width, line))
                    }
                }
            },
        )
        if (expanded) {
            Row(controls, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(formatTime(elapsed), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(formatTime(state.duration), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(
                Modifier.widthIn(max = 290.dp).fillMaxWidth().padding(top = 8.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TransportButton("Previous track", R.drawable.symbol_skip_previous, onClick = { playback.previous() })
                PlayPause(state, playback, expanded = true)
                TransportButton("Next track", R.drawable.symbol_skip_next, state.hasNext, onClick = { playback.next() })
            }
            return@Column
        }
        BoxWithConstraints(Modifier.widthIn(max = 1140.dp).fillMaxWidth()) {
            val wide = maxWidth >= 600.dp
            val showPrevious = maxWidth >= 390.dp
            val timing = "${formatTime(elapsed)} / ${formatTime(state.duration)}"
            Row(
                Modifier.fillMaxWidth().padding(start = 14.dp, end = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Crossfade(
                    track,
                    Modifier.weight(1f).clickable(
                        onClickLabel = "Open Now Playing",
                        role = Role.Button,
                        onClick = onExpand,
                    ),
                    animationSpec = tween(260),
                    label = "Player bar track",
                ) { details ->
                    Row(horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
                        CoverArt(details, Modifier.size(42.dp), corner = 7)
                        Column(Modifier.weight(1f)) {
                            Text(details.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(details.artist, Modifier.weight(1f, fill = wide),
                                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (!wide) Text(timing, style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                            }
                        }
                    }
                }
                if (showPrevious) {
                    TransportButton("Previous track", R.drawable.symbol_skip_previous, onClick = { playback.previous() })
                }
                PlayPause(state, playback)
                TransportButton(
                    "Next track", R.drawable.symbol_skip_next, enabled = state.hasNext,
                    onClick = { playback.next() },
                )
                if (wide) {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                        Text(timing, style = MaterialTheme.typography.labelMedium)
                    }
                }
                QueueButton(onQueue)
            }
        }
    }
}

@Composable
fun CoverArt(track: Track, modifier: Modifier, corner: Int = 10, large: Boolean = false) {
    val source = remember(track.artworkUrl, large) {
        track.artworkUrl?.let { url ->
            val host = Uri.parse(url).host.orEmpty()
            if (large && (host.endsWith(".googleusercontent.com") || host.endsWith(".ggpht.com"))) {
                url.replace(Regex("=w[0-9]+-h[0-9]+"), "=w720-h720")
            } else {
                url
            }
        }
    }
    Box(modifier.clip(RoundedCornerShape(corner.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center) {
        WaveMark(Modifier.size(18.dp))
        AsyncImage(source, contentDescription = null, modifier = Modifier.matchParentSize(), contentScale = ContentScale.Crop)
    }
}

@Composable
internal fun rememberPosition(
    playback: PlaybackModel, videoId: String, playing: Boolean, revision: Int,
): State<Float> {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val position = remember(videoId) { mutableFloatStateOf(playback.position().toFloat()) }
    var appliedRevision by remember(videoId) { mutableStateOf(revision) }
    LaunchedEffect(playback, videoId, lifecycle, playing, revision) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val actual = playback.position().toFloat()
            if (appliedRevision != revision) {
                appliedRevision = revision
                position.floatValue = actual
            } else {
                position.floatValue = maxOf(position.floatValue, actual)
            }
            if (playing) {
                while (true) {
                    withFrameNanos {
                        position.floatValue = maxOf(position.floatValue, playback.position().toFloat())
                    }
                }
            }
        }
    }
    return position
}

@Composable
private fun QueueButton(onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(painterResource(R.drawable.symbol_queue_music), contentDescription = "Open queue")
    }
}

@Composable
private fun PlayerAction(icon: Int, label: String, selected: Boolean = false, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    IconButton(onClick = onClick) {
        Icon(painterResource(icon), contentDescription = label,
            tint = if (selected) colors.primary else colors.onSurface)
    }
}

@Composable
private fun PlayPause(state: PlaybackState, playback: PlaybackModel, expanded: Boolean = false) {
    val label = if (state.playRequested) "Pause" else "Play"
    val symbol = if (state.playRequested) R.drawable.symbol_pause else R.drawable.symbol_play_arrow
    val foreground = MaterialTheme.colorScheme.onSurface
    IconButton(
        onClick = playback::toggle,
        modifier = Modifier.size(if (expanded) 64.dp else 48.dp).semantics { contentDescription = label },
    ) {
        if (state.buffering && state.playRequested) {
            CircularProgressIndicator(Modifier.size(20.dp), color = foreground, strokeWidth = 2.dp)
        } else {
            Crossfade(symbol, animationSpec = tween(150), label = "Play and pause") { selected ->
                Icon(painterResource(selected), contentDescription = null,
                    modifier = Modifier.size(if (expanded) 36.dp else 25.dp), tint = foreground)
            }
        }
    }
}

@Composable
private fun TransportButton(
    label: String, icon: Int, enabled: Boolean = true, onClick: () -> Unit,
) {
    IconButton(onClick = onClick, enabled = enabled) {
        val color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else .35f)
        Icon(painterResource(icon), contentDescription = label, tint = color)
    }
}

private fun formatTime(milliseconds: Long): String {
    val seconds = milliseconds / 1000
    return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
}

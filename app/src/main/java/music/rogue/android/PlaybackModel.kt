package music.rogue.android

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.util.LruCache
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import music.rogue.core.Track
import music.rogue.core.LyricsProvider
import music.rogue.core.ProvidedLyrics
import music.rogue.core.resolveLyrics
import music.rogue.core.radioTracks
import music.rogue.core.SearchException
import java.util.concurrent.ExecutionException

data class PlaybackState(
    val queue: List<Track> = emptyList(),
    val autoplayIndices: Set<Int> = emptySet(),
    val autoplay: Boolean = false,
    val currentIndex: Int = -1,
    val ready: Boolean = false,
    val playing: Boolean = false,
    val playRequested: Boolean = false,
    val buffering: Boolean = false,
    val duration: Long = 0,
    val positionRevision: Int = 0,
    val error: Boolean = false,
    val hasNext: Boolean = false,
    val shuffle: Boolean = false,
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
) {
    val current: Track? get() = queue.getOrNull(currentIndex)
}

class PlaybackModel(application: Application) : AndroidViewModel(application) {
    private data class LyricsKey(val track: Track, val duration: Long, val settings: LyricsProviderSettings)

    private val lyricCache = LruCache<LyricsKey, ProvidedLyrics>(24)
    private val providers = LyricsProviderStore(application)
    private val playbackSettings = application.getSharedPreferences(PLAYBACK_SETTINGS, Context.MODE_PRIVATE)
    private val lyricTiming = application.getSharedPreferences("lyric_timing", Context.MODE_PRIVATE)
    internal val lyricsSettings = providers.state
    private val mutableState = MutableStateFlow(PlaybackState())
    val state = mutableState.asStateFlow()
    private val mutableSkippedTrack = MutableStateFlow<String?>(null)
    val skippedTrack = mutableSkippedTrack.asStateFlow()
    private var controller: MediaController? = null
    private var positionRevision = 0
    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (events.contains(Player.EVENT_POSITION_DISCONTINUITY)) positionRevision++
            refresh(player)
        }
    }
    private val connection = MediaController.Builder(
        application,
        SessionToken(application, ComponentName(application, PlaybackService::class.java)),
    ).setListener(object : MediaController.Listener {
        override fun onExtrasChanged(controller: MediaController, extras: Bundle) {
            mutableSkippedTrack.value = extras.getString(SKIPPED_TRACK)
        }

        override fun onDisconnected(controller: MediaController) {
            if (this@PlaybackModel.controller === controller) {
                this@PlaybackModel.controller = null
                mutableState.value = PlaybackState(error = true)
            }
        }
    }).buildAsync()

    init {
        connection.addListener({
            if (!connection.isCancelled) {
                try {
                    controller = connection.get().also {
                        it.addListener(listener)
                        refresh(it)
                    }
                } catch (_: ExecutionException) {
                    mutableState.value = PlaybackState(error = true)
                }
            }
        }, ContextCompat.getMainExecutor(application))
    }

    fun play(track: Track) {
        controller?.sendCustomCommand(PLAY_BROWSE_TRACK, track.toMediaItem().toBundle())
    }

    suspend fun loadRadio(seed: Track): List<Track> = withContext(Dispatchers.IO) {
        try {
            radioTracks(seed.videoId, sessionCookie())
        } catch (_: SearchException) {
            emptyList()
        }
    }

    fun enqueue(track: Track, next: Boolean) {
        val player = controller ?: return
        val count = player.mediaItemCount
        val firstUpcoming = (player.currentMediaItemIndex + 1).coerceAtMost(count)
        val index = if (next && count > 0) firstUpcoming else
            (firstUpcoming until count).firstOrNull { player.getMediaItemAt(it).isAutoplay } ?: count
        player.addMediaItem(index, track.toMediaItem())
        if (count == 0) player.prepare()
    }

    fun playCollection(tracks: List<Track>, index: Int) {
        val player = controller ?: return
        if (index !in tracks.indices) return
        player.setMediaItems(tracks.map { it.toMediaItem() }, index, 0L)
        start(player)
        refreshAutoplay(player, tracks[index].videoId)
    }

    fun playAt(index: Int) {
        val player = controller ?: return
        if (index !in 0 until player.mediaItemCount) return
        if (index != player.currentMediaItemIndex) player.seekToDefaultPosition(index)
        start(player)
    }

    fun removeAt(index: Int) {
        val player = controller ?: return
        if (index in 0 until player.mediaItemCount) player.removeMediaItem(index)
    }

    fun moveQueueItem(from: Int, to: Int) {
        val player = controller ?: return
        val range = 0 until player.mediaItemCount
        if (from in range && to in range && from != to) player.moveMediaItem(from, to)
    }

    fun toggle() {
        val player = controller ?: return
        if (player.playWhenReady && player.playbackState != Player.STATE_ENDED && player.playerError == null) {
            player.pause()
        } else {
            start(player)
        }
    }

    fun retry() {
        val player = controller ?: return
        val item = player.currentMediaItem ?: return
        if (player.playerError != null) {
            // Send the item back through the service's source selection after HLS failure.
            val index = player.currentMediaItemIndex
            val position = player.currentPosition
            player.replaceMediaItem(index, item)
            player.seekTo(index, position)
        }
        start(player)
    }

    fun dismissSkippedTrack() {
        mutableSkippedTrack.value = null
    }

    private fun refreshAutoplay(player: MediaController, id: String) {
        player.sendCustomCommand(REFRESH_AUTOPLAY, Bundle().apply { putString("video_id", id) })
    }

    fun next() = controller?.seekToNextMediaItem()
    fun previous() = controller?.seekToPrevious()
    fun toggleShuffle() {
        controller?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled }
    }
    fun cycleRepeat() {
        controller?.let { it.repeatMode = nextRepeatMode(it.repeatMode) }
    }

    fun setAutoplay(enabled: Boolean) {
        playbackSettings.edit().putBoolean(AUTOPLAY, enabled).apply()
        controller?.let(::refresh)
    }
    internal fun enableLyricsProvider(provider: LyricsProvider, enabled: Boolean) = providers.toggle(provider, enabled)
    internal fun moveLyricsProvider(provider: LyricsProvider, direction: Int) = providers.move(provider, direction)
    internal fun lyricDelay(videoId: String) = lyricTiming.getInt(videoId, 0)

    internal fun saveLyricDelay(videoId: String, delayMs: Int) {
        val edit = lyricTiming.edit()
        if (delayMs == 0) edit.remove(videoId) else edit.putInt(videoId, delayMs.coerceIn(-5_000, 5_000))
        edit.apply()
    }

    internal suspend fun lyrics(track: Track, duration: Long, settings: LyricsProviderSettings): ProvidedLyrics? =
        withContext(Dispatchers.IO) {
        val key = LyricsKey(track, duration, settings)
        lyricCache.get(key) ?: resolveLyrics(track, duration, settings.requested)
            ?.also { lyricCache.put(key, it) }
    }
    fun seek(position: Long) = controller?.seekTo(position)

    fun playFrom(position: Long) {
        val player = controller ?: return
        player.seekTo(position)
        start(player)
    }
    fun position(): Long = controller?.currentPosition?.coerceAtLeast(0) ?: 0

    private fun start(player: Player) {
        when (player.playbackState) {
            Player.STATE_IDLE -> player.prepare()
            Player.STATE_ENDED -> player.seekToDefaultPosition()
        }
        player.play()
    }

    private fun refresh(player: Player) {
        mutableState.value = PlaybackState(
            queue = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).toTrack() },
            autoplayIndices = (0 until player.mediaItemCount).filter { player.getMediaItemAt(it).isAutoplay }.toSet(),
            autoplay = playbackSettings.getBoolean(AUTOPLAY, false),
            currentIndex = player.currentMediaItemIndex,
            ready = true,
            playing = player.isPlaying,
            playRequested = player.playWhenReady && player.playbackState != Player.STATE_ENDED &&
                player.playerError == null,
            buffering = player.playbackState == Player.STATE_BUFFERING,
            duration = player.duration.coerceAtLeast(0),
            positionRevision = positionRevision,
            error = player.playerError != null,
            hasNext = player.hasNextMediaItem(),
            shuffle = player.shuffleModeEnabled,
            repeatMode = player.repeatMode,
        )
    }

    override fun onCleared() {
        controller?.removeListener(listener)
        MediaController.releaseFuture(connection)
    }
}

internal const val AUDIO_QUALITY = "audio_quality"

internal enum class AudioQuality(val title: String, val detail: String, val limit: Int = Int.MAX_VALUE) {
    AUTO("Auto", "Choose a bitrate based on connection speed"),
    SAVER("Data Saver", "Prefer up to 64 kbps", 64_000),
    HIGH("High", "Prefer up to 160 kbps", 160_000),
    HIGHEST("Highest Available", "Prefer the highest bitrate offered for each song"),
}

internal fun android.content.SharedPreferences.audioQuality(): AudioQuality {
    val stored = getString(AUDIO_QUALITY, null)
    return AudioQuality.entries.firstOrNull { it.name == stored } ?: AudioQuality.AUTO
}

internal const val PLAYBACK_SETTINGS = "playback"
internal const val AUTOPLAY = "autoplay"

internal val MediaItem.isAutoplay: Boolean get() = mediaMetadata.extras?.getBoolean(AUTOPLAY) == true

internal fun Track.toMediaItem(autoplay: Boolean = false): MediaItem {
    val metadata = MediaMetadata.Builder()
        .setTitle(title)
        .setArtist(artist)
        .setAlbumTitle(album)
        .setArtworkUri(artworkUrl?.let(Uri::parse))
        .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
        .setExtras(if (autoplay) Bundle().apply { putBoolean(AUTOPLAY, true) } else null)
        .build()
    return MediaItem.Builder().setMediaId(videoId).setMediaMetadata(metadata).build()
}

internal fun MediaItem.toTrack() = Track(
    videoId = mediaId,
    title = mediaMetadata.title?.toString().orEmpty(),
    artist = mediaMetadata.artist?.toString().orEmpty(),
    artworkUrl = mediaMetadata.artworkUri?.toString(),
    album = mediaMetadata.albumTitle?.toString(),
)

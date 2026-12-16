package music.rogue.android

import android.os.SystemClock
import java.io.InterruptedIOException
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock

import android.app.PendingIntent
import android.content.Intent
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.util.LruCache
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.CommandButton
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import music.rogue.core.PlaybackException as StreamException
import music.rogue.core.SearchException
import music.rogue.core.radioTracks
import music.rogue.core.resolveAudio
import music.rogue.core.AudioStream
import music.rogue.core.PlaybackSource
import java.io.IOException

@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private lateinit var session: MediaSession
    private lateinit var player: ExoPlayer
    private val urls = LruCache<Pair<String, AudioQuality>, AudioStream>(16)
    private val refusedUntil = LruCache<Pair<String, PlaybackSource>, Long>(64)
    private val bandwidth by lazy { DefaultBandwidthMeter.Builder(this).build() }
    private val playbackScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var autoplayRequest: Job? = null
    private var autoplaySeed: String? = null
    private var collectionSeed: String? = null
    private var recoveryRequest: Job? = null
    private var retriedSuggestion = false
    private var consecutiveSkips = 0
    private var taskRemoved = false
    private val playbackSettings by lazy { getSharedPreferences(PLAYBACK_SETTINGS, MODE_PRIVATE) }
    private val playbackSnapshot by lazy { PlaybackSnapshotStore(this) }
    private val settingsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == AUTOPLAY) refreshAutoplay()
        if (key == AUDIO_QUALITY) applyStreamQuality()
    }

    private fun applyStreamQuality() {
        val quality = playbackSettings.audioQuality()
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
            .setMaxAudioBitrate(quality.limit)
            .setForceHighestSupportedBitrate(quality == AudioQuality.HIGHEST)
            .build()
    }

    override fun onCreate() {
        super.onCreate()
        val http = DefaultDataSource.Factory(this, DefaultHttpDataSource.Factory())
        val dataSource = DataSource.Factory { AudioDataSource(http.createDataSource()) }
        val mediaSources = DefaultMediaSourceFactory(dataSource)
            .setLoadErrorHandlingPolicy(object : DefaultLoadErrorHandlingPolicy() {
                override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorInfo): Long {
                    val error = loadErrorInfo.exception
                    if (error is TrackUnavailable ||
                        (error is InvalidResponseCodeException && error.responseCode == 403)
                    ) return C.TIME_UNSET
                    return super.getRetryDelayMsFor(loadErrorInfo)
                }
            })
        val renderers = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ) = DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioProcessors(arrayOf(TeeAudioProcessor(BassEnvelope())))
                .build()
        }
        player = ExoPlayer.Builder(this, renderers)
            .setBandwidthMeter(bandwidth)
            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(
                DefaultLoadControl.DEFAULT_MIN_BUFFER_MS,
                DefaultLoadControl.DEFAULT_MAX_BUFFER_MS,
                1000,
                DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
            ).build())
            .setMediaSourceFactory(mediaSources)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        applyStreamQuality()
        player.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .build(),
            true,
        )
        player.setHandleAudioBecomingNoisy(true)
        val restored = playbackSnapshot.read()
        if (restored != null) {
            player.setMediaItems(restored.items.map { it.resolveTrackUri() }, restored.index, restored.position)
        }
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                recoveryRequest?.cancel()
                retriedSuggestion = false
                // Seeking to a new item after a source error leaves ExoPlayer idle.
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK &&
                    mediaItem != null && player.playerError != null
                ) {
                    player.prepare()
                }
                when {
                    mediaItem != null && mediaItem.mediaId == collectionSeed -> {
                        collectionSeed = null
                        refreshAutoplay()
                    }
                    reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO -> refreshAutoplay(keepSuggestions = true)
                    mediaItem?.mediaId != autoplaySeed -> autoplayRequest?.cancel()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val item = player.currentMediaItem ?: return
                AudioQuality.entries.forEach { urls.remove(item.mediaId to it) }
                val failures = generateSequence<Throwable>(error) { it.cause }
                if (!isDeviceTrack(item.mediaId) && item.localConfiguration?.mimeType != MimeTypes.APPLICATION_M3U8 &&
                    failures.any { it is TrackUnavailable || (it is InvalidResponseCodeException && it.responseCode == 403) }
                ) {
                    val index = player.currentMediaItemIndex
                    val position = player.currentPosition
                    val fallback = item.buildUpon().setMimeType(MimeTypes.APPLICATION_M3U8)
                        .setUri(Uri.Builder().scheme(TRACK_SCHEME).authority("hls").appendPath(item.mediaId).build())
                        .build()
                    Log.i("RoguePlayback", "Trying HLS at positionMs=$position")
                    player.replaceMediaItem(index, fallback)
                    player.seekTo(index, position)
                    player.prepare()
                    return
                }
                if (player.playWhenReady && (item.isAutoplay || error.errorCode in 2000..2999)) {
                    recoverTrack(item, error)
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) {
                    consecutiveSkips = 0
                }
            }

            override fun onEvents(player: Player, events: Player.Events) {
                if (taskRemoved) return
                val queueChanged = events.contains(Player.EVENT_TIMELINE_CHANGED)
                if (queueChanged || events.containsAny(
                        Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_POSITION_DISCONTINUITY,
                        Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_IS_PLAYING_CHANGED,
                    )
                ) playbackSnapshot.save(player, includeQueue = queueChanged)
            }

            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                session.setMediaButtonPreferences(notificationButtons())
                refreshAutoplay()
            }

            override fun onRepeatModeChanged(repeatMode: Int) {
                session.setMediaButtonPreferences(notificationButtons())
                refreshAutoplay()
            }
        })
        val nowPlaying = Intent(this, MainActivity::class.java)
            .setAction(MainActivity.ACTION_SHOW_PLAYER)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val sessionActivity = PendingIntent.getActivity(
            this, 0, nowPlaying, PendingIntent.FLAG_IMMUTABLE,
        )
        session = MediaSession.Builder(this, player)
            .setSessionActivity(sessionActivity)
            .setCallback(PlaybackCommands())
            .setMediaButtonPreferences(notificationButtons())
            .build()
        playbackSettings.registerOnSharedPreferenceChangeListener(settingsListener)
        if (restored != null) player.prepare()
        playbackScope.launch {
            while (isActive) {
                delay(3_000)
                if (!taskRemoved && player.isPlaying) playbackSnapshot.save(player, includeQueue = false)
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        session.takeIf { controllerInfo.packageName == packageName || controllerInfo.isTrusted }

    override fun onTaskRemoved(rootIntent: Intent?) {
        taskRemoved = true
        autoplayRequest?.cancel()
        recoveryRequest?.cancel()
        playbackSnapshot.save(player, includeQueue = true, flush = true)
        player.pause()
        player.clearMediaItems()
        pauseAllPlayersAndStopSelf()
    }

    private fun notificationButtons(): List<CommandButton> {
        val shuffle = player.shuffleModeEnabled
        val (repeatIcon, repeatLabel) = when (player.repeatMode) {
            Player.REPEAT_MODE_ALL -> CommandButton.ICON_REPEAT_ALL to "Repeat all"
            Player.REPEAT_MODE_ONE -> CommandButton.ICON_REPEAT_ONE to "Repeat one"
            else -> CommandButton.ICON_REPEAT_OFF to "Repeat off"
        }
        return listOf(
            CommandButton.Builder(if (shuffle) CommandButton.ICON_SHUFFLE_ON else CommandButton.ICON_SHUFFLE_OFF)
                .setDisplayName(if (shuffle) "Shuffle on" else "Shuffle off")
                .setSessionCommand(SHUFFLE)
                .setSlots(CommandButton.SLOT_BACK_SECONDARY, CommandButton.SLOT_OVERFLOW)
                .build(),
            CommandButton.Builder(repeatIcon)
                .setDisplayName(repeatLabel)
                .setSessionCommand(REPEAT)
                .setSlots(CommandButton.SLOT_FORWARD_SECONDARY, CommandButton.SLOT_OVERFLOW)
                .build(),
        )
    }

    override fun onDestroy() {
        if (!taskRemoved) playbackSnapshot.save(player, includeQueue = true, flush = true)
        playbackSettings.unregisterOnSharedPreferenceChangeListener(settingsListener)
        playbackScope.cancel()
        session.release()
        player.release()
        PlaybackEnergy.level.value = 0f
        super.onDestroy()
    }

    private fun recoverTrack(item: MediaItem, failure: PlaybackException) {
        recoveryRequest?.cancel()
        recoveryRequest = playbackScope.launch {
            delay(550)
            if (player.currentMediaItem != item || player.playerError !== failure || !player.playWhenReady) return@launch
            val sourceExhausted = generateSequence(failure as Throwable?) { it.cause }.any {
                it is TrackUnavailable || (it is InvalidResponseCodeException && it.responseCode == 403)
            }
            if (!retriedSuggestion && !sourceExhausted) {
                retriedSuggestion = true
                Log.i("RoguePlayback", "Retrying playback after a load failure")
                player.prepare()
            } else if (item.isAutoplay && consecutiveSkips < 3 && player.hasNextMediaItem() &&
                player.repeatMode != Player.REPEAT_MODE_ONE &&
                failure.errorCode != PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED &&
                failure.errorCode != PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT &&
                generateSequence(failure as Throwable?) { it.cause }.none { it is StreamException.Connection }
            ) {
                consecutiveSkips++
                Log.i("RoguePlayback", "Skipping an unavailable Autoplay track")
                session.setSessionExtras(Bundle().apply { putString(SKIPPED_TRACK, item.mediaMetadata.title?.toString()) })
                player.seekToNextMediaItem()
                player.prepare()
            } else if (sourceExhausted) {
                Log.i("RoguePlayback", "Playback sources exhausted; stopping automatic retries")
            }
        }
    }

    private fun clearUpcomingAutoplay() {
        for (index in player.mediaItemCount - 1 downTo player.currentMediaItemIndex + 1) {
            if (player.getMediaItemAt(index).isAutoplay) player.removeMediaItem(index)
        }
    }

    private fun refreshAutoplay(keepSuggestions: Boolean = false) {
        autoplayRequest?.cancel()
        val seed = player.currentMediaItem
        autoplaySeed = seed?.mediaId
        autoplayRequest = playbackScope.launch {
            if (player.currentMediaItem != seed) return@launch
            if (!keepSuggestions) clearUpcomingAutoplay()
            if (!playbackSettings.getBoolean(AUTOPLAY, false) || player.shuffleModeEnabled ||
                player.repeatMode != Player.REPEAT_MODE_OFF
            ) return@launch
            if (seed == null || isDeviceTrack(seed.mediaId)) return@launch
            val cookie = sessionCookie()
            val tracks = try {
                withContext(Dispatchers.IO) { radioTracks(seed.mediaId, cookie) }
            } catch (_: SearchException) {
                Log.w("RoguePlayback", "YouTube Music radio was unavailable")
                return@launch
            }
            if (player.currentMediaItem != seed || cookie != sessionCookie()) return@launch
            val queued = (0 until player.mediaItemCount).mapNotNull { index ->
                val item = player.getMediaItemAt(index)
                item.mediaId.takeIf { index <= player.currentMediaItemIndex || !item.isAutoplay }
            }.toHashSet()
            val items = tracks.asSequence().filter { queued.add(it.videoId) }.take(12)
                .map { it.toMediaItem(autoplay = true).resolveTrackUri() }
                .toList()
            if (items.isEmpty()) return@launch
            clearUpcomingAutoplay()
            val firstSuggestion = player.mediaItemCount
            val resume = player.playbackState == Player.STATE_ENDED && player.playWhenReady
            player.addMediaItems(items)
            if (resume) player.seekToDefaultPosition(firstSuggestion)
            if (seed.isAutoplay && retriedSuggestion && player.playWhenReady) {
                player.playerError?.let { recoverTrack(seed, it) }
            }
        }
    }

    private fun MediaItem.resolveTrackUri(): MediaItem = buildUpon()
        .setMimeType(null)
        .setUri(Uri.Builder().scheme(TRACK_SCHEME).authority(if (isDeviceTrack(mediaId)) "device" else "track").appendPath(mediaId).build())
        .build()

    private fun playBrowseTrack(item: MediaItem) {
        collectionSeed = null
        val existing = (0 until player.mediaItemCount).firstOrNull { player.getMediaItemAt(it).mediaId == item.mediaId }
        if (existing != null) {
            val queued = player.getMediaItemAt(existing)
            if (queued.isAutoplay) {
                val metadata = queued.mediaMetadata.buildUpon().setExtras(null).build()
                player.replaceMediaItem(existing, queued.buildUpon().setMediaMetadata(metadata).build())
            }
            if (existing != player.currentMediaItemIndex) player.seekToDefaultPosition(existing)
        } else if (player.mediaItemCount == 0) {
            player.setMediaItem(item.resolveTrackUri())
        } else {
            val index = player.currentMediaItemIndex + 1
            player.addMediaItem(index, item.resolveTrackUri())
            player.seekToDefaultPosition(index)
        }
        when (player.playbackState) {
            Player.STATE_IDLE -> player.prepare()
            Player.STATE_ENDED -> player.seekToDefaultPosition()
        }
        player.play()
        refreshAutoplay()
    }

    private val resolutionLock = ReentrantLock()
    private val loadSequence = AtomicLong()

    private inner class AudioDataSource(private val upstream: DataSource) : DataSource by upstream {
        private var selected: AudioStream? = null
        private var selectedQuality: AudioQuality? = null
        private var loadId = 0L

        // Media3 interrupts the loader on a skip, but native resolution can finish later.
        private fun checkLoadActive() {
            if (Thread.currentThread().isInterrupted) {
                Log.d("RoguePlayback", "load=$loadId discarded cancelled response")
                throw InterruptedIOException("Audio load cancelled")
            }
        }

        private fun resolveActive(id: String, source: PlaybackSource): List<AudioStream> {
            val queued = SystemClock.elapsedRealtime()
            try {
                resolutionLock.lockInterruptibly()
            } catch (error: InterruptedException) {
                Thread.currentThread().interrupt()
                Log.d("RoguePlayback", "load=$loadId cancelled while waiting")
                throw InterruptedIOException("Audio resolution cancelled")
            }
            try {
                checkLoadActive()
                val start = SystemClock.elapsedRealtime()
                Log.d("RoguePlayback", "load=$loadId resolving $source waitMs=${start - queued}")
                try {
                    return resolveStreams(id, source)
                } finally {
                    Log.d("RoguePlayback", "load=$loadId finished $source resolveMs=${SystemClock.elapsedRealtime() - start}")
                    checkLoadActive()
                }
            } finally {
                resolutionLock.unlock()
            }
        }

        override fun open(dataSpec: DataSpec): Long {
            loadId = loadSequence.incrementAndGet()
            val host = dataSpec.uri.host
            if (dataSpec.uri.scheme == TRACK_SCHEME && host == "device") {
                val localId = dataSpec.uri.lastPathSegment ?: throw IOException("Missing device track")
                if (!isDeviceTrack(localId)) throw IOException("Invalid device track")
                return upstream.open(dataSpec.withUri(deviceAudioUri(localId)))
            }
            if (dataSpec.uri.scheme == "https" &&
                (host?.endsWith(".googlevideo.com") == true || host == "manifest.google.com")
            ) {
                checkLoadActive()
                return upstream.open(dataSpec)
            }
            val id = dataSpec.uri.lastPathSegment
            if (dataSpec.uri.scheme == TRACK_SCHEME && host == "hls" && id != null) {
                val manifest = resolveActive(id, PlaybackSource.HLS).firstOrNull()
                if (manifest == null) {
                    Log.i("RoguePlayback", "load=$loadId HLS manifest unavailable")
                    throw TrackUnavailable()
                }
                checkLoadActive()
                val length = upstream.open(dataSpec.withUri(Uri.parse(manifest.url)))
                Log.i("RoguePlayback", "load=$loadId HLS manifest opened")
                return length
            }
            if (dataSpec.uri.scheme != TRACK_SCHEME || dataSpec.uri.host != "track" || id == null) {
                throw IOException("Unsupported media item.")
            }
            val pinned = selected
            val quality = selectedQuality ?: playbackSettings.audioQuality()
            val rejected = mutableSetOf<String>()
            var failure: InvalidResponseCodeException? = null
            fun tryStream(stream: AudioStream): Long? {
                checkLoadActive()
                val start = SystemClock.elapsedRealtime()
                return try {
                    val length = upstream.open(dataSpec.withUri(Uri.parse(stream.url)))
                    checkLoadActive()
                    selected = stream
                    selectedQuality = quality
                    refusedUntil.remove(id to stream.source)
                    urls.put(id to quality, stream)
                    Log.d("RoguePlayback", "load=$loadId opened quality=$quality bps=${stream.bitrateBps} format=${stream.itag} openMs=${SystemClock.elapsedRealtime() - start}")
                    length
                } catch (error: InvalidResponseCodeException) {
                    Log.i("RoguePlayback", "load=$loadId HTTP ${error.responseCode} format=${stream.itag} openMs=${SystemClock.elapsedRealtime() - start}")
                    if (error.responseCode != 403) throw error
                    upstream.close()
                    checkLoadActive()
                    rejected.add(stream.url)
                    failure = error
                    val body = error.responseBody
                    val text = body.decodeToString(endIndex = minOf(body.size, 8192))
                    val signals = listOf(
                        "expired", "signature", "token", "forbidden", "access denied",
                        "not available", "bot", "sign in", "request blocked",
                    ).filter { text.contains(it, ignoreCase = true) }
                    val contentType = error.headerFields.entries
                        .firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
                        ?.value?.firstOrNull()
                    Log.i("RoguePlayback", "Audio server rejected ${stream.source} format ${stream.itag}" +
                        " (HTTP ${error.responseCode}, body=${body.size} bytes, type=$contentType, signals=$signals)")
                    null
                }
            }
            val cached = selected ?: urls.get(id to quality)
            val now = System.currentTimeMillis() / 1000L
            // Keep headroom for startup bursts and competing traffic.
            val budget = if (quality == AudioQuality.AUTO) bandwidth.bitrateEstimate / 2
                else quality.limit.toLong()
            val expires = cached?.let { Uri.parse(it.url).getQueryParameter("expire")?.toLongOrNull() }
            if (cached != null && (expires ?: 0L) <= now + 60) {
                Log.d("RoguePlayback", "load=$loadId refreshing URL expirySeconds=${expires?.minus(now)}")
            }
            if (cached != null &&
                (pinned != null || cached.bitrateBps.toLong() in 1..budget) &&
                (expires ?: 0L) > now + 60
            ) {
                tryStream(cached)?.let { return it }
            }
            // A loaded extractor's byte offsets belong to its original source and format.
            val sources = if (pinned == null) listOf(PlaybackSource.PLAYER, PlaybackSource.WATCH_PAGE)
                else listOf(pinned.source)
            for (source in sources) {
                val key = id to source
                if (pinned == null && (refusedUntil.get(key) ?: 0L) > SystemClock.elapsedRealtime()) {
                    Log.i("RoguePlayback", "load=$loadId skipping recently refused $source")
                    continue
                }
                val rejectedBeforeSource = rejected.size
                for (attempt in 0..1) {
                    val streams = resolveActive(id, source)
                    val ranked = if (pinned == null) rankStreams(streams, budget) else streams
                    val prior = rejected.size
                    for (stream in ranked.asSequence()
                        .filter { it.url !in rejected && (pinned == null || pinned.itag == it.itag) }
                        .take(4)) {
                        tryStream(stream)?.let { return it }
                    }
                    if (prior == rejected.size) break
                    if (attempt == 0) Log.i("RoguePlayback", "load=$loadId refreshing $source at byte=${dataSpec.position}")
                }
                checkLoadActive()
                if (rejected.size > rejectedBeforeSource) {
                    refusedUntil.put(key, SystemClock.elapsedRealtime() + 30_000L)
                }
                Log.i("RoguePlayback", "No playable audio from $source")
            }
            throw failure ?: TrackUnavailable()
        }
    }

    private fun rankStreams(streams: List<AudioStream>, budget: Long): List<AudioStream> {
        val (known, unknown) = streams.partition { it.bitrateBps > 0UL }
        val (withinBudget, overBudget) = known.partition { it.bitrateBps.toLong() <= budget }
        return withinBudget.sortedByDescending { it.bitrateBps } +
            overBudget.sortedBy { it.bitrateBps } + unknown
    }

    private fun resolveStreams(id: String, source: PlaybackSource): List<AudioStream> =
        try {
            resolveAudio(id, source)
        } catch (error: StreamException) {
            if (error is StreamException.Unavailable) emptyList()
            else throw IOException("Couldn't load audio for this track.", error)
        }

    private inner class PlaybackCommands : MediaSession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            val ownApp = controller.packageName == packageName
            if (!ownApp && !controller.isTrusted) return MediaSession.ConnectionResult.reject()
            val playerCommands = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
            if (!ownApp) {
                playerCommands.remove(Player.COMMAND_CHANGE_MEDIA_ITEMS)
                    .remove(Player.COMMAND_SET_MEDIA_ITEM)
            }
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailablePlayerCommands(playerCommands.build())
                .setAvailableSessionCommands(MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
                    .buildUpon().add(SHUFFLE).add(REPEAT).apply {
                        if (ownApp) add(REFRESH_AUTOPLAY).add(PLAY_BROWSE_TRACK)
                    }.build())
                .build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            when (customCommand) {
                SHUFFLE -> player.shuffleModeEnabled = !player.shuffleModeEnabled
                REPEAT -> player.repeatMode = nextRepeatMode(player.repeatMode)
                REFRESH_AUTOPLAY, PLAY_BROWSE_TRACK -> {
                    if (controller.packageName != packageName) {
                        return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_PERMISSION_DENIED))
                    }
                    if (customCommand == PLAY_BROWSE_TRACK) {
                        val item = MediaItem.fromBundle(args)
                        if (!isPlayableId(item.mediaId)) {
                            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_BAD_VALUE))
                        }
                        playBrowseTrack(item)
                    } else {
                        val id = args.getString("video_id") ?: return Futures.immediateFuture(
                            SessionResult(SessionResult.RESULT_ERROR_BAD_VALUE),
                        )
                        collectionSeed = id.takeUnless { player.currentMediaItem?.mediaId == it }
                        if (collectionSeed == null) refreshAutoplay()
                    }
                }
                else -> return super.onCustomCommand(session, controller, customCommand, args)
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> {
            if (controller.packageName != packageName || mediaItems.any { !isPlayableId(it.mediaId) }) {
                return Futures.immediateFailedFuture(IllegalArgumentException("Unknown media item."))
            }
            return Futures.immediateFuture(mediaItems.mapTo(mutableListOf()) { item ->
                item.resolveTrackUri()
            })
        }
    }

    private companion object {
        const val TRACK_SCHEME = "rogue"
        val SHUFFLE = SessionCommand("music.rogue.android.SHUFFLE", Bundle.EMPTY)
        val REPEAT = SessionCommand("music.rogue.android.REPEAT", Bundle.EMPTY)
    }
}

internal val REFRESH_AUTOPLAY = SessionCommand("music.rogue.android.REFRESH_AUTOPLAY", Bundle.EMPTY)
internal val PLAY_BROWSE_TRACK = SessionCommand("music.rogue.android.PLAY_BROWSE_TRACK", Bundle.EMPTY)
internal const val SKIPPED_TRACK = "skipped_track"
private class TrackUnavailable : IOException("YouTube did not provide audio for this track")

internal fun nextRepeatMode(mode: Int): Int = when (mode) {
    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
    Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
    else -> Player.REPEAT_MODE_OFF
}

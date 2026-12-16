package music.rogue.android

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import music.rogue.core.Track
import music.rogue.core.searchTracks
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import music.rogue.core.musicFingerprint
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

private const val RATE = 16000
private val recognitionClient by lazy {
    OkHttpClient.Builder().callTimeout(8, TimeUnit.SECONDS).build()
}
@Volatile private var retryAfter = 0L
private data class Match(val title: String, val artist: String)
private class RateLimited : IOException()

private suspend fun identify(samples: ByteArray): Match? {
    val fingerprint = musicFingerprint(samples) ?: return null
    currentCoroutineContext().ensureActive()
    val now = System.currentTimeMillis()
    val signature = JSONObject().put("samplems", samples.size / 32)
        .put("timestamp", now).put("uri", fingerprint)
    val body = JSONObject().put("signature", signature).put("timestamp", now)
        .put("timezone", "UTC").toString()
    val path = "${UUID.randomUUID().toString().uppercase()}/${UUID.randomUUID()}"
    val request = Request.Builder()
        .url("https://amp.shazam.com/discovery/v5/en/US/android/-/tag/$path?sync=true&webv3=true&sampling=true&shazamapiversion=v3")
        .header("Content-Language", "en_US")
        .post(body.toRequestBody("application/json".toMediaType()))
        .build()
    val call = recognitionClient.newCall(request)
    return suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: IOException) {
                continuation.resumeWith(Result.failure(e))
            }
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                continuation.resumeWith(runCatching {
                    response.use {
                        if (it.code == 429) {
                            val seconds = it.header("Retry-After")?.toLongOrNull() ?: 60L
                            retryAfter = SystemClock.elapsedRealtime() + seconds.coerceIn(1, 3600) * 1000
                            throw RateLimited()
                        }
                        if (!it.isSuccessful) throw IOException("Recognition unavailable")
                        val track = JSONObject(it.body!!.string()).optJSONObject("track")
                        track?.let { song -> Match(song.getString("title"), song.optString("subtitle")) }
                    }
                })
            }
        })
    }
}

// The recorder lives only for this foreground session. Keep at most one pending snapshot.
@SuppressLint("MissingPermission")
private suspend fun listen(onProgress: (Float) -> Unit): Match? = coroutineScope {
    if (SystemClock.elapsedRealtime() < retryAfter) throw RateLimited()
    val snapshots = Channel<ByteArray>(Channel.CONFLATED)
    val capture = launch(Dispatchers.IO) {
        val channel = AudioFormat.CHANNEL_IN_MONO
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val buffer = AudioRecord.getMinBufferSize(RATE, channel, encoding)
        check(buffer > 0)
        val recorder = AudioRecord(MediaRecorder.AudioSource.MIC, RATE, channel, encoding, maxOf(buffer, RATE))
        try {
            recorder.startRecording()
            check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            val audio = ByteArray(12 * RATE * 2)
            var offset = 0
            for (seconds in listOf(4, 8, 12)) {
                val end = seconds * RATE * 2
                while (offset < end) {
                    ensureActive()
                    val count = recorder.read(audio, offset, minOf(3200, end - offset))
                    check(count > 0)
                    offset += count
                    onProgress(offset.toFloat() / audio.size)
                }
                snapshots.send(audio.copyOf(offset))
            }
        } finally {
            recorder.release()
            snapshots.close()
        }
    }
    try {
        for (audio in snapshots) {
            val match = withContext(Dispatchers.Default) { identify(audio) }
            if (match != null) return@coroutineScope match
        }
        null
    } finally {
        capture.cancel()
        snapshots.cancel()
    }
}

@Composable
internal fun SongRecognitionButton(onOpen: () -> Unit, ready: Boolean, onPlay: (Track) -> Unit) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<Match?>(null) }
    var progress by remember { mutableFloatStateOf(0f) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (open && granted) running = true
        if (!granted) message = "Allow microphone access to identify nearby music."
    }
    IconButton(onClick = {
        onOpen()
        open = true
        message = null
        result = null
    }) { Icon(painterResource(R.drawable.symbol_mic), "Identify a song") }
    if (!open) return
    fun close() {
        running = false
        open = false
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { close() }
    if (running) LaunchedEffect(Unit) {
        progress = 0f
        try {
            result = listen { progress = it }
            if (result == null) message = "No match. Try moving closer to the music."
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RateLimited) {
            message = "Too many requests. Wait a little and try again."
        } catch (_: IOException) {
            message = "Couldn’t reach Shazam. Check your connection and try again."
        } catch (_: Exception) {
            message = "Couldn’t identify the song. Check microphone access and try again."
        }
        running = false
    }
    val match = result
    if (match != null) {
        RecognizedSong(match, ready, ::close, onPlay)
        return
    }
    val title = when {
        running && progress >= 1f -> "Finding a match…"
        running -> "Listening…"
        else -> "Identify a song"
    }
    MusicSheet(title, ::close) {
        if (running) {
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            RecognitionAction("Cancel", onClick = ::close)
        } else {
            Text(message ?: "Listen for up to 12 seconds. Rogue sends an audio fingerprint to Shazam and keeps no recording.")
            RecognitionAction(if (message == null) "Start listening" else "Try again") {
                if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    running = true
                } else permission.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }
}

@Composable
private fun RecognitionAction(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.padding(top = 16.dp).fillMaxWidth().heightIn(min = 48.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = .32f)),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
    ) { Text(label) }
}

private fun normalized(text: String) = text.lowercase().filter { it.isLetterOrDigit() }

private fun findSong(match: Match): Track? {
    val tracks = searchTracks("${match.title} ${match.artist}".trim())
    val title = normalized(match.title)
    val artist = normalized(match.artist)
    if (title.isEmpty()) return null
    val candidates = tracks.filter { track ->
        val credit = normalized(track.artist)
        artist.isEmpty() || (credit.isNotEmpty() && (artist.contains(credit) || credit.contains(artist)))
    }
    return candidates.firstOrNull { normalized(it.title) == title }
        ?: candidates.firstOrNull { normalized(it.title.substringBefore('(')) == title }
}

@Composable
private fun RecognizedSong(match: Match, ready: Boolean, close: () -> Unit, onPlay: (Track) -> Unit) {
    var song by remember(match) { mutableStateOf<Track?>(null) }
    var failure by remember(match) { mutableStateOf<String?>(null) }
    var attempt by remember(match) { mutableIntStateOf(0) }
    LaunchedEffect(match, attempt) {
        failure = null
        try {
            song = withContext(Dispatchers.IO) { findSong(match) }
            if (song == null) failure = "No matching song found on YouTube Music."
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failure = "Couldn’t load the song from YouTube Music."
        }
    }
    MusicSheet("Song identified", close) {
        val track = song
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            if (track != null) CoverArt(track, Modifier.size(104.dp), corner = 14, large = true)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(track?.title ?: match.title, style = MaterialTheme.typography.titleLarge)
                Text(track?.artist ?: match.artist, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        when {
            track != null -> RecognitionAction("Play", enabled = ready) {
                close()
                onPlay(track)
            }
            failure != null -> {
                Text(failure.orEmpty(), Modifier.padding(top = 12.dp))
                RecognitionAction("Try again") { attempt++ }
            }
            else -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 16.dp))
        }
    }
}

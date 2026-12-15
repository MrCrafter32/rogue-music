package music.rogue.android

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import music.rogue.core.Track
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal data class PlaybackSnapshot(
    val items: List<MediaItem>,
    val index: Int,
    val position: Long,
)

internal class PlaybackSnapshotStore(context: Context) {
    private val prefs = context.getSharedPreferences("playback_snapshot", Context.MODE_PRIVATE)
    private var savedQueue = prefs.getString("queue", null)

    fun read(): PlaybackSnapshot? = try {
        val queue = JSONArray(savedQueue ?: "[]")
        val index = prefs.getInt("index", 0)
        if (index !in 0 until queue.length()) {
            null
        } else {
            val items = (0 until queue.length()).map { entry ->
                val item = queue.getJSONObject(entry)
                val track = Track(
                    videoId = item.getString("id"),
                    title = item.getString("title"),
                    artist = item.optString("artist"),
                    artworkUrl = item.optString("artwork").takeIf { it.startsWith("https://") },
                    album = item.optString("album").takeIf { it.isNotEmpty() },
                )
                require(VIDEO_ID.matches(track.videoId))
                track.toMediaItem(item.optBoolean("autoplay"))
            }
            PlaybackSnapshot(items, index, prefs.getLong("position", 0).coerceAtLeast(0))
        }
    } catch (_: JSONException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    fun save(player: Player, includeQueue: Boolean, flush: Boolean = false) {
        if (includeQueue) {
            savedQueue = JSONArray().apply {
                for (index in 0 until player.mediaItemCount) {
                    val item = player.getMediaItemAt(index)
                    val track = item.toTrack()
                    put(JSONObject().apply {
                        put("id", track.videoId)
                        put("title", track.title)
                        put("artist", track.artist)
                        put("artwork", track.artworkUrl)
                        put("album", track.album)
                        put("autoplay", item.isAutoplay)
                    })
                }
            }.toString()
        }
        val edit = prefs.edit()
            .putInt("index", player.currentMediaItemIndex)
            .putLong("position", player.currentPosition.coerceAtLeast(0))
        if (includeQueue) edit.putString("queue", savedQueue)
        if (flush) edit.commit() else edit.apply()
    }
}

internal val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")

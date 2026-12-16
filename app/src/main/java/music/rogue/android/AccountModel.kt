package music.rogue.android

import android.app.Application
import android.content.Context
import android.webkit.CookieManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import music.rogue.core.AccountCollection
import music.rogue.core.AccountException
import music.rogue.core.AccountProfile
import music.rogue.core.accountProfile
import music.rogue.core.MusicSection
import music.rogue.core.PlaylistChange
import music.rogue.core.accountEditPlaylist
import music.rogue.core.accountLikeSong
import music.rogue.core.accountMusicBrowse
import music.rogue.core.accountPlaylistTargets
import music.rogue.core.publicMusicBrowse

internal const val YOUTUBE_MUSIC_ORIGIN = "https://music.youtube.com"
internal const val GLOBAL_CHART_ID = "VLPL4fGSI1pDJn5kI81J1fYWK5eZRl1zJ5kM"

enum class LibraryKind(val title: String, val browseId: String) {
    LIKES("Liked songs", "VLLM"),
    PLAYLISTS("Playlists", "FEmusic_liked_playlists"),
    ALBUMS("Albums", "FEmusic_liked_albums"),
    HISTORY("History", "FEmusic_history"),
}

data class AccountState(
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val disconnecting: Boolean = false,
    val profile: AccountProfile? = null,
    val profileFailed: Boolean = false,
    val message: String? = null,
)

data class MusicList(
    val sections: List<MusicSection> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
    val next: String? = null,
    val artworkUrl: String? = null,
    val editable: Boolean = false,
    val visitorData: String? = null,
    val usedPages: Set<String> = emptySet(),
    val reportedTrackCount: UInt? = null,
)

class AccountModel(application: Application) : AndroidViewModel(application) {
    private val prefs = application.getSharedPreferences("youtube_music_connection", Context.MODE_PRIVATE)
    private var sessionGeneration = 0
    private var check: Job? = null
    private var collectionRequest: Job? = null
    private val mutableStatus = MutableStateFlow(AccountState())
    val status = mutableStatus.asStateFlow()
    private val mutableHome = MutableStateFlow(MusicList())
    val home = mutableHome.asStateFlow()
    private val mutableExplore = MutableStateFlow(MusicList())
    val explore = mutableExplore.asStateFlow()
    private val mutableCharts = MutableStateFlow(MusicList())
    val charts = mutableCharts.asStateFlow()

    fun loadCharts() {
        load(mutableCharts, GLOBAL_CHART_ID, more = false, allowGuest = true, publicFeed = true)
    }

    fun loadExplore(more: Boolean = false) {
        load(mutableExplore, "FEmusic_explore", more, allowGuest = true, publicFeed = true)
    }
    private val libraryPages = LibraryKind.entries.associateWith { MutableStateFlow(MusicList()) }
    private val mutableCollection = MutableStateFlow<AccountCollection?>(null)
    val collection = mutableCollection.asStateFlow()
    private val mutableDetail = MutableStateFlow(MusicList())
    val detail = mutableDetail.asStateFlow()

    init {
        if (prefs.getBoolean("connected", false)) checkSession(restoring = true)
    }

    fun checkSession(restoring: Boolean = false) {
        if (status.value.connected || status.value.disconnecting || status.value.connecting) return
        val cookie = sessionCookie()
        if (cookie == null) {
            if (restoring) prefs.edit().remove("connected").apply()
            return
        }
        val generation = sessionGeneration
        mutableStatus.value = AccountState(connecting = true)
        check = viewModelScope.launch {
            try {
                val page = withContext(Dispatchers.IO) { accountMusicBrowse(cookie, HOME_ID, null, null) }
                if (generation != sessionGeneration) return@launch
                CookieManager.getInstance().flush()
                prefs.edit().putBoolean("connected", true).apply()
                mutableHome.value = MusicList(sections = page.sections, next = page.nextPage)
                mutableStatus.value = AccountState(connected = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: AccountException) {
                if (generation != sessionGeneration) return@launch
                if (error is AccountException.Unauthorized) prefs.edit().remove("connected").apply()
                mutableStatus.value = AccountState(message = accountError(error))
            }
        }
    }

    suspend fun loadProfile() {
        if (!status.value.connected || status.value.profile != null) return
        val generation = sessionGeneration
        val cookie = sessionCookie() ?: return
        mutableStatus.value = status.value.copy(profileFailed = false)
        val profile = try {
            withContext(Dispatchers.IO) { accountProfile(cookie) }
        } catch (_: AccountException) {
            null
        }
        if (generation == sessionGeneration && status.value.connected) {
            mutableStatus.value = status.value.copy(profile = profile, profileFailed = profile == null)
        }
    }

    fun cancelSignIn() {
        sessionGeneration++
        check?.cancel()
        if (!status.value.connected) mutableStatus.value = AccountState()
    }

    fun disconnect() {
        clearAccount()
        mutableStatus.value = AccountState(disconnecting = true)
        CookieManager.getInstance().removeAllCookies {
            CookieManager.getInstance().flush()
            mutableStatus.value = AccountState()
        }
    }

    fun loadHome(more: Boolean = false) {
        load(mutableHome, HOME_ID, more)
    }

    fun library(kind: LibraryKind) = libraryPages.getValue(kind).asStateFlow()

    fun loadLibrary(kind: LibraryKind, more: Boolean = false) {
        load(libraryPages.getValue(kind), kind.browseId, more)
    }

    fun open(item: AccountCollection) {
        collectionRequest?.cancel()
        mutableCollection.value = item
        mutableDetail.value = MusicList()
        loadCollection()
    }

    fun loadCollection(more: Boolean = false) {
        val item = collection.value ?: return
        val album = item.id.startsWith("MPRE") || item.id.startsWith("VLOLAK5uy_")
        load(mutableDetail, item.id, more, complete = album, allowGuest = true,
            publicFeed = item.id.startsWith("FEmusic_") || item.id == GLOBAL_CHART_ID,
        )?.let { collectionRequest = it }
    }

    internal suspend fun playlistTargets(videoId: String) = withAccount { accountPlaylistTargets(it, videoId) }

    internal suspend fun isSongLiked(videoId: String): Boolean = withAccount { cookie ->
        var token: String? = null
        var visitor: String? = null
        val seen = mutableSetOf<String>()
        do {
            currentCoroutineContext().ensureActive()
            val page = accountMusicBrowse(cookie, LibraryKind.LIKES.browseId, token, visitor)
            if (page.sections.any { section ->
                section.items.any { it is music.rogue.core.MusicItem.Song && it.track.videoId == videoId }
            }) return@withAccount true
            visitor = page.visitorData ?: visitor
            token = page.nextPage?.takeIf(seen::add)
        } while (token != null)
        false
    }

    internal suspend fun likeSong(videoId: String, liked: Boolean) {
        withAccount { accountLikeSong(it, videoId, liked) }
        loadLibrary(LibraryKind.LIKES)
    }

    internal suspend fun editPlaylist(id: String, change: PlaylistChange) {
        withAccount { accountEditPlaylist(it, id, change) }
        val selected = collection.value
        if (selected?.id == id) {
            if (change is PlaylistChange.Rename) mutableCollection.value = selected.copy(title = change.title.trim())
            collectionRequest?.cancel()
            mutableDetail.value = mutableDetail.value.copy(loading = false)
            loadCollection()
        }
        if (change is PlaylistChange.Rename) loadLibrary(LibraryKind.PLAYLISTS)
    }

    private suspend fun <T> withAccount(action: suspend (String) -> T): T {
        val cookie = sessionCookie() ?: throw IllegalStateException("Sign in from Home to manage your library.")
        val generation = sessionGeneration
        val result = withContext(Dispatchers.IO) { action(cookie) }
        if (generation != sessionGeneration) throw CancellationException()
        return result
    }

    private fun clearAccount(message: String? = null) {
        sessionGeneration++
        check?.cancel()
        collectionRequest?.cancel()
        prefs.edit().remove("connected").apply()
        mutableHome.value = MusicList()
        libraryPages.values.forEach { it.value = MusicList() }
        mutableCollection.value = null
        mutableDetail.value = MusicList()
        mutableStatus.value = AccountState(message = message)
    }

    private fun load(
        target: MutableStateFlow<MusicList>, id: String, more: Boolean, complete: Boolean = false,
        allowGuest: Boolean = false,
        publicFeed: Boolean = id.startsWith("FEmusic_") && allowGuest,
    ): Job? {
        if (!status.value.connected && !allowGuest) return null
        val previous = target.value
        if (previous.loading || (more && previous.next == null)) return null
        val cookie = if (status.value.connected && !publicFeed) sessionCookie() else null
        if (cookie == null && !allowGuest) {
            clearAccount("Your YouTube Music session has ended. Sign in again to reload your account.")
            return null
        }
        val generation = sessionGeneration
        target.value = previous.copy(loading = true, error = null)
        return viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val token = previous.next.takeIf { more }
                    var visitor = previous.visitorData.takeIf { more }
                    val seen = previous.usedPages.takeIf { more }.orEmpty() + listOfNotNull(token)
                    fun browse(next: String?) =
                        if (cookie != null) accountMusicBrowse(cookie, id, next, visitor) else publicMusicBrowse(id, next, visitor)
                    val first = browse(token)
                    visitor = first.visitorData
                    val sections = (if (more) previous.sections + first.sections else first.sections).toMutableList()
                    var next = first.nextPage?.takeUnless { it in seen }
                    if (complete) {
                        val albumPages = seen.toMutableSet()
                        while (next != null && albumPages.add(next)) {
                            ensureActive()
                            val page = browse(next)
                            visitor = page.visitorData ?: visitor
                            sections.addAll(page.sections)
                            next = page.nextPage
                        }
                        next = null
                    }
                    MusicList(
                        sections = sections, next = next,
                        artworkUrl = first.artworkUrl ?: previous.artworkUrl.takeIf { more },
                        editable = first.editable || (more && previous.editable),
                        visitorData = visitor,
                        usedPages = seen,
                        reportedTrackCount = first.reportedTrackCount ?: previous.reportedTrackCount.takeIf { more },
                    )
                }
                if (sessionGeneration == generation) target.value = result
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: AccountException) {
                if (sessionGeneration != generation) return@launch
                if (error is AccountException.Unauthorized && cookie != null) {
                    clearAccount("YouTube Music no longer recognizes this session. Sign in again.")
                } else {
                    target.value = previous.copy(error = accountError(error), loading = false)
                }
            }
        }
    }

    private companion object {
        const val HOME_ID = "FEmusic_home"
    }
}

internal fun sessionCookie(): String? {
    val cookie = CookieManager.getInstance().getCookie(YOUTUBE_MUSIC_ORIGIN) ?: return null
    return cookie.takeIf { header ->
        header.split(';').any { it.trimStart().startsWith("SAPISID=") || it.trimStart().startsWith("__Secure-3PAPISID=") }
    }
}

private fun accountError(error: AccountException): String = when (error) {
    is AccountException.Unauthorized -> "YouTube Music hasn't confirmed a signed-in session. Finish signing in and try again."
    is AccountException.Connection -> "Couldn't reach YouTube Music. Try again."
    is AccountException.Response -> "YouTube Music couldn't load this page. Try again."
}

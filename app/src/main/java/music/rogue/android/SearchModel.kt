package music.rogue.android

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import music.rogue.core.Track
import music.rogue.core.AccountCollection
import music.rogue.core.SearchCategory
import music.rogue.core.searchCollections
import music.rogue.core.searchTracks
import music.rogue.core.searchSuggestions
import org.json.JSONArray

data class SearchState(
    val tracks: List<Track> = emptyList(),
    val collections: List<AccountCollection> = emptyList(),
    val loading: Boolean = false,
    val searched: Boolean = false,
    val error: String? = null,
)

class SearchModel(application: Application) : AndroidViewModel(application) {
    private val preferences = application.getSharedPreferences("search_history", Context.MODE_PRIVATE)
    private val history = MutableStateFlow(readHistory())
    val recentSearches = history.asStateFlow()

    private fun readHistory(): List<String> {
        val stored = preferences.getString("queries", null) ?: return emptyList()
        return runCatching {
            val queries = JSONArray(stored)
            List(queries.length()) { queries.getString(it) }.take(12)
        }.getOrDefault(emptyList())
    }

    fun recordSearch(input: String) {
        val query = input.trim()
        if (query.isBlank()) return
        val updated = (listOf(query) + history.value.filterNot { it.equals(query, ignoreCase = true) }).take(12)
        history.value = updated
        preferences.edit().putString("queries", JSONArray(updated).toString()).apply()
    }

    fun clearHistory() {
        history.value = emptyList()
        preferences.edit().remove("queries").apply()
    }

    private val mutableState = MutableStateFlow(SearchState())
    val state = mutableState.asStateFlow()
    private var request: Job? = null
    private var suggestionRequest: Job? = null
    private val suggestions = MutableStateFlow(emptyList<String>())
    val liveSuggestions = suggestions.asStateFlow()

    fun clear() {
        request?.cancel()
        resetSuggestions()
        mutableState.value = SearchState()
    }

    private fun resetSuggestions() {
        suggestionRequest?.cancel()
        suggestions.value = emptyList()
    }

    fun search(input: String, category: SearchCategory? = null, asYouType: Boolean = false) {
        val query = input.trim()
        if (query.isEmpty()) {
            clear()
            return
        }
        request?.cancel()
        resetSuggestions()
        if (asYouType && query.length >= 2) {
            suggestionRequest = viewModelScope.launch {
                delay(200)
                suggestions.value = withContext(Dispatchers.IO) {
                    runCatching { searchSuggestions(query) }.getOrDefault(emptyList())
                }.distinctBy { it.lowercase() }
            }
        }
        mutableState.value = SearchState(loading = true)
        request = viewModelScope.launch {
            try {
                if (asYouType) delay(300)
                mutableState.value = withContext(Dispatchers.IO) {
                    if (category == null) SearchState(tracks = searchTracks(query), searched = true)
                    else SearchState(collections = searchCollections(query, category), searched = true)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutableState.update {
                    it.copy(loading = false, error = "Couldn't search YouTube Music.")
                }
            }
        }
    }

}

package music.rogue.android

import androidx.lifecycle.ViewModel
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

data class SearchState(
    val tracks: List<Track> = emptyList(),
    val collections: List<AccountCollection> = emptyList(),
    val loading: Boolean = false,
    val searched: Boolean = false,
    val error: String? = null,
)

class SearchModel : ViewModel() {
    private val mutableState = MutableStateFlow(SearchState())
    val state = mutableState.asStateFlow()
    private var request: Job? = null

    fun clear() {
        request?.cancel()
        mutableState.value = SearchState()
    }

    fun search(input: String, category: SearchCategory? = null, asYouType: Boolean = false) {
        val query = input.trim()
        if (query.isEmpty()) {
            clear()
            return
        }
        request?.cancel()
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

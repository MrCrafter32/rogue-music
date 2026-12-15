package music.rogue.android

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import music.rogue.core.LyricsProvider

internal data class LyricsProviderSettings(
    val order: List<LyricsProvider>,
    val enabled: Set<LyricsProvider>,
) {
    val requested: List<LyricsProvider> get() = order.filter { it in enabled }
}

internal class LyricsProviderStore(context: Context) {
    private val prefs = context.getSharedPreferences("lyrics_providers", Context.MODE_PRIVATE)

    init {
        if (prefs.contains("website") || prefs.contains("email")) {
            prefs.edit().remove("website").remove("email").apply()
        }
    }

    private val defaults = LyricsProvider.entries
    private val mutableState = MutableStateFlow(
        LyricsProviderSettings(
            order = (prefs.getString("order", null).orEmpty().split(',')
                .mapNotNull { name -> defaults.firstOrNull { it.name == name } } + defaults).distinct(),
            enabled = defaults.filterNot { it.name in prefs.getStringSet("disabled", emptySet()).orEmpty() }.toSet(),
        ),
    )
    val state = mutableState.asStateFlow()

    fun toggle(provider: LyricsProvider, enabled: Boolean) {
        val current = state.value
        save(current.copy(enabled = if (enabled) current.enabled + provider else current.enabled - provider))
    }

    fun move(provider: LyricsProvider, offset: Int) {
        val current = state.value
        val order = current.order.toMutableList()
        val from = order.indexOf(provider)
        if (from < 0 || from + offset !in order.indices) return
        order.removeAt(from)
        order.add(from + offset, provider)
        save(current.copy(order = order))
    }

    private fun save(settings: LyricsProviderSettings) {
        prefs.edit().putString("order", settings.order.joinToString(",") { it.name })
            .putStringSet("disabled", defaults.filterNot { it in settings.enabled }.map { it.name }.toSet())
            .apply()
        mutableState.value = settings
    }
}

internal val LyricsProvider.title: String get() = when (this) {
    LyricsProvider.BETTER_LYRICS -> "Better Lyrics"
    LyricsProvider.UNISON_SYLLABLE, LyricsProvider.UNISON_WORD -> "Unison"
    LyricsProvider.LRC_LIB -> "LRCLIB"
}

private val LyricsProvider.timing: String get() = when (this) {
    LyricsProvider.UNISON_WORD -> "Word"
    LyricsProvider.LRC_LIB -> "Synced or plain"
    else -> "Syllable"
}

@Composable
internal fun LyricsSourcesDialog(
    settings: LyricsProviderSettings,
    playback: PlaybackModel,
    onClose: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Lyrics sources") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                settings.order.forEachIndexed { index, provider ->
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Switch(checked = provider in settings.enabled, onCheckedChange = { playback.enableLyricsProvider(provider, it) })
                        Column(Modifier.weight(1f)) {
                            Text(provider.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(provider.timing, style = MaterialTheme.typography.labelSmall)
                        }
                        IconButton(onClick = { playback.moveLyricsProvider(provider, -1) }, enabled = index > 0) {
                            Icon(Icons.Default.KeyboardArrowUp, "Move ${provider.title} ${provider.timing} up")
                        }
                        IconButton(onClick = { playback.moveLyricsProvider(provider, 1) }, enabled = index < settings.order.lastIndex) {
                            Icon(Icons.Default.KeyboardArrowDown, "Move ${provider.title} ${provider.timing} down")
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Done") } },
    )
}

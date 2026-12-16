package music.rogue.android

import android.icu.text.BreakIterator
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.ResolvedTextDirection
import music.rogue.core.LyricLine

@Composable
internal fun KaraokeHighlight(
    line: LyricLine,
    nextLine: Long?,
    position: State<Float>,
    delayMs: Int,
    frost: State<Float>,
    active: Boolean,
    baseColor: Color,
    style: TextStyle,
) {
    val lyrics = remember(line) { line.words.joinToString("") { it.text } }
    val highlightAlpha = animateFloatAsState(
        if (active) 1f else 0f,
        animationSpec = tween(if (active) 0 else 180),
        label = "Karaoke exit",
    )
    var layout by remember(lyrics, style) { mutableStateOf<TextLayoutResult?>(null) }
    Text(
        lyrics,
        color = baseColor,
        style = style,
        onTextLayout = { layout = it },
        modifier = Modifier.drawWithCache {
            val textLayout = layout
            val cues = textLayout?.let { karaokeCues(it, line, nextLine) }.orEmpty()
            var completedOffset = -1
            var completedPaths = emptyList<Path>()
            onDrawWithContent {
                drawContent()
                val opacity = highlightAlpha.value
                if (opacity == 0f || textLayout == null || cues.isEmpty()) return@onDrawWithContent
                val time = position.value - delayMs
                val cue = cues.firstOrNull { time < it.end }
                var prefix = cue?.offset ?: lyrics.length
                var partial: Rect? = null
                if (cue != null && time > cue.start && cue.width > 0f) {
                    val progress = ((time - cue.start) / (cue.end - cue.start)).coerceIn(0f, 1f)
                    var distance = cue.width * progress
                    for (glyph in cue.glyphs) {
                        if (distance < glyph.bounds.width) {
                            prefix = glyph.start
                            partial = if (glyph.rtl) glyph.bounds.copy(left = glyph.bounds.right - distance)
                                else glyph.bounds.copy(right = glyph.bounds.left + distance)
                            break
                        }
                        distance -= glyph.bounds.width
                        prefix = glyph.end
                    }
                }
                if (prefix == 0 && partial == null) return@onDrawWithContent
                if (prefix != completedOffset) {
                    completedOffset = prefix
                    completedPaths = buildList {
                        for (row in 0 until textLayout.lineCount) {
                            val start = textLayout.getLineStart(row)
                            if (start >= prefix) break
                            val end = minOf(prefix, textLayout.getLineEnd(row, visibleEnd = true))
                            if (end > start) add(textLayout.getPathForRange(start, end))
                        }
                    }
                }
                val glow = frost.value
                val drawHighlight: androidx.compose.ui.graphics.drawscope.DrawScope.() -> Unit = {
                    drawText(
                        textLayout,
                        color = Color.White.copy(alpha = opacity),
                        shadow = if (glow > 0f) Shadow(Color.White.copy(alpha = glow * opacity * .5f), blurRadius = 13f) else null,
                    )
                }
                // Selection paths can wrap across rows. Keep their clips independent of the moving edge.
                completedPaths.forEach { path -> clipPath(path) { drawHighlight() } }
                partial?.let { bounds ->
                    clipRect(bounds.left, bounds.top, bounds.right, bounds.bottom) { drawHighlight() }
                }
            }
        },
    )
}

private data class KaraokeGlyph(val start: Int, val end: Int, val bounds: Rect, val rtl: Boolean)
private data class KaraokeCue(
    val offset: Int, val start: Long, val end: Long, val width: Float, val glyphs: List<KaraokeGlyph>,
)

private fun karaokeCues(layout: TextLayoutResult, line: LyricLine, nextLine: Long?): List<KaraokeCue> {
    val breaks = BreakIterator.getCharacterInstance()
    var offset = 0
    return line.words.mapIndexed { index, word ->
        val boundary = line.words.getOrNull(index + 1)?.startMs ?: nextLine
        val end = listOfNotNull(word.endMs, boundary, line.endMs)
            .filter { it > word.startMs }
            .minOrNull() ?: (word.startMs + 650)
        val cueOffset = offset
        offset += word.text.length
        breaks.setText(word.text)
        val glyphs = buildList {
            var start = breaks.first()
            var finish = breaks.next()
            while (finish != BreakIterator.DONE) {
                val left = cueOffset + start
                val right = cueOffset + finish
                // A trailing space can produce a selection spanning both visual rows.
                val row = layout.getLineForOffset(left)
                if (right <= layout.getLineEnd(row, visibleEnd = true)) {
                    val bounds = layout.getPathForRange(left, right).getBounds()
                    add(KaraokeGlyph(left, right, bounds, layout.getBidiRunDirection(left) == ResolvedTextDirection.Rtl))
                }
                start = finish
                finish = breaks.next()
            }
        }
        KaraokeCue(cueOffset, word.startMs, end.coerceAtLeast(word.startMs + 1),
            glyphs.sumOf { it.bounds.width.toDouble() }.toFloat(), glyphs)
    }
}

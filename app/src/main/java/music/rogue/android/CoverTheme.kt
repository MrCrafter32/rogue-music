package music.rogue.android

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.drawable.toBitmap
import androidx.palette.graphics.Palette
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.sqrt

private data class AmbientColors(val primary: Color, val secondary: Color, val artwork: IntArray? = null)

private val fallbackCover = AmbientColors(Color(0xFFA7431B), Color(0xFF9C621F))
internal val LocalSheetTop = staticCompositionLocalOf<androidx.compose.runtime.MutableFloatState?> { null }
internal val sheetRadius = 28.dp
private val canvas = Color(0xFF161210)

@Composable
fun CoverBackground(
    artwork: String?,
    playing: Boolean,
    isScrolling: () -> Boolean,
    freezeDuringScroll: Boolean = false,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val cover by produceState(fallbackCover, artwork) {
        if (artwork == null) {
            value = fallbackCover
            return@produceState
        }
        val request = ImageRequest.Builder(context).data(artwork).size(96).allowHardware(false).build()
        val result = context.imageLoader.execute(request) as? SuccessResult
        value = result?.let {
            withContext(Dispatchers.Default) {
                val bitmap = it.drawable.toBitmap()
                val colors = Palette.from(bitmap).clearFilters().generate().prominentColors()
                val small = Bitmap.createScaledBitmap(bitmap, ARTWORK_GRID, ARTWORK_GRID, true)
                val pixels = IntArray(ARTWORK_GRID * ARTWORK_GRID)
                small.getPixels(pixels, 0, ARTWORK_GRID, 0, 0, ARTWORK_GRID, ARTWORK_GRID)
                colors.copy(artwork = frostArtwork(pixels))
            }
        } ?: fallbackCover
    }
    val field = remember(cover) {
        val primary = cover.primary.forWhiteText()
        FluidPalette(
            base = lerp(canvas, primary, .57f),
            primary = primary,
            secondary = cover.secondary.forWhiteText(),
            artwork = cover.artwork,
            surface = canvas,
        )
    }
    Box(Modifier.fillMaxSize().background(canvas)) {
        FluidBackground(field, playing, isScrolling, freezeDuringScroll, Modifier.matchParentSize())
        // Expose the same live gradient through the sheet, hiding only the page controls.
        val sheetTop = remember { mutableFloatStateOf(Float.POSITIVE_INFINITY) }
        val cutout = remember { Path() }
        CompositionLocalProvider(LocalSheetTop provides sheetTop) {
            Box(Modifier.fillMaxSize().drawWithContent {
                val top = sheetTop.floatValue
                if (top >= size.height) {
                    drawContent()
                } else {
                    val radius = sheetRadius.toPx()
                    cutout.reset()
                    cutout.addRoundRect(RoundRect(0f, top, size.width, size.height + radius * 2,
                        radius, radius))
                    clipPath(cutout, ClipOp.Difference) { this@drawWithContent.drawContent() }
                }
            }) { content() }
        }
    }
}

private fun Palette.prominentColors(): AmbientColors {
    val minimumPopulation = (swatches.sumOf { it.population } / 125).coerceAtLeast(1)
    val colored = swatches.filter { swatch ->
        val color = Color(swatch.rgb)
        val chroma = maxOf(color.red, color.green, color.blue) - minOf(color.red, color.green, color.blue)
        swatch.population >= minimumPopulation && chroma >= .05f
    }
    val candidates = colored.takeIf { it.size >= 2 } ?: swatches
    val dominant = candidates.maxByOrNull { it.population } ?: return fallbackCover
    val primary = Color(dominant.rgb)
    val second = candidates.asSequence()
        .filter { it.rgb != dominant.rgb }
        .maxByOrNull { swatch ->
            val color = Color(swatch.rgb)
            val red = primary.red - color.red
            val green = primary.green - color.green
            val blue = primary.blue - color.blue
            val distance = red * red + green * green + blue * blue
            // Favor colors with a meaningful share of the cover and separate nearby shades.
            sqrt(swatch.population.toFloat()) * (.03f + distance.coerceAtMost(1f))
        }
    return AmbientColors(primary, second?.let { Color(it.rgb) } ?: primary)
}

private fun Color.forWhiteText(): Color {
    val brightness = luminance()
    val target = brightness.coerceIn(.065f, .19f)
    if (brightness == target) return this
    val darkening = brightness > target
    val tint = if (darkening) Color.Black else Color.White
    var low = 0f
    var high = 1f
    repeat(9) {
        val amount = (low + high) / 2f
        val candidate = lerp(this, tint, amount).luminance()
        if ((candidate > target) == darkening) low = amount else high = amount
    }
    return lerp(this, tint, if (darkening) high else low)
}

private fun frostArtwork(pixels: IntArray): IntArray = IntArray(pixels.size) { index ->
    val centerX = index % ARTWORK_GRID
    val centerY = index / ARTWORK_GRID
    var red = 0
    var green = 0
    var blue = 0
    for (dy in -2..2) {
        val row = (centerY + dy).coerceIn(0, ARTWORK_GRID - 1) * ARTWORK_GRID
        for (dx in -2..2) {
            val pixel = pixels[row + (centerX + dx).coerceIn(0, ARTWORK_GRID - 1)]
            val weight = (3 - abs(dx)) * (3 - abs(dy))
            red += ((pixel ushr 16) and 255) * weight
            green += ((pixel ushr 8) and 255) * weight
            blue += (pixel and 255) * weight
        }
    }
    android.graphics.Color.rgb(red / 81, green / 81, blue / 81)
}

package music.rogue.android

import android.graphics.Bitmap
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

internal data class FluidPalette(
    val base: Color, val primary: Color, val secondary: Color, val artwork: IntArray?, val surface: Color,
)

@Composable
internal fun FluidBackground(
    palette: FluidPalette,
    playing: Boolean,
    isScrolling: () -> Boolean,
    freezeDuringScroll: Boolean,
    modifier: Modifier = Modifier,
) {
    val time = remember { mutableFloatStateOf(0f) }
    val viewport = remember { mutableStateOf(IntSize.Zero) }
    val feedScrolling = rememberUpdatedState(isScrolling)
    val freeze = rememberUpdatedState(freezeDuringScroll)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val bass = PlaybackEnergy.level.collectAsStateWithLifecycle(minActiveState = Lifecycle.State.RESUMED)
    val pulse = animateFloatAsState(if (playing) bass.value else 0f, tween(180), label = "Gradient pulse")
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val durationScale = coroutineContext[MotionDurationScale]
            var lastFrame = 0L
            while (true) {
                if (freeze.value && feedScrolling.value()) {
                    lastFrame = 0L
                    snapshotFlow { freeze.value && feedScrolling.value() }.first { !it }
                }
                val scale = durationScale?.scaleFactor ?: 1f
                if (scale == 0f) {
                    lastFrame = 0
                    delay(250)
                    continue
                }
                withFrameNanos { frame ->
                    if (lastFrame == 0L) lastFrame = frame
                    val elapsed = frame - lastFrame
                    val interval = if (feedScrolling.value()) 64_000_000L else 32_000_000L
                    if (elapsed >= interval) {
                        time.floatValue += elapsed.coerceAtMost(interval * 2) / (1_000_000_000f * scale)
                        lastFrame = frame
                    }
                }
            }
        }
    }
    Crossfade(palette, modifier, animationSpec = tween(650), label = "Album palette") { colors ->
        val field = remember(colors) { GradientField(colors) }
        val frame = remember(colors) { mutableIntStateOf(0) }
        LaunchedEffect(field, lifecycle) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                snapshotFlow { time.floatValue to viewport.value }.conflate().collect { (seconds, size) ->
                    val level = pulse.value
                    withContext(Dispatchers.Default) { field.renderPixels(seconds, level) }
                    field.publish(size)
                    frame.intValue++
                }
            }
        }
        Canvas(Modifier.fillMaxSize().onSizeChanged { viewport.value = it }) {
            if (frame.intValue == 0) {
                drawRect(colors.base)
            } else {
                field.bounds.set(0f, 0f, size.width, size.height)
                drawIntoCanvas { it.nativeCanvas.drawBitmap(field.bitmap, null, field.bounds, field.paint) }
            }
        }
    }
}

private const val COLUMNS = 48
private const val ROWS = 72
internal const val ARTWORK_GRID = 8

private class GradientField(private val colors: FluidPalette) {
    val bitmap = Bitmap.createBitmap(COLUMNS, ROWS, Bitmap.Config.ARGB_8888)
    val bounds = RectF()
    val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val pixels = IntArray(COLUMNS * ROWS)
    private val horizontal = IntArray(COLUMNS * ROWS)
    private val bitmapCanvas = android.graphics.Canvas(bitmap)
    private val vignette = Paint()
    private val glass = Paint()
    private var viewport = IntSize.Zero

    fun renderPixels(seconds: Float, pulse: Float) {
        val phase = seconds * .88f
        val ax = .26f + .29f * sin(phase)
        val ay = .70f + .25f * cos(phase * .73f)
        val bx = .77f + .24f * cos(phase * .83f + 1.2f)
        val by = .26f + .29f * sin(phase * .74f + .7f)
        val cx = .52f + .32f * sin(phase * .63f + 2.1f)
        val cy = .50f + .27f * cos(phase * .97f + 2.5f)
        val drift = phase * .34f
        val breath = 1f + pulse * .12f
        val zoom = .48f / breath
        val artwork = colors.artwork
        val rotationX = cos(phase * .29f)
        val rotationY = sin(phase * .29f)
        for (row in 0 until ROWS) {
            val y = row.toFloat() / (ROWS - 1)
            for (column in 0 until COLUMNS) {
                val x = column.toFloat() / (COLUMNS - 1)
                // Independent drift on both axes bends the gradients as their centers move.
                val u = x + .28f * flow(x * 2.1f + drift, y * 2.1f - drift * .6f)
                val v = y + .23f * flow(x * 2.4f - drift * .7f, y * 2.4f + drift + 9f)
                val blend = pool(u - cx, v - cy, .59f * breath, .47f * breath)
                val a = pool(u - ax, v - ay, .70f * breath, .49f * breath) + .46f * blend
                val b = pool(u - bx, v - by, .65f * breath, .56f * breath) + .34f * blend
                val baseWeight = .32f
                val sum = baseWeight + a + b
                val red = colors.base.red * baseWeight + colors.primary.red * a + colors.secondary.red * b
                val green = colors.base.green * baseWeight + colors.primary.green * a + colors.secondary.green * b
                val blue = colors.base.blue * baseWeight + colors.primary.blue * a + colors.secondary.blue * b
                var r = red / sum
                var g = green / sum
                var blueChannel = blue / sum
                if (artwork != null) {
                    val dx = u - .5f
                    val dy = v - .5f
                    val sampleX = .5f + (dx * rotationX - dy * rotationY) * zoom
                    val sampleY = .5f + (dx * rotationY + dy * rotationX) * zoom
                    val indexX = (sampleX * ARTWORK_GRID).toInt().coerceIn(0, ARTWORK_GRID - 1)
                    val indexY = (sampleY * ARTWORK_GRID).toInt().coerceIn(0, ARTWORK_GRID - 1)
                    val pixel = artwork[indexY * ARTWORK_GRID + indexX]
                    r = mix(r, ((pixel ushr 16) and 255) / 420f, .16f)
                    g = mix(g, ((pixel ushr 8) and 255) / 420f, .16f)
                    blueChannel = mix(blueChannel, (pixel and 255) / 420f, .16f)
                }
                pixels[row * COLUMNS + column] = android.graphics.Color.rgb(
                    (255f * r).toInt(), (255f * g).toInt(), (255f * blueChannel).toInt(),
                )
            }
        }
        soften()
    }

    fun publish(size: IntSize) {
        bitmap.setPixels(pixels, 0, COLUMNS, 0, 0, COLUMNS, ROWS)
        if (size.width <= 0 || size.height <= 0) return
        val width = size.width.toFloat()
        val height = size.height.toFloat()
        if (size != viewport) {
            viewport = size
            vignette.shader = RadialGradient(
                width / 2f, height / 2f, maxOf(width, height) * .71f,
                intArrayOf(0x000D0B0A, 0x080D0B0A, 0x240D0B0A),
                floatArrayOf(0f, .61f, 1f), Shader.TileMode.CLAMP,
            )
            glass.shader = LinearGradient(
                0f, 0f, 0f, height,
                intArrayOf(
                    Color.White.copy(alpha = .09f).toArgb(),
                    Color.White.copy(alpha = .035f).toArgb(),
                    Color.Transparent.toArgb(),
                    colors.surface.copy(alpha = .16f).toArgb(),
                ),
                floatArrayOf(0f, .45f, .78f, 1f), Shader.TileMode.CLAMP,
            )
        }
        // Blend the two overlays into the small bitmap so scrolling draws a single background.
        bitmapCanvas.save()
        bitmapCanvas.scale(COLUMNS / width, ROWS / height)
        bitmapCanvas.drawRect(0f, 0f, width, height, vignette)
        bitmapCanvas.drawRect(0f, 0f, width, height, glass)
        bitmapCanvas.restore()
    }

    // Smooth the low-resolution gradient before scaling it to the viewport.
    private fun soften() {
        for (row in 0 until ROWS) {
            val start = row * COLUMNS
            for (column in 0 until COLUMNS) {
                horizontal[start + column] = blurPixel(
                    pixels[start + (column - 2).coerceAtLeast(0)],
                    pixels[start + (column - 1).coerceAtLeast(0)],
                    pixels[start + column],
                    pixels[start + (column + 1).coerceAtMost(COLUMNS - 1)],
                    pixels[start + (column + 2).coerceAtMost(COLUMNS - 1)],
                )
            }
        }
        for (row in 0 until ROWS) {
            val farAbove = (row - 2).coerceAtLeast(0) * COLUMNS
            val above = (row - 1).coerceAtLeast(0) * COLUMNS
            val center = row * COLUMNS
            val below = (row + 1).coerceAtMost(ROWS - 1) * COLUMNS
            val farBelow = (row + 2).coerceAtMost(ROWS - 1) * COLUMNS
            for (column in 0 until COLUMNS) {
                pixels[center + column] = blurPixel(
                    horizontal[farAbove + column], horizontal[above + column], horizontal[center + column],
                    horizontal[below + column], horizontal[farBelow + column],
                )
            }
        }
    }
}

private fun blurPixel(a: Int, b: Int, c: Int, d: Int, e: Int): Int {
    fun channel(mask: Int) = (((a and mask) + (b and mask) * 4 + (c and mask) * 6 +
        (d and mask) * 4 + (e and mask)) ushr 4) and mask
    return 0xFF000000.toInt() or channel(0xFF00FF) or channel(0x00FF00)
}

private fun pool(x: Float, y: Float, width: Float, height: Float): Float {
    val u = x / width
    val v = y / height
    val strength = (1f - u * u - v * v).coerceAtLeast(0f)
    return strength * strength
}

private fun flow(x: Float, y: Float): Float {
    val column = floor(x).toInt()
    val row = floor(y).toInt()
    val dx = x - column
    val dy = y - row
    val east = dx * dx * (3f - 2f * dx)
    val south = dy * dy * (3f - 2f * dy)
    val top = mix(hash(column, row), hash(column + 1, row), east)
    val bottom = mix(hash(column, row + 1), hash(column + 1, row + 1), east)
    return mix(top, bottom, south)
}

private fun hash(column: Int, row: Int): Float {
    var value = column * 0x1E35A7BD xor (row * 0x165667B1)
    value = (value xor (value ushr 16)) * 0x45D9F3B
    return ((value xor (value ushr 16)) and 0xFFFF) / 32767.5f - 1f
}

private fun mix(start: Float, end: Float, fraction: Float) = start + (end - start) * fraction

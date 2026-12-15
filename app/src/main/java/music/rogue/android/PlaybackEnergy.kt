package music.rogue.android

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import kotlinx.coroutines.flow.MutableStateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sqrt

internal object PlaybackEnergy {
    val level = MutableStateFlow(0f)
}

@OptIn(UnstableApi::class)
internal class BassEnvelope : TeeAudioProcessor.AudioBufferSink {
    private var bytesPerFrame = 0
    private var framesPerUpdate = 1
    private var coefficient = 0f
    private var bass = 0f
    private var sumSquares = 0f
    private var samples = 0
    private var envelope = 0f

    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        bytesPerFrame = if (encoding == C.ENCODING_PCM_16BIT) channelCount * Short.SIZE_BYTES else 0
        framesPerUpdate = (sampleRateHz / (32 * SAMPLE_STRIDE)).coerceAtLeast(1)
        coefficient = (1.0 - exp(-2.0 * PI * 145.0 * SAMPLE_STRIDE / sampleRateHz.coerceAtLeast(1))).toFloat()
        bass = 0f
        sumSquares = 0f
        samples = 0
        envelope = 0f
        PlaybackEnergy.level.value = 0f
    }

    override fun handleBuffer(buffer: ByteBuffer) {
        if (bytesPerFrame <= 0 || PlaybackEnergy.level.subscriptionCount.value == 0) return
        val pcm = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val step = bytesPerFrame * SAMPLE_STRIDE
        for (offset in pcm.position()..(pcm.limit() - bytesPerFrame) step step) {
            val sample = pcm.getShort(offset) / 32_768f
            bass += coefficient * (sample - bass)
            sumSquares += bass * bass
            samples++
            if (samples >= framesPerUpdate) {
                val level = (sqrt(sumSquares / samples) * 3.4f).coerceIn(0f, 1f)
                envelope += (level - envelope) * if (level > envelope) .42f else .19f
                PlaybackEnergy.level.value = envelope
                samples = 0
                sumSquares = 0f
            }
        }
    }

    private companion object {
        const val SAMPLE_STRIDE = 8
    }
}

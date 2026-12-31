package dev.lad.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import dev.lad.domain.AudioDsp
import dev.lad.domain.isNeutral
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class GainAudioProcessor : BaseAudioProcessor() {
    @Volatile var gain = 1f
    @Volatile var bypassed = false
    val dsp = AudioDsp()
    var onLevels: ((List<Float>) -> Unit)? = null
    @Volatile var meterEnabled = false
    private var published = 0L
    private var smoothedGain = 1f
    private var gainInitialized = false
    private val levels = FloatArray(24)
    private val counts = IntArray(24)

    override fun onConfigure(format: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        dsp.configure(format.sampleRate, format.channelCount)
        return when (format.encoding) {
            C.ENCODING_PCM_16BIT,
            C.ENCODING_PCM_FLOAT -> format
            else -> AudioProcessor.AudioFormat.NOT_SET
        }
    }

    override fun onFlush() {
        dsp.reset()
        smoothedGain = gain
        gainInitialized = true
    }

    override fun onReset() {
        dsp.reset()
        published = 0L
        smoothedGain = 1f
        gainInitialized = false
        levels.fill(0f)
        counts.fill(0)
    }

    override fun queueInput(input: ByteBuffer) {

        if (!input.hasRemaining()) return
        val output = replaceOutputBuffer(input.remaining()).order(ByteOrder.nativeOrder())
        input.order(ByteOrder.nativeOrder())
        if (bypassed) {
            output.put(input)
            output.flip()
            return
        }
        val floating = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        val step = if (floating) 4 else 2
        val channels = inputAudioFormat.channelCount.coerceAtLeast(1)
        val total = input.remaining() / step
        val now = System.nanoTime()
        val measure = meterEnabled && now - published >= 100_000_000
        val targetGain = gain
        if (!gainInitialized) {
            smoothedGain = targetGain
            gainInitialized = true
        }
        val rampStep = 1f / (inputAudioFormat.sampleRate.coerceAtLeast(8000) * 0.012f)
        dsp.beginBuffer()
        val neutral =
            dsp.profile.isNeutral &&
                targetGain == 1f &&
                abs(smoothedGain - 1f) < 1e-5f
        if (neutral && !measure) {
            smoothedGain = 1f
            output.put(input)
            output.flip()
            return
        }
        if (measure) {
            levels.fill(0f)
            counts.fill(0)
        }
        var n = 0
        var activeGain = smoothedGain
        while (input.remaining() >= step) {
            val channel = n % channels
            if (channel == 0 && activeGain != targetGain) {
                val diff = targetGain - activeGain
                activeGain =
                    if (abs(diff) <= rampStep) targetGain
                    else activeGain + sign(diff) * rampStep
            }
            val raw = if (floating) 0.toShort() else input.short
            val sample = if (floating) input.float else raw / 32768f
            val value =
                if (neutral) sample
                else dsp.samplePrepared(sample * activeGain, channel)
            if (floating) output.putFloat(value)
            else
                output.putShort(
                    if (neutral) raw else (value * 32767).toInt().coerceIn(-32768, 32767).toShort()
                )
            if (measure) {
                val bin = (n.toLong() * 24 / total.coerceAtLeast(1)).toInt().coerceIn(0, 23)
                levels[bin] += value * value
                counts[bin]++
            }
            n++
        }
        smoothedGain = activeGain
        output.flip()
        if (measure) {
            published = now
            onLevels?.invoke(
                levels.indices.map {
                    (sqrt(levels[it] / counts[it].coerceAtLeast(1)) * 3.5f).coerceIn(0f, 1f)
                }
            )
        }
    }
}

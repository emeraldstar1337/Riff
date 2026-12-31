package dev.lad.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import dev.lad.domain.SoundProfile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class GainAudioProcessorTest {
    @Test
    fun emptyPollPreservesPendingAudioAndPublishedLevels() {
        val processor = GainAudioProcessor()
        processor.configure(AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT))
        processor.flush()
        processor.meterEnabled = true
        var publications = 0
        var last = emptyList<Float>()
        processor.onLevels = {
            publications++
            last = it
        }
        val input = ByteBuffer.allocateDirect(4096).order(ByteOrder.nativeOrder())
        repeat(2048) { input.putShort(8192) }
        input.flip()
        processor.queueInput(input)
        processor.queueInput(ByteBuffer.allocateDirect(0))
        assertEquals(4096, processor.output.remaining())
        assertEquals(1, publications)
        assertTrue(last.all { it > 0.1f })
    }

    @Test
    fun balanceCommandAffectsNextPcmBufferWithoutFlush() {
        val processor = GainAudioProcessor()
        processor.configure(AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT))
        processor.flush()
        fun frame(): ByteBuffer =
            ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder()).apply {
                putShort(12000)
                putShort(12000)
                flip()
            }
        processor.queueInput(frame())
        assertTrue(processor.output.order(ByteOrder.nativeOrder()).short > 11000)
        processor.dsp.profile = SoundProfile(balance = 1f)
        processor.queueInput(frame())
        val output = processor.output.order(ByteOrder.nativeOrder())
        assertEquals(0, output.short.toInt())
        assertTrue(output.short > 11000)
    }

    @Test
    fun gainChangeRampsSmoothlyWithoutStepClickAndRestoresBitExactNeutral() {
        val sampleRate = 48_000
        val processor = GainAudioProcessor()
        processor.configure(AudioProcessor.AudioFormat(sampleRate, 2, C.ENCODING_PCM_16BIT))
        processor.flush()

        // Drop gain live from 1.0 -> 0.2 without flushing (e.g. ReplayGain / crossfade update).
        processor.gain = 0.2f
        val frames = 1024
        val amplitude: Short = 16_384
        fun constantStereoBuffer(): ByteBuffer =
            ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.nativeOrder()).apply {
                repeat(frames) {
                    putShort(amplitude)
                    putShort(amplitude)
                }
                flip()
            }

        processor.queueInput(constantStereoBuffer())
        val ramped = processor.output.order(ByteOrder.nativeOrder())
        val left = ShortArray(frames)
        val right = ShortArray(frames)
        for (i in 0 until frames) {
            left[i] = ramped.short
            right[i] = ramped.short
            // Left and right channels in the same frame must share the exact same gain step.
            assertEquals("Stereo mismatch at frame $i", left[i], right[i])
        }

        // First frame must start near full amplitude (no sudden jump down to 0.2 * 16384 = 3276).
        assertTrue("Expected smooth start near 16384, got ${left.first()}", left.first() > 15_500)
        // Final frame must settle cleanly at the 0.2 target (~3276).
        assertEquals(3276f, left.last().toFloat(), 8f)
        // Ramp must be monotonically non-increasing with bounded per-frame delta (no click).
        var maxDelta = 0
        for (i in 1 until frames) {
            assertTrue("Non-monotonic ramp at frame $i: ${left[i - 1]} -> ${left[i]}", left[i] <= left[i - 1])
            val delta = left[i - 1] - left[i]
            if (delta > maxDelta) maxDelta = delta
        }
        assertTrue("Unexpectedly large per-frame step ($maxDelta)", maxDelta in 1..64)

        // Ramp back to neutral 1.0f and confirm bit-exact pass-through resumes once settled.
        processor.gain = 1f
        processor.queueInput(constantStereoBuffer())
        val settled = processor.output.order(ByteOrder.nativeOrder())
        settled.position(settled.limit()) // drain ramp-up buffer

        val edgeSamples = shortArrayOf(-32768, -12345, -1, 0, 1, 12345, 32767, 42)
        val neutralInput = ByteBuffer.allocateDirect(edgeSamples.size * 2).order(ByteOrder.nativeOrder())
        edgeSamples.forEach { neutralInput.putShort(it) }
        neutralInput.flip()
        processor.queueInput(neutralInput)
        val neutralOut = processor.output.order(ByteOrder.nativeOrder())
        edgeSamples.forEach { assertEquals(it, neutralOut.short) }
    }

    @Test
    fun floatPcmRampsSmoothlyFlushSnapsAndNeutralIsBitExact() {
        val processor = GainAudioProcessor()
        processor.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT))
        processor.flush()

        // Bit-exact neutral float PCM pass-through.
        val exact = floatArrayOf(-1f, -0.12345679f, 0f, 0.33333334f, 0.9999999f, 1f)
        val neutralIn = ByteBuffer.allocateDirect(exact.size * 4).order(ByteOrder.nativeOrder())
        exact.forEach { neutralIn.putFloat(it) }
        neutralIn.flip()
        processor.queueInput(neutralIn)
        val neutralOut = processor.output.order(ByteOrder.nativeOrder())
        exact.forEach { assertEquals(it.toRawBits(), neutralOut.float.toRawBits()) }

        // Live gain change ramps smoothly on float PCM as well.
        processor.gain = 0.5f
        val frames = 512
        val rampIn = ByteBuffer.allocateDirect(frames * 8).order(ByteOrder.nativeOrder())
        repeat(frames * 2) { rampIn.putFloat(0.8f) }
        rampIn.flip()
        processor.queueInput(rampIn)
        val rampOut = processor.output.order(ByteOrder.nativeOrder())
        val firstL = rampOut.float
        val firstR = rampOut.float
        assertEquals(firstL, firstR, 0f)
        assertTrue("Expected smooth start near 0.8, got $firstL", firstL > 0.78f)
        var lastL = firstL
        for (i in 1 until frames) {
            val l = rampOut.float
            val r = rampOut.float
            assertEquals(l, r, 0f)
            assertTrue("Non-monotonic float ramp at frame $i: $lastL -> $l", l <= lastL + 1e-6f)
            lastL = l
        }
        assertEquals(0.4f, lastL, 0.002f)

        // flush() must snap smoothedGain immediately to current gain for the new stream/seek.
        processor.gain = 0.25f
        processor.flush()
        val snapIn = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder()).apply {
            putFloat(0.8f)
            putFloat(0.8f)
            flip()
        }
        processor.queueInput(snapIn)
        val snapOut = processor.output.order(ByteOrder.nativeOrder())
        assertEquals(0.2f, snapOut.float, 0.001f)
        assertEquals(0.2f, snapOut.float, 0.001f)
    }
}

@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class NeutralPcmTest {
    @Test
    fun noEffectsPreservesEveryPcmSampleAndSkipsMetering() {
        val processor = GainAudioProcessor()
        processor.configure(AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT))
        processor.flush()
        var publications = 0
        processor.onLevels = { publications++ }
        val original = shortArrayOf(-32768, -12000, -1, 0, 1, 12000, 32767, 300)
        val input = ByteBuffer.allocateDirect(original.size * 2).order(ByteOrder.nativeOrder())
        original.forEach { input.putShort(it) }
        input.flip()
        processor.queueInput(input)
        val output = processor.output.order(ByteOrder.nativeOrder())
        original.forEach { assertEquals(it, output.short) }
        assertEquals(0, publications)
    }
}

package dev.lad.domain

import org.junit.Assert.*
import org.junit.Test

class CrossfadeTest {
    @Test
    fun timingRespectsPlaybackSpeed() {
        assertEquals(0.5f, Crossfade.fraction(2000, 2f, 2000), 0.001f)
        assertEquals(0f, Crossfade.fraction(3000, 1f, 2000), 0f)
        assertEquals(1f, Crossfade.fraction(0, 1f, 2000), 0f)
        assertEquals(0f, Crossfade.fraction(1000, 1f, 0), 0f)
        assertEquals(0f, Crossfade.fraction(1000, 1f, -500), 0f)
        assertEquals(1f, Crossfade.fraction(-250, 1f, 2000), 0f)
        val clampedSpeed = Crossfade.fraction(100, 0f, 2000)
        assertTrue(clampedSpeed.isFinite() && clampedSpeed in 0f..1f)
        assertEquals(0.5f, clampedSpeed, 0.001f)
    }

    @Test
    fun overlapNeverDoubleCountsListeningTime() {
        for (i in 0..100) {
            val (a, b) = Crossfade.split(1000, i / 100f)
            assertEquals(1000, a + b)
            assertTrue(a >= 0 && b >= 0)
        }
    }

    @Test
    fun equalPowerCurveMaintainsConstantEnergyAcrossTransition() {
        val (outStart, inStart) = Crossfade.gains(0f)
        assertEquals(1f, outStart, 0.001f)
        assertEquals(0f, inStart, 0.001f)

        val (outEnd, inEnd) = Crossfade.gains(1f)
        assertEquals(0f, outEnd, 0.001f)
        assertEquals(1f, inEnd, 0.001f)

        // Out-of-bounds fractions clamp cleanly to endpoints.
        assertEquals(Crossfade.gains(0f), Crossfade.gains(-0.5f))
        assertEquals(Crossfade.gains(1f), Crossfade.gains(1.5f))

        var prevOut = 1.01f
        var prevIn = -0.01f
        for (i in 0..100) {
            val f = i / 100f
            val (outGain, inGain) = Crossfade.gains(f)
            assertTrue(outGain in 0f..1f)
            assertTrue(inGain in 0f..1f)
            assertTrue("outGain must not increase at $f", outGain <= prevOut)
            assertTrue("inGain must not decrease at $f", inGain >= prevIn)
            prevOut = outGain
            prevIn = inGain
            // Equal-power law: out^2 + in^2 == 1 everywhere (zero midpoint -3 dB dip!)
            assertEquals(1f, outGain * outGain + inGain * inGain, 0.002f)
            // Mirror symmetry: out(f) == in(1 - f)
            val (mirrorOut, mirrorIn) = Crossfade.gains(1f - f)
            assertEquals(outGain, mirrorIn, 0.001f)
            assertEquals(inGain, mirrorOut, 0.001f)
        }
        val (outMid, inMid) = Crossfade.gains(0.5f)
        assertEquals(0.707f, outMid, 0.01f)
        assertEquals(0.707f, inMid, 0.01f)

        // Smoothstep softens onset and tail compared to linear/raw sin ramp.
        val (_, inEarly) = Crossfade.gains(0.1f)
        val (outLate, _) = Crossfade.gains(0.9f)
        assertTrue("Expected gentle onset at t=0.1, got $inEarly", inEarly < 0.06f)
        assertTrue("Expected gentle tail at t=0.9, got $outLate", outLate < 0.06f)
    }

    @Test
    fun effectiveDurationClampsToBothCurrentAndIncomingTrack() {
        // Long track into short 4s interlude with 10s crossfade -> capped to 2s (half of 4s)
        assertEquals(2000L, Crossfade.effectiveDurationMs(10, 180_000L, 4_000L, 1f))
        // Short 3s current track into long next track -> capped to 1.5s (half of 3s)
        assertEquals(1500L, Crossfade.effectiveDurationMs(10, 3_000L, 180_000L, 1f))
        // Incoming track shorter than 1.2s -> skip crossfade (returns 0)
        assertEquals(0L, Crossfade.effectiveDurationMs(10, 180_000L, 1_000L, 1f))
        // Exact 600ms minimum crossfade boundary on short track
        assertEquals(0L, Crossfade.effectiveDurationMs(10, 1_198L, 180_000L, 1f))
        assertEquals(600L, Crossfade.effectiveDurationMs(10, 1_200L, 180_000L, 1f))
        // Disabled or unknown current duration -> 0
        assertEquals(0L, Crossfade.effectiveDurationMs(0, 180_000L, 180_000L, 1f))
        assertEquals(0L, Crossfade.effectiveDurationMs(-3, 180_000L, 180_000L, 1f))
        assertEquals(0L, Crossfade.effectiveDurationMs(6, 0L, 180_000L, 1f))
        // Unknown next track duration (<= 0) does not suppress crossfade
        assertEquals(6000L, Crossfade.effectiveDurationMs(6, 180_000L, 0L, 1f))
        assertEquals(6000L, Crossfade.effectiveDurationMs(6, 180_000L, -1L, 1f))
        // Normal tracks -> full requested duration
        assertEquals(6000L, Crossfade.effectiveDurationMs(6, 180_000L, 210_000L, 1f))
        // Playback speed respected (2x halves wall-clock track length; 0.5x doubles it)
        assertEquals(2000L, Crossfade.effectiveDurationMs(6, 8_000L, 120_000L, 2f))
        assertEquals(4000L, Crossfade.effectiveDurationMs(4, 4_000L, 4_000L, 0.5f))
        // Non-positive speed clamps safely to 0.25f without overflow/NaN
        assertEquals(6000L, Crossfade.effectiveDurationMs(6, 4_000L, 4_000L, 0f))
    }
}

package dev.lad.domain

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

object Crossfade {
    fun fraction(remainingMediaMs: Long, speed: Float, fadeMs: Long): Float =
        if (fadeMs <= 0) 0f
        else
            (1f - remainingMediaMs.coerceAtLeast(0).toFloat() / speed.coerceAtLeast(0.1f) / fadeMs)
                .coerceIn(0f, 1f)

    /**
     * Equal-power smoothstepped S-curve:
     * out^2 + in^2 == 1 at every point (eliminates the -3 dB midpoint loudness dip),
     * while smoothstep softens onset & tail so tracks bloom in and glide out seamlessly.
     */
    fun gains(fraction: Float): Pair<Float, Float> {
        val t = fraction.coerceIn(0f, 1f)
        val s = t * t * (3f - 2f * t)
        val angle = s * (PI / 2.0)
        return cos(angle).toFloat().coerceIn(0f, 1f) to sin(angle).toFloat().coerceIn(0f, 1f)
    }

    fun effectiveDurationMs(
        seconds: Int,
        currentDurationMs: Long,
        nextDurationMs: Long,
        speed: Float,
    ): Long {
        if (seconds <= 0 || currentDurationMs <= 0L) return 0L
        val safeSpeed = speed.coerceAtLeast(0.25f)
        val currentHalf = (currentDurationMs / safeSpeed / 2f).toLong()
        val nextHalf =
            if (nextDurationMs > 0L) (nextDurationMs / safeSpeed / 2f).toLong() else Long.MAX_VALUE
        val clamped = minOf(seconds * 1000L, currentHalf, nextHalf)
        return if (clamped < 600L) 0L else clamped
    }

    fun split(elapsedMs: Long, fraction: Float): Pair<Long, Long> {
        val second = (elapsedMs * fraction.coerceIn(0f, 1f)).toLong()
        return (elapsedMs - second) to second
    }
}

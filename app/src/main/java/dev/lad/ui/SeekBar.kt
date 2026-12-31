package dev.lad.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.lad.R
import dev.lad.i18n.rememberText
import kotlin.math.PI
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SeekBar(
    value: Float,
    maximum: Float,
    onValue: (Float) -> Unit,
    onFinish: () -> Unit,
    modifier: Modifier = Modifier,
    playing: Boolean = false,
    positionTimestampMs: Long = android.os.SystemClock.elapsedRealtime(),
    speed: Float = 1f,
    style: String = LocalLadSettings.current.seekStyle,
) {
    val strings = rememberText()
    val settings = LocalLadSettings.current
    val owner = LocalLifecycleOwner.current
    val wavy = style.startsWith("wave")
    val bar = style.endsWith("bar")
    val safeMax = maximum.coerceAtLeast(1f)
    val clampedValue = value.coerceIn(0f, safeMax)
    val phase = remember { mutableFloatStateOf(0f) }
    val position = remember { mutableFloatStateOf(clampedValue) }
    val trackWidthPx = remember { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }
    var frameLoopActive by remember { mutableStateOf(false) }

    val latestValue by rememberUpdatedState(clampedValue)
    val latestTimestamp by rememberUpdatedState(positionTimestampMs)
    val latestSpeed by rememberUpdatedState(speed)
    val latestMax by rememberUpdatedState(safeMax)
    val latestWavy by rememberUpdatedState(wavy)

    LaunchedEffect(clampedValue, dragging, playing, settings.animations, frameLoopActive) {
        if (dragging || !playing || !settings.animations || !frameLoopActive) {
            position.floatValue = clampedValue
        }
    }

    // Keep the VSync frame loop alive across coarse/50ms clock updates (via rememberUpdatedState)
    // so lyrics ticks never cancel/drop frames and Slider never recomposes at 120Hz.
    LaunchedEffect(playing, dragging, settings.animations, owner) {
        frameLoopActive = false
        if (playing && settings.animations && !dragging) {
            owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                val motionScale = currentCoroutineContext()[MotionDurationScale]?.scaleFactor ?: 1f
                if (motionScale <= 0f) {
                    position.floatValue = latestValue
                    return@repeatOnLifecycle
                }
                frameLoopActive = true
                try {
                    var previous = 0L
                    while (
                        isActive &&
                            (currentCoroutineContext()[MotionDurationScale]?.scaleFactor ?: 1f) > 0f
                    ) withFrameNanos { now ->
                        val elapsed =
                            (android.os.SystemClock.elapsedRealtime() - latestTimestamp)
                                .coerceIn(0L, 2500L)
                        position.floatValue =
                            (latestValue + elapsed * latestSpeed).coerceIn(0f, latestMax)
                        if (previous != 0L && latestWavy) {
                            val deltaNs = (now - previous).coerceIn(0L, 80_000_000L)
                            phase.floatValue =
                                (phase.floatValue + deltaNs / 1_000_000_000f * 1.8f) %
                                    (2 * PI).toFloat()
                        }
                        previous = now
                    }
                } finally {
                    frameLoopActive = false
                }
            }
        }
    }
    val active = MaterialTheme.colorScheme.primary
    val inactive = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f)
    val path = remember { Path() }
    val animateLive = !dragging && playing && settings.animations && frameLoopActive
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Slider(
        value = clampedValue,
        onValueChange = {
            dragging = true
            position.floatValue = it.coerceIn(0f, safeMax)
            onValue(it)
        },
        onValueChangeFinished = {
            onFinish()
            dragging = false
        },
        valueRange = 0f..safeMax,
        modifier =
            modifier.fillMaxWidth().height(48.dp).semantics {
                contentDescription = strings[R.string.seek_bar]
            },
        thumb = {
            Box(
                Modifier.graphicsLayer {
                        if (animateLive) {
                            val liveFrac = (position.floatValue / safeMax).coerceIn(0f, 1f)
                            val baseFrac = (clampedValue / safeMax).coerceIn(0f, 1f)
                            val dir = if (isRtl) -1f else 1f
                            translationX = (liveFrac - baseFrac) * trackWidthPx.floatValue * dir
                        } else {
                            translationX = 0f
                        }
                    }
                    .size(if (bar) 4.dp else 12.dp, if (bar) 24.dp else 12.dp)
                    .background(active, if (bar) RoundedCornerShape(2.dp) else CircleShape)
            )
        },
        track = { slider ->
            Canvas(
                Modifier.fillMaxWidth()
                    .height(24.dp)
                    .onSizeChanged { trackWidthPx.floatValue = it.width.toFloat() }
            ) {
                val displayValue = if (animateLive) position.floatValue else slider.value
                val handle = size.width * (displayValue / safeMax).coerceIn(0f, 1f)
                drawSeekTrack(
                    0f,
                    size.width,
                    handle,
                    style,
                    phase.floatValue,
                    active,
                    inactive,
                    path,
                )
            }
        },
    )
}

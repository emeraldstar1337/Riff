@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.lad.ui

import android.os.SystemClock
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.lad.domain.LrcParser
import dev.lad.domain.LyricLine
import dev.lad.playback.PlaybackState
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive

@Composable
internal fun LyricLineText(
    line: LyricLine,
    active: Boolean,
    positionMs: Long,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    clock: PlaybackState? = null,
    endTimeMs: Long? = null,
    distance: Int = 0,
    isPast: Boolean = false,
) {
    val appearance = LocalLadSettings.current
    val animations = appearance.animations
    val owner = LocalLifecycleOwner.current
    val layoutDirection = LocalLayoutDirection.current
    val centered = appearance.lyricsAlignment == "center"
    val pivot =
        when {
            centered -> TransformOrigin.Center
            layoutDirection == LayoutDirection.Rtl -> TransformOrigin(1f, 0.5f)
            else -> TransformOrigin(0f, 0.5f)
        }
    val wordMode = appearance.lyricsMode != "lines"
    val words =
        remember(line, endTimeMs, wordMode) {
            if (wordMode) LrcParser.sweepWords(line, endTimeMs) else emptyList()
        }
    val time = remember(line) { mutableLongStateOf(positionMs) }
    LaunchedEffect(active, clock, positionMs, animations, words, owner) {
        time.longValue = positionMs
        if (active && clock?.playing == true && animations && words.isNotEmpty()) {
            owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (
                    isActive &&
                        (currentCoroutineContext()[MotionDurationScale]?.scaleFactor ?: 1f) > 0f
                ) {
                    withFrameNanos {
                        time.longValue =
                            clock.positionMs +
                                ((SystemClock.elapsedRealtime() - clock.positionTimestampMs)
                                        .coerceAtLeast(0) * clock.speed)
                                    .toLong()
                    }
                    val finish =
                        (words.last().endTimeMs ?: endTimeMs ?: (words.last().timeMs + 1200)) + 450L
                    if (time.longValue >= finish) break
                }
            }
        }
    }
    // M3 Expressive motion: effects springs (damping 1.0, zero overshoot) for presence/color,
    // spatial springs for subtle geometry emphasis anchored on the reading edge.
    val focus by
        animateFloatAsState(
            if (active) 1f else 0f,
            if (animations) MaterialTheme.motionScheme.defaultEffectsSpec() else snap(),
            label = "lyric presence",
        )
    val emphasis by
        animateFloatAsState(
            if (active || !animations) 1f else 0.96f,
            if (animations) MaterialTheme.motionScheme.defaultSpatialSpec() else snap(),
            label = "lyric focus",
        )
    val lift by
        animateFloatAsState(
            if (active && animations) -2f else 0f,
            if (animations) MaterialTheme.motionScheme.defaultSpatialSpec() else snap(),
            label = "lyric rise",
        )
    // Quantize depth blur to discrete steps so RenderEffect isn't reallocated every animation frame.
    val blurStepDp =
        if (active || distance < 4 || !animations) 0f
        else ((distance - 3).coerceAtMost(3) * 0.35f)
    val density = androidx.compose.ui.platform.LocalDensity.current
    val cachedBlurEffect =
        remember(blurStepDp, density) {
            if (blurStepDp > 0.01f && android.os.Build.VERSION.SDK_INT >= 31) {
                val px = with(density) { blurStepDp.dp.toPx() }
                BlurEffect(px, px, TileMode.Decal)
            } else null
        }
    val scheme = MaterialTheme.colorScheme
    val dim = appearance.lyricsDim.coerceIn(0.18f, 0.6f)
    val baseAlpha =
        when {
            active && (!animations || !wordMode || words.isEmpty()) -> 1f
            active -> 0.36f
            isPast -> (dim * 0.88f / (1f + (distance - 1).coerceAtLeast(0) * 0.10f)).coerceIn(0.16f, 0.44f)
            else -> (dim / (1f + (distance - 1).coerceAtLeast(0) * 0.10f)).coerceIn(0.18f, 0.50f)
        }
    val color by
        animateColorAsState(
            scheme.onSurface.copy(alpha = baseAlpha),
            if (animations) MaterialTheme.motionScheme.defaultEffectsSpec() else snap(),
            label = "lyric light",
        )
    var layout by
        remember(
            line.text,
            appearance.lyricsSize,
            appearance.lyricsSpacing,
            appearance.lyricsAlignment,
        ) {
            mutableStateOf<TextLayoutResult?>(null)
        }
    val highlight = scheme.onSurface
    val layerPaint = remember { Paint() }
    Text(
        line.text.ifBlank { "♪" },
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp)
            .graphicsLayer {
                transformOrigin = pivot
                scaleX = emphasis
                scaleY = emphasis
                translationY = lift.dp.toPx()
                renderEffect = cachedBlurEffect
            }
            .drawWithCache {
                val result = layout
                val rawText = result?.layoutInput?.text?.text ?: ""
                val layoutLength = rawText.length
                val featherPx = 28.dp.toPx()
                val glowBlur = 8.dp.toPx()
                val pad = maxOf(12.dp.toPx(), glowBlur * 1.6f)
                val lineCount = result?.lineCount ?: 0
                val wordsByLine: List<List<WordSweepGeometry>> =
                    if (result != null && lineCount > 0) {
                        val allMeta =
                            words.mapIndexedNotNull { idx, w ->
                                if (w.start < 0 || w.start >= w.end || w.end > layoutLength) null
                                else {
                                    val firstLine = result.getLineForOffset(w.start)
                                    val lastChar =
                                        if (w.end > w.start + 1 && Character.isLowSurrogate(rawText[w.end - 1]))
                                            (w.end - 2).coerceAtLeast(w.start)
                                        else (w.end - 1).coerceAtLeast(w.start)
                                    val lastLine = result.getLineForOffset(lastChar)
                                    val rtl =
                                        result.getBidiRunDirection(w.start) ==
                                            ResolvedTextDirection.Rtl
                                    val startBox = result.getBoundingBox(w.start)
                                    val endBox = result.getBoundingBox(lastChar)
                                    WordSweepGeometry(
                                        word = w,
                                        nextWordTimeMs = words.getOrNull(idx + 1)?.timeMs,
                                        firstLine = firstLine,
                                        lastLine = lastLine,
                                        rtl = rtl,
                                        startEdge = if (rtl) startBox.right else startBox.left,
                                        endEdge = if (rtl) endBox.left else endBox.right,
                                    )
                                }
                            }
                        List(lineCount) { visualLine ->
                            allMeta.filter { visualLine in it.firstLine..it.lastLine }
                        }
                    } else emptyList()
                onDrawWithContent {
                    drawContent()
                    if (
                        focus > 0.005f &&
                            animations &&
                            wordMode &&
                            result != null &&
                            wordsByLine.isNotEmpty()
                    ) {
                        val now = time.longValue
                        val bounds = Rect(-pad, -pad, size.width + pad, size.height + pad)
                        drawIntoCanvas { canvas ->
                            canvas.saveLayer(bounds, layerPaint)
                            drawText(
                                result,
                                color = highlight.copy(alpha = focus),
                                shadow =
                                    Shadow(
                                        color = highlight.copy(alpha = 0.22f * focus),
                                        offset = Offset.Zero,
                                        blurRadius = glowBlur,
                                    ),
                            )
                            // Mask each wrapped line with a continuous feathered gradient across
                            // [lineLeft - feather, lineRight + feather] so alpha glides 0% -> 100%
                            // with zero start/end opacity snap.
                            for (visualLine in 0 until lineCount) {
                                val lineTop =
                                    if (visualLine == 0) -pad else result.getLineTop(visualLine)
                                val lineBottom =
                                    if (visualLine == lineCount - 1) size.height + pad
                                    else result.getLineBottom(visualLine)
                                val lineLeft = result.getLineLeft(visualLine)
                                val lineRight = result.getLineRight(visualLine)
                                val lineWidth = (lineRight - lineLeft).coerceAtLeast(1f)
                                val lineWords = wordsByLine[visualLine]
                                if (lineWords.isEmpty()) {
                                    drawRect(
                                        Color.Transparent,
                                        topLeft = Offset(-pad, lineTop),
                                        size = Size(size.width + pad * 2, lineBottom - lineTop),
                                        blendMode = BlendMode.DstIn,
                                    )
                                    continue
                                }
                                val isRtl =
                                    result.getParagraphDirection(result.getLineStart(visualLine)) ==
                                        ResolvedTextDirection.Rtl
                                val feather = minOf(featherPx, lineWidth * 0.45f).coerceAtLeast(8f)
                                var sweepEdge = if (isRtl) lineRight + feather else lineLeft - feather
                                var allCompleted = true
                                var anyStarted = false
                                for (i in lineWords.indices) {
                                    val gm = lineWords[i]
                                    val w = gm.word
                                    val wEnd =
                                        w.endTimeMs
                                            ?: gm.nextWordTimeMs
                                            ?: endTimeMs
                                            ?: (w.timeMs + 900L)
                                    val dur = (wEnd - w.timeMs).coerceAtLeast(1L)
                                    val rawP = ((now - w.timeMs).toFloat() / dur).coerceIn(0f, 1f)
                                    val wrappedLines = (gm.lastLine - gm.firstLine + 1).coerceAtLeast(1)
                                    val p =
                                        if (wrappedLines == 1) rawP
                                        else {
                                            val sliceStart = (visualLine - gm.firstLine).toFloat() / wrappedLines
                                            val sliceSpan = 1f / wrappedLines
                                            ((rawP - sliceStart) / sliceSpan).coerceIn(0f, 1f)
                                        }
                                    if (p > 0f) anyStarted = true
                                    if (p < 1f) allCompleted = false
                                    if (p > 0f) {
                                        val segStart =
                                            if (visualLine == gm.firstLine) {
                                                if (gm.rtl == isRtl) gm.startEdge
                                                else if (isRtl) maxOf(gm.startEdge, gm.endEdge)
                                                else minOf(gm.startEdge, gm.endEdge)
                                            } else if (isRtl) lineRight else lineLeft
                                        val segEnd =
                                            if (visualLine == gm.lastLine) {
                                                if (gm.rtl == isRtl) gm.endEdge
                                                else if (isRtl) minOf(gm.startEdge, gm.endEdge)
                                                else maxOf(gm.startEdge, gm.endEdge)
                                            } else if (isRtl) lineLeft else lineRight
                                        val pos = segStart + (segEnd - segStart) * p
                                        sweepEdge =
                                            if (isRtl) minOf(sweepEdge, pos)
                                            else maxOf(sweepEdge, pos)
                                    }
                                }
                                if (!anyStarted) {
                                    drawRect(
                                        Color.Transparent,
                                        topLeft = Offset(-pad, lineTop),
                                        size = Size(size.width + pad * 2, lineBottom - lineTop),
                                        blendMode = BlendMode.DstIn,
                                    )
                                } else if (!allCompleted) {
                                    // Map progress smoothly across [lineLeft - feather .. lineRight + feather]
                                    // so the leading edge enters at 0% and exits past 100% seamlessly.
                                    val progressAcrossLine =
                                        if (!isRtl) ((sweepEdge - lineLeft) / lineWidth).coerceIn(0f, 1f)
                                        else ((lineRight - sweepEdge) / lineWidth).coerceIn(0f, 1f)
                                    val maskBrush =
                                        if (!isRtl) {
                                            val startX = lineLeft - feather + progressAcrossLine * (lineWidth + feather)
                                            Brush.horizontalGradient(
                                                0f to Color.Black,
                                                1f to Color.Transparent,
                                                startX = startX,
                                                endX = startX + feather,
                                            )
                                        } else {
                                            val endX = lineRight + feather - progressAcrossLine * (lineWidth + feather)
                                            Brush.horizontalGradient(
                                                0f to Color.Transparent,
                                                1f to Color.Black,
                                                startX = endX - feather,
                                                endX = endX,
                                            )
                                        }
                                    drawRect(
                                        brush = maskBrush,
                                        topLeft = Offset(-pad, lineTop),
                                        size = Size(size.width + pad * 2, lineBottom - lineTop),
                                        blendMode = BlendMode.DstIn,
                                    )
                                }
                            }
                            canvas.restore()
                        }
                    }
                }
            },
        style = lyricTextStyle(appearance),
        textAlign = if (centered) TextAlign.Center else TextAlign.Start,
        fontWeight = FontWeight.Bold,
        color = color,
        onTextLayout = { layout = it },
    )
}

private data class WordSweepGeometry(
    val word: dev.lad.domain.LyricWord,
    val nextWordTimeMs: Long?,
    val firstLine: Int,
    val lastLine: Int,
    val rtl: Boolean,
    val startEdge: Float,
    val endEdge: Float,
)

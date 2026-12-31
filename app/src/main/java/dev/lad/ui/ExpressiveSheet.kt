package dev.lad.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch

@Composable
internal fun ExpressiveSheet(onClose: () -> Unit, content: @Composable () -> Unit) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val animations = LocalLadSettings.current.animations
    val reveal = remember { Animatable(if (animations) 0f else 1f) }
    val dragOffset = remember { mutableFloatStateOf(0f) }
    val settleAnim = remember { Animatable(0f) }
    var dragging by remember { mutableStateOf(false) }
    var settleJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var closing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun close() {
        if (closing) return
        closing = true
        settleJob?.cancel()
        scope.launch {
            reveal.animateTo(0f, LadMotion.fastEffects(animations))
            onClose()
        }
    }
    LaunchedEffect(Unit) {
        reveal.animateTo(1f, LadMotion.defaultSpatial(animations))
    }
    Dialog(
        onDismissRequest = ::close,
        properties =
            DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val view = androidx.compose.ui.platform.LocalView.current
        LaunchedEffect(view) {
            (view.parent as? androidx.compose.ui.window.DialogWindowProvider)
                ?.window
                ?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        }
        val scrimColor = MaterialTheme.colorScheme.scrim
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier.matchParentSize()
                    .graphicsLayer {
                        val currentDrag = if (dragging) dragOffset.floatValue else settleAnim.value
                        val dragFade =
                            if (size.height > 0f) (1f - currentDrag / (size.height * 0.65f)).coerceIn(0f, 1f)
                            else 1f
                        alpha = (reveal.value.coerceIn(0f, 1f) * dragFade).coerceIn(0f, 1f)
                    }
                    .background(scrimColor.copy(alpha = .36f))
                    .clickable(onClick = ::close)
            )
            // safeDrawing already includes IME + system bars + cutout (avoid doubling with imePadding).
            BoxWithConstraints(
                Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
                contentAlignment = Alignment.BottomCenter,
            ) {
                Surface(
                    Modifier.widthIn(max = 640.dp)
                        .fillMaxWidth()
                        .heightIn(max = maxHeight * .94f)
                        .graphicsLayer {
                            val currentDrag = if (dragging) dragOffset.floatValue else settleAnim.value
                            translationY = (1f - reveal.value) * size.height + currentDrag
                            alpha = reveal.value.coerceIn(0f, 1f)
                        },
                    shape =
                        RoundedCornerShape(
                            topStart = 32.dp,
                            topEnd = 32.dp,
                            bottomStart = 20.dp,
                            bottomEnd = 20.dp,
                        ),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    Column {
                        Box(
                            Modifier.fillMaxWidth()
                                .height(32.dp)
                                .draggable(
                                    rememberDraggableState { amount ->
                                        dragging = true
                                        dragOffset.floatValue =
                                            (dragOffset.floatValue + amount).coerceAtLeast(0f)
                                    },
                                    Orientation.Vertical,
                                    onDragStarted = {
                                        val wasSettling = !dragging
                                        settleJob?.cancel()
                                        settleJob = null
                                        if (wasSettling) dragOffset.floatValue = settleAnim.value
                                        dragging = true
                                    },
                                    onDragStopped = { velocity ->
                                        val dismissedOffset = dragOffset.floatValue
                                        val distThreshold = with(density) { 80.dp.toPx() }
                                        val velThreshold = with(density) { 520.dp.toPx() }
                                        val shouldClose =
                                            velocity >= 0f &&
                                                (dismissedOffset > distThreshold || velocity > velThreshold)
                                        settleJob?.cancel()
                                        settleJob =
                                            scope.launch {
                                                settleAnim.snapTo(dismissedOffset)
                                                dragging = false
                                                if (shouldClose) {
                                                    close()
                                                } else {
                                                    settleAnim.animateTo(
                                                        0f,
                                                        LadMotion.defaultSpatial(animations),
                                                        initialVelocity = velocity,
                                                    )
                                                }
                                            }
                                    },
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                Modifier.size(32.dp, 4.dp)
                                    .background(
                                        MaterialTheme.colorScheme.onSurfaceVariant.copy(
                                            alpha = .4f
                                        ),
                                        androidx.compose.foundation.shape.CircleShape,
                                    )
                            )
                        }
                        content()
                    }
                }
            }
        }
    }
}

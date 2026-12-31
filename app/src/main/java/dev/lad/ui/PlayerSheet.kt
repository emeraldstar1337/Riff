package dev.lad.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import dev.lad.R
import dev.lad.i18n.rememberText
import kotlinx.coroutines.launch

@Composable
internal fun PlayerSheet(
    title: String,
    subtitle: String,
    tag: String,
    onClose: () -> Unit,
    content: @Composable BoxScope.() -> Unit,
) {
    val strings = rememberText()
    val animations = LocalLadSettings.current.animations
    val reveal = remember { Animatable(if (animations) 0f else 1f) }
    val dragOffset = remember { mutableFloatStateOf(0f) }
    val settleAnim = remember { Animatable(0f) }
    var dragging by remember { mutableStateOf(false) }
    var settleJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    var closing by remember { mutableStateOf(false) }
    fun close() {
        if (!closing) {
            closing = true
            settleJob?.cancel()
            scope.launch {
                reveal.animateTo(0f, LadMotion.fastEffects(animations))
                onClose()
            }
        }
    }
    LaunchedEffect(Unit) { reveal.animateTo(1f, LadMotion.defaultSpatial(animations)) }
    Dialog(
        onDismissRequest = ::close,
        properties =
            DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val view = LocalView.current
        LaunchedEffect(view) {
            (view.parent as? DialogWindowProvider)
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
                    .background(scrimColor.copy(alpha = 0.42f))
                    .clickable(onClick = ::close)
            )
            Box(
                Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
                contentAlignment = Alignment.BottomCenter,
            ) {
                Surface(
                    Modifier.widthIn(max = 640.dp)
                        .fillMaxWidth()
                        .fillMaxHeight(0.96f)
                        .graphicsLayer {
                            val currentDrag = if (dragging) dragOffset.floatValue else settleAnim.value
                            translationY = (1f - reveal.value) * size.height + currentDrag
                        }
                        .testTag("$tag-sheet"),
                    shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    Column(Modifier.fillMaxSize()) {
                        Box(
                            Modifier.fillMaxWidth()
                                .height(36.dp)
                                .testTag("$tag-handle")
                                .draggable(
                                    rememberDraggableState { delta ->
                                        dragging = true
                                        dragOffset.floatValue =
                                            (dragOffset.floatValue + delta).coerceAtLeast(0f)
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
                                        val distThreshold = with(density) { 96.dp.toPx() }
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
                                            alpha = 0.4f
                                        ),
                                        androidx.compose.foundation.shape.CircleShape,
                                    )
                            )
                        }
                        Row(
                            Modifier.fillMaxWidth()
                                .padding(start = 20.dp, end = 8.dp, bottom = 12.dp)
                                .testTag("$tag-header"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(
                                Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(title, style = MaterialTheme.typography.headlineSmall)
                                if (subtitle.isNotBlank())
                                    Text(
                                        subtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                            }
                            IconButton(::close, Modifier.size(48.dp)) {
                                Icon(
                                    Icons.Default.Close,
                                    strings.format(R.string.player_sheet_close, title),
                                )
                            }
                        }
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                        )
                        CompositionLocalProvider(LocalOverscrollFactory provides null) {
                            Box(
                                Modifier.fillMaxWidth()
                                    .weight(1f)
                                    .clipToBounds()
                                    .testTag("$tag-body"),
                                content = content,
                            )
                        }
                    }
                }
            }
        }
    }
}

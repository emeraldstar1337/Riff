@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.lad.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.lad.data.Settings
import dev.lad.data.Track
import dev.lad.domain.LrcParser
import dev.lad.domain.QueueEntry
import dev.lad.domain.QueueSnapshot
import dev.lad.playback.PlaybackState

private val previewSettings =
    Settings(
        theme = "dark",
        dynamicColor = false,
        accent = "amber",
        artworkColor = true,
        animations = true,
        ambientBackground = true,
        glowShapes = true,
        glowMotion = true,
        glowStrength = 1.25f,
        glowRadius = 1.1f,
        glowSaturation = 0.88f,
        shapeType = "mixed",
        shapeOpacity = 0.16f,
        seekStyle = "wave_bar",
    )

private val sampleTrack =
    Track(
        id = 1L,
        uri = "",
        title = "Клуб 18. Начало",
        artist = "PHARAOH",
        album = "PHUNERAL",
        albumId = 1L,
        durationMs = 160_000L,
        customArtwork = null,
        favorite = true,
    )

@Preview(widthDp = 390, heightDp = 760, showBackground = true, backgroundColor = 0xFF0C1013)
@Composable
fun LyricsWordSweepPreview() {
    val lines =
        LrcParser.parse(
            """
            [00:36.00]Сименс
            [00:38.50]Он остался всего один
            [00:41.00]Он был всего один
            [00:43.20]Он горел
            [00:44.80]Все это время
            [00:46.00]Но всё будет так, как должно быть
            [00:49.80]И это все как лабиринт
            [00:52.20]И я иду назад в угаре
            [00:55.00]Я еще не видел бога
            """.trimIndent()
        )
    LadTheme(previewSettings) {
        val scheme = coverScheme(Color(0xFFB58A4A), MaterialTheme.colorScheme)
        MaterialTheme(colorScheme = scheme) {
            Surface(color = scheme.surface) {
                AmbientBackdrop(
                    seed = Color(0xFFB58A4A),
                    enabled = true,
                    animations = false,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    Column(
                        Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        PlayerTabs(lyrics = true, onChange = {})
                        Column(
                            Modifier.weight(1f).lyricEdges(),
                            verticalArrangement =
                                Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
                        ) {
                            lines.forEachIndexed { idx, line ->
                                LyricLineText(
                                    line = line,
                                    active = idx == 5,
                                    positionMs = 48_100L,
                                    onClick = {},
                                    endTimeMs = lines.getOrNull(idx + 1)?.timeMs,
                                    distance = kotlin.math.abs(idx - 5),
                                    isPast = idx < 5,
                                )
                            }
                        }
                        ExpressivePlayerControls(
                            playing = true,
                            loading = false,
                            shuffle = true,
                            repeat = dev.lad.domain.RepeatMode.QUEUE,
                            lyricsTab = true,
                            queuePosition = 7,
                            queueSize = 49,
                            compactFooter = false,
                            mainButtonHeight = 72.dp,
                            animations = true,
                            onShuffle = {},
                            onPrevious = {},
                            onTogglePlay = {},
                            onNext = {},
                            onRepeat = {},
                            onOpenSound = {},
                            onToggleLyrics = {},
                            onOpenQueue = {},
                        )
                    }
                }
            }
        }
    }
}

@Preview(widthDp = 390, heightDp = 360, showBackground = true, backgroundColor = 0xFF0C1013)
@Composable
fun BottomBarAndMiniPlayerPreview() {
    val state =
        PlaybackState(
            current = sampleTrack,
            queue =
                QueueSnapshot(
                    source = listOf(1L),
                    entries = listOf(QueueEntry(1L, 0)),
                    index = 0,
                ),
            playing = true,
            positionMs = 64_000L,
            durationMs = 160_000L,
        )
    LadTheme(previewSettings.copy(accent = "violet")) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            Column(
                Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.Bottom),
            ) {
                MiniPlayer(
                    state = state,
                    onOpen = {},
                    onToggle = {},
                    onNext = {},
                )
                FloatingDock(
                    tabs = listOf("home", "library", "playlists", "stats"),
                    selected = "home",
                    onSelect = {},
                    navStyle = "dock",
                    statsBadge = true,
                )
                FloatingDock(
                    tabs = listOf("home", "library", "playlists", "stats"),
                    selected = "library",
                    onSelect = {},
                    navStyle = "bar",
                    statsBadge = true,
                )
            }
        }
    }
}

@Preview(widthDp = 390, heightDp = 640, showBackground = true, backgroundColor = 0xFF0C1013)
@Composable
fun AmbientGlowAndShapesPreview() {
    LadTheme(previewSettings.copy(accent = "rose")) {
        val scheme = coverScheme(Color(0xFFD94A6B), MaterialTheme.colorScheme)
        MaterialTheme(colorScheme = scheme) {
            Surface(color = scheme.surface) {
                AmbientBackdrop(
                    seed = Color(0xFFD94A6B),
                    enabled = true,
                    animations = false,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    Column(
                        Modifier.fillMaxSize().padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement =
                            Arrangement.spacedBy(24.dp, Alignment.CenterVertically),
                    ) {
                        PlayerTabs(lyrics = false, onChange = {})
                        Artwork(null, "After Hours", Modifier.size(252.dp), 28)
                        Column(Modifier.fillMaxWidth()) {
                            Text(
                                "Blinding Lights",
                                style = MaterialTheme.typography.headlineLarge,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                "The Weeknd",
                                style = MaterialTheme.typography.titleMedium,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                        ExpressivePlayerControls(
                            playing = false,
                            loading = false,
                            shuffle = false,
                            repeat = dev.lad.domain.RepeatMode.OFF,
                            lyricsTab = false,
                            queuePosition = 41,
                            queueSize = 158,
                            compactFooter = false,
                            mainButtonHeight = 72.dp,
                            animations = true,
                            onShuffle = {},
                            onPrevious = {},
                            onTogglePlay = {},
                            onNext = {},
                            onRepeat = {},
                            onOpenSound = {},
                            onToggleLyrics = {},
                            onOpenQueue = {},
                        )
                    }
                }
            }
        }
    }
}

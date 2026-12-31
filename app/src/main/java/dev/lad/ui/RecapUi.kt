@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.lad.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.lad.LadApplication
import dev.lad.R
import dev.lad.data.Settings
import dev.lad.data.Track
import dev.lad.i18n.TextResources
import dev.lad.i18n.rememberText
import dev.lad.statistics.*
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive

private data class SoundprintPalette(
    val bgTop: Color,
    val bgBottom: Color,
    val surfaceCard: Color,
    val surfaceCardElevated: Color,
    val accentPrimary: Color,
    val accentSecondary: Color,
    val accentContainer: Color,
    val inkOnAccent: Color,
    val inkPrimary: Color,
    val inkMuted: Color,
    val paperBg: Color,
    val paperContour: Color,
    val paperInk: Color,
    val paperAccent: Color,
)

private fun paletteFromSeed(seed: Color): SoundprintPalette {
    val hsl = FloatArray(3)
    androidx.core.graphics.ColorUtils.colorToHSL(seed.toArgb(), hsl)
    val hue = hsl[0]
    val sat = hsl[1]
    // Preserve monochrome covers gracefully with a subtle cool slate tint, otherwise keep true cover hue
    val effectiveHue = if (sat < 0.08f) 248f else hue
    val accentSat = if (sat < 0.08f) 0.24f else sat.coerceIn(0.46f, 0.84f)
    val surfaceSat = if (sat < 0.08f) 0.14f else (sat * 0.58f).coerceIn(0.24f, 0.54f)
    val secondaryHue = (effectiveHue + 46f) % 360f
    val secondarySat = (accentSat * 0.92f).coerceIn(0.40f, 0.80f)

    fun hslColor(h: Float, s: Float, l: Float): Color =
        Color(androidx.core.graphics.ColorUtils.HSLToColor(floatArrayOf(h, s, l)))

    // Ensure Slide 5 paperAccent satisfies WCAG >= 4.6:1 against both paperBg and pure White text
    val paperBgColor = hslColor(effectiveHue, (surfaceSat * 0.65f).coerceAtMost(0.38f), 0.955f)
    val paperBgArgb = paperBgColor.toArgb()
    val paperAccentSat = (accentSat * 0.85f).coerceIn(0.36f, 0.72f)
    var paperL = 0.38f
    var paperAccentInt =
        androidx.core.graphics.ColorUtils.HSLToColor(floatArrayOf(effectiveHue, paperAccentSat, paperL))
    while (
        paperL > 0.14f &&
            (androidx.core.graphics.ColorUtils.calculateContrast(paperAccentInt, android.graphics.Color.WHITE) < 4.6 ||
                androidx.core.graphics.ColorUtils.calculateContrast(paperAccentInt, paperBgArgb) < 4.6)
    ) {
        paperL -= 0.03f
        paperAccentInt =
            androidx.core.graphics.ColorUtils.HSLToColor(
                floatArrayOf(effectiveHue, paperAccentSat, paperL)
            )
    }

    return SoundprintPalette(
        bgTop = hslColor(effectiveHue, surfaceSat, 0.135f),
        bgBottom = hslColor(effectiveHue, (surfaceSat * 0.9f).coerceAtMost(0.48f), 0.075f),
        surfaceCard = hslColor(effectiveHue, surfaceSat, 0.195f),
        surfaceCardElevated = hslColor(effectiveHue, surfaceSat, 0.255f),
        accentPrimary = hslColor(effectiveHue, accentSat, 0.80f),
        accentSecondary = hslColor(secondaryHue, secondarySat, 0.79f),
        accentContainer = hslColor(effectiveHue, (surfaceSat * 1.15f).coerceAtMost(0.62f), 0.29f),
        inkOnAccent = hslColor(effectiveHue, (surfaceSat * 1.1f).coerceAtMost(0.55f), 0.11f),
        inkPrimary = hslColor(effectiveHue, 0.22f, 0.97f),
        inkMuted = hslColor(effectiveHue, 0.20f, 0.78f),
        paperBg = paperBgColor,
        paperContour = hslColor(effectiveHue, surfaceSat, 0.30f),
        paperInk = hslColor(effectiveHue, (surfaceSat * 0.95f).coerceAtMost(0.46f), 0.12f),
        paperAccent = Color(paperAccentInt),
    )
}

private fun soundprintPaletteFor(
    kind: RecapKind,
    label: String,
    coverSeed: Color?,
    appThemeSeed: Color,
    useArtworkColors: Boolean,
): SoundprintPalette {
    // 1. When "Artwork in recaps" is ON and the slide hero has artwork, fully adapt to the cover's HSL triad
    if (useArtworkColors && coverSeed != null) {
        return paletteFromSeed(coverSeed)
    }
    // 2. When artwork tinting is OFF, Seasons use distinct handcrafted seasonal palettes
    val lower = label.lowercase()
    if (kind == RecapKind.SEASON) {
        return when {
            lower.contains("winter") || lower.contains("зим") ->
                SoundprintPalette(
                    bgTop = Color(0xFF101B2B),
                    bgBottom = Color(0xFF09101B),
                    surfaceCard = Color(0xFF1A2A40),
                    surfaceCardElevated = Color(0xFF223652),
                    accentPrimary = Color(0xFF93E2FF),
                    accentSecondary = Color(0xFFCBB8FF),
                    accentContainer = Color(0xFF1F3C54),
                    inkOnAccent = Color(0xFF0A1A26),
                    inkPrimary = Color(0xFFF2FAFF),
                    inkMuted = Color(0xFFB3CDE0),
                    paperBg = Color(0xFFEDF7FC),
                    paperContour = Color(0xFF23435E),
                    paperInk = Color(0xFF0F2030),
                    paperAccent = Color(0xFF1F638A),
                )
            lower.contains("spring") || lower.contains("весн") ->
                SoundprintPalette(
                    bgTop = Color(0xFF11211A),
                    bgBottom = Color(0xFF0A1410),
                    surfaceCard = Color(0xFF1A3026),
                    surfaceCardElevated = Color(0xFF233F33),
                    accentPrimary = Color(0xFF95F0BC),
                    accentSecondary = Color(0xFFFFC9A3),
                    accentContainer = Color(0xFF1F4232),
                    inkOnAccent = Color(0xFF0C2217),
                    inkPrimary = Color(0xFFF2FFF7),
                    inkMuted = Color(0xFFB4D6C4),
                    paperBg = Color(0xFFEEF9F1),
                    paperContour = Color(0xFF214A38),
                    paperInk = Color(0xFF0F241B),
                    paperAccent = Color(0xFF1F6E4A),
                )
            lower.contains("summer") || lower.contains("лет") ->
                SoundprintPalette(
                    bgTop = Color(0xFF261612),
                    bgBottom = Color(0xFF160D0B),
                    surfaceCard = Color(0xFF38211B),
                    surfaceCardElevated = Color(0xFF472B23),
                    accentPrimary = Color(0xFFFFBC7A),
                    accentSecondary = Color(0xFFFF96AB),
                    accentContainer = Color(0xFF522E20),
                    inkOnAccent = Color(0xFF291209),
                    inkPrimary = Color(0xFFFFF6F0),
                    inkMuted = Color(0xFFE0C2B6),
                    paperBg = Color(0xFFFFF3EB),
                    paperContour = Color(0xFF6B3624),
                    paperInk = Color(0xFF2B140E),
                    paperAccent = Color(0xFFA84A24),
                )
            else ->
                SoundprintPalette(
                    bgTop = Color(0xFF231517),
                    bgBottom = Color(0xFF140C0E),
                    surfaceCard = Color(0xFF331F22),
                    surfaceCardElevated = Color(0xFF42282C),
                    accentPrimary = Color(0xFFF6B481),
                    accentSecondary = Color(0xFFEE9FB6),
                    accentContainer = Color(0xFF4D2B28),
                    inkOnAccent = Color(0xFF26120E),
                    inkPrimary = Color(0xFFFFF4F2),
                    inkMuted = Color(0xFFDCC0C3),
                    paperBg = Color(0xFFFDF2EE),
                    paperContour = Color(0xFF5E2F31),
                    paperInk = Color(0xFF291316),
                    paperAccent = Color(0xFF944134),
                )
        }
    }
    // 3. For Year & Current ("Right now"), adapt directly to the user's active app theme / system Monet accent
    return paletteFromSeed(appThemeSeed)
}

private val spacedNumberFormat =
    object : ThreadLocal<DecimalFormat>() {
        override fun initialValue(): DecimalFormat {
            val symbols = DecimalFormatSymbols().apply { groupingSeparator = '\u00A0' }
            return DecimalFormat("#,###", symbols)
        }
    }

private fun formatSpacedNumber(value: Long): String = spacedNumberFormat.get()!!.format(value)

private fun formatCompactDuration(ms: Long, strings: TextResources): String {
    val totalMin = (ms / 60_000L).coerceAtLeast(1L)
    val h = totalMin / 60L
    val m = totalMin % 60L
    return if (h > 0) strings.format(R.string.recap_duration_hm, h, m)
    else strings.format(R.string.recap_duration_m, m)
}

private fun formatClockDuration(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

private fun listeningMoodLabel(peakHour: Int, strings: TextResources): String =
    when (peakHour) {
        in 0..5 -> strings[R.string.recap_mood_night]
        in 6..11 -> strings[R.string.recap_mood_morning]
        in 12..17 -> strings[R.string.recap_mood_day]
        else -> strings[R.string.recap_mood_evening]
    }

private fun cleanRecapHeading(
    raw: String,
    kind: RecapKind,
    strings: TextResources,
): String =
    if (raw.contains(strings[R.string.demo])) {
        when (kind) {
            RecapKind.YEAR -> java.time.LocalDate.now().year.toString()
            RecapKind.SEASON ->
                "${strings.label(Season.SUMMER.label)} ${java.time.LocalDate.now().year}"
            RecapKind.CURRENT -> strings[R.string.current_recap_hero_title]
        }
    } else raw

@Composable
fun RecapScreen(
    stats: MusicStats,
    label: String,
    kind: RecapKind,
    onClose: () -> Unit,
    animations: Boolean,
    settings: Settings,
    tracks: List<Track> = emptyList(),
) {
    val strings = rememberText()
    val context = LocalContext.current
    val artistRepo = (context.applicationContext as? LadApplication)?.artistPhotos
    val slides =
        remember(stats, label, kind, strings) { RecapGenerator.slides(stats, label, kind, strings) }

    var currentPage by rememberSaveable { mutableIntStateOf(0) }
    var navDirection by remember { mutableIntStateOf(1) }
    val safePage = currentPage.coerceIn(0, slides.lastIndex)
    val currentSlide = slides[safePage]

    val topArtist = stats.artists.firstOrNull()
    val topArtistTracks =
        remember(topArtist?.name, tracks, settings.mergeArtists) {
            if (topArtist != null) tracksForArtist(topArtist.name, tracks, settings.mergeArtists)
            else emptyList()
        }
    val topArtistPhoto by
        produceState<String?>(
            if (topArtist != null && settings.artistPhotos) artistRepo?.peek(topArtist.name)?.image
            else null,
            topArtist?.name,
            topArtistTracks,
            settings.artistPhotos,
            artistRepo,
        ) {
            value =
                if (topArtist != null && settings.artistPhotos && artistRepo != null) {
                    artistRepo.peek(topArtist.name)?.image
                        ?: artistRepo.find(topArtist.name, topArtistTracks)?.image
                } else null
        }

    val coverForSeed =
        when (currentSlide.type) {
            RecapSlideType.TOP_ARTIST,
            RecapSlideType.ARTIST_MIX -> topArtistPhoto ?: topArtist?.artwork
            RecapSlideType.TOP_ALBUM -> stats.albums.firstOrNull()?.artwork
            else -> stats.tracks.firstOrNull()?.artwork
        }
    val coverSeed = artworkSeed(coverForSeed, settings.recapArtwork)
    val appThemeSeed = MaterialTheme.colorScheme.primary
    val rawPalette =
        remember(kind, label, coverSeed, appThemeSeed, settings.recapArtwork) {
            soundprintPaletteFor(kind, label, coverSeed, appThemeSeed, settings.recapArtwork)
        }
    val animAccentPrimary by
        animateColorAsState(
            rawPalette.accentPrimary,
            LadMotion.defaultEffects(animations),
            label = "sp acc1",
        )
    val animAccentSecondary by
        animateColorAsState(
            rawPalette.accentSecondary,
            LadMotion.defaultEffects(animations),
            label = "sp acc2",
        )
    val animCard by
        animateColorAsState(
            rawPalette.surfaceCard,
            LadMotion.defaultEffects(animations),
            label = "sp card",
        )
    val animCardElev by
        animateColorAsState(
            rawPalette.surfaceCardElevated,
            LadMotion.defaultEffects(animations),
            label = "sp card2",
        )
    val palette =
        rawPalette.copy(
            surfaceCard = animCard,
            surfaceCardElevated = animCardElev,
            accentPrimary = animAccentPrimary,
            accentSecondary = animAccentSecondary,
        )
    val isPaperSlide = currentSlide.type == RecapSlideType.ARTIST_MIX

    val targetTopBg = if (isPaperSlide) palette.paperBg else palette.bgTop
    val targetBottomBg = if (isPaperSlide) palette.paperBg else palette.bgBottom
    val animatedTopBg by
        animateColorAsState(targetTopBg, LadMotion.defaultEffects(animations), label = "sp top")
    val animatedBottomBg by
        animateColorAsState(targetBottomBg, LadMotion.defaultEffects(animations), label = "sp bot")
    val chromeColor by
        animateColorAsState(
            if (isPaperSlide) palette.paperInk else palette.inkPrimary,
            LadMotion.fastEffects(animations),
            label = "sp chrome",
        )

    var holding by remember { mutableStateOf(false) }
    val slideProgress = remember(safePage) { mutableFloatStateOf(if (animations) 0f else 1f) }

    fun stepForward() {
        if (safePage >= slides.lastIndex) onClose()
        else {
            navDirection = 1
            currentPage = safePage + 1
        }
    }

    fun stepBackward() {
        if (safePage > 0) {
            navDirection = -1
            currentPage = safePage - 1
        }
    }

    var shareOpen by remember { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current
    val view = LocalView.current
    val appSurfaceIsLight = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    if (!view.isInEditMode) {
        DisposableEffect(view, isPaperSlide, appSurfaceIsLight) {
            val window =
                (view.context as? android.app.Activity)?.window
                    ?: ((view.context as? android.content.ContextWrapper)?.baseContext as? android.app.Activity)?.window
            val controller = window?.let { WindowCompat.getInsetsController(it, view) }
            controller?.apply {
                isAppearanceLightStatusBars = isPaperSlide
                isAppearanceLightNavigationBars = isPaperSlide
            }
            onDispose {
                controller?.apply {
                    isAppearanceLightStatusBars = appSurfaceIsLight
                    isAppearanceLightNavigationBars = appSurfaceIsLight
                }
            }
        }
    }

    val latestHolding by rememberUpdatedState(holding)
    val latestShareOpen by rememberUpdatedState(shareOpen)
    LaunchedEffect(safePage, animations, lifecycleOwner) {
        if (!animations) {
            slideProgress.floatValue = 1f
            return@LaunchedEffect
        }
        val totalMs = if (currentSlide.type == RecapSlideType.FINALE) 11_000f else 7_500f
        var elapsedMs = 0f
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var prevNanos = 0L
            while (
                isActive &&
                    (currentCoroutineContext()[MotionDurationScale]?.scaleFactor ?: 1f) > 0f
            ) {
                if (latestHolding || latestShareOpen) {
                    prevNanos = 0L
                    kotlinx.coroutines.delay(50L)
                    continue
                }
                withFrameNanos { now ->
                    val dtMs =
                        if (prevNanos == 0L) 16f
                        else ((now - prevNanos) / 1_000_000f).coerceIn(0f, 80f)
                    prevNanos = now
                    if (!latestHolding && !latestShareOpen) {
                        elapsedMs += dtMs
                        slideProgress.floatValue = (elapsedMs / totalMs).coerceIn(0f, 1f)
                    }
                }
                if (elapsedMs >= totalMs) {
                    if (safePage < slides.lastIndex) {
                        navDirection = 1
                        currentPage = safePage + 1
                    }
                    break
                }
            }
        }
    }

    val latestStepForward by rememberUpdatedState(::stepForward)
    val latestStepBackward by rememberUpdatedState(::stepBackward)

    Surface(Modifier.fillMaxSize(), color = animatedBottomBg, contentColor = chromeColor) {
        Box(
            Modifier.fillMaxSize()
                .background(Brush.verticalGradient(listOf(animatedTopBg, animatedBottomBg)))
        ) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                // Top Story Progress Bars
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    slides.indices.forEach { i ->
                        val trackColor =
                            if (isPaperSlide) palette.paperInk.copy(alpha = 0.16f)
                            else Color.White.copy(alpha = 0.18f)
                        val fillColor =
                            if (isPaperSlide) palette.paperAccent else palette.accentPrimary
                        Canvas(Modifier.weight(1f).height(4.dp).clip(CircleShape)) {
                            drawRect(trackColor)
                            val fill =
                                when {
                                    i < safePage -> 1f
                                    i > safePage -> 0f
                                    else -> slideProgress.floatValue
                                }
                            if (fill > 0f) {
                                drawRect(fillColor, size = size.copy(width = size.width * fill))
                            }
                        }
                    }
                }

                // Clean Top Header Chrome
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Surface(
                        modifier = Modifier.weight(1f, fill = false),
                        shape = CircleShape,
                        color =
                            if (isPaperSlide) palette.paperInk.copy(alpha = 0.08f)
                            else palette.surfaceCard,
                        contentColor = chromeColor,
                    ) {
                        Row(
                            Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                when (kind) {
                                    RecapKind.CURRENT -> Icons.Default.Bolt
                                    RecapKind.SEASON -> Icons.Default.WbSunny
                                    RecapKind.YEAR -> Icons.Default.GraphicEq
                                },
                                null,
                                Modifier.size(15.dp),
                                tint =
                                    if (isPaperSlide) palette.paperAccent
                                    else palette.accentPrimary,
                            )
                            Text(
                                if (label.contains(strings[R.string.demo]))
                                    strings[R.string.demo_sample_data]
                                else strings.format(R.string.statistics_screens_lad, label),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Spacer(Modifier.width(4.dp))
                    Surface(
                        shape = CircleShape,
                        color =
                            if (isPaperSlide) palette.paperInk.copy(alpha = 0.09f)
                            else palette.surfaceCard,
                        contentColor = chromeColor,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RecapShareButton(
                                stats,
                                currentSlide,
                                label,
                                tracks,
                                onBusyChange = { shareOpen = it },
                            )
                            IconButton(onClick = onClose, modifier = Modifier.size(48.dp)) {
                                Icon(
                                    Icons.Default.Close,
                                    strings[R.string.close_recap],
                                    Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                }

                // Story Stage (Unified single pointerInput: Press-Hold, Swipe, and Tap Left/Right)
                Box(
                    Modifier.weight(1f)
                        .fillMaxWidth()
                        .pointerInput(Unit) {
                            val swipeThreshold = 42.dp.toPx()
                            val touchSlop = viewConfiguration.touchSlop
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val downTime = down.uptimeMillis
                                val startPos = down.position
                                var totalDx = 0f
                                var totalDy = 0f
                                var dragged = false
                                holding = true
                                try {
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val change =
                                            event.changes.firstOrNull { it.id == down.id }
                                                ?: event.changes.firstOrNull()
                                                ?: break
                                        if (!change.pressed) {
                                            val holdDuration = change.uptimeMillis - downTime
                                            if (dragged) {
                                                if (totalDx < -swipeThreshold) latestStepForward()
                                                else if (totalDx > swipeThreshold) latestStepBackward()
                                            } else if (holdDuration < 260L) {
                                                if (startPos.x < size.width * 0.28f)
                                                    latestStepBackward()
                                                else latestStepForward()
                                            }
                                            break
                                        }
                                        val delta = change.position - change.previousPosition
                                        totalDx += delta.x
                                        totalDy += delta.y
                                        if (!dragged && abs(totalDx) > touchSlop && abs(totalDx) > abs(totalDy)) {
                                            dragged = true
                                        }
                                        if (dragged) change.consume()
                                    }
                                } finally {
                                    holding = false
                                }
                            }
                        }
                ) {
                    AnimatedContent(
                        targetState = safePage,
                        modifier = Modifier.fillMaxSize(),
                        transitionSpec = {
                            val sign = if (navDirection >= 0) 1 else -1
                            (fadeIn(LadMotion.defaultEffects(animations)) +
                                    slideInHorizontally(LadMotion.defaultSpatial(animations)) {
                                        it / 7 * sign
                                    } +
                                    scaleIn(
                                        LadMotion.defaultSpatial(animations),
                                        initialScale = 0.96f,
                                    ))
                                .togetherWith(
                                    fadeOut(LadMotion.fastEffects(animations)) +
                                        slideOutHorizontally(LadMotion.defaultSpatial(animations)) {
                                            -it / 9 * sign
                                        }
                                )
                        },
                        label = "soundprint stage",
                    ) { pageIdx ->
                        val slide = slides[pageIdx]
                        when (slide.type) {
                            RecapSlideType.HERO ->
                                SoundprintHeroSlide(
                                    slide = slide,
                                    stats = stats,
                                    kind = kind,
                                    palette = palette,
                                    animations = animations,
                                    strings = strings,
                                )
                            RecapSlideType.TIME ->
                                SoundprintPulseSlide(
                                    slide = slide,
                                    stats = stats,
                                    palette = palette,
                                    animations = animations,
                                    strings = strings,
                                )
                            RecapSlideType.TOP_TRACK ->
                                SoundprintTopTrackSlide(
                                    slide = slide,
                                    palette = palette,
                                    animations = animations,
                                    strings = strings,
                                )
                            RecapSlideType.TOP_ARTIST ->
                                SoundprintTopArtistSlide(
                                    slide = slide,
                                    palette = palette,
                                    tracks = tracks,
                                    settings = settings,
                                    animations = animations,
                                    strings = strings,
                                )
                            RecapSlideType.ARTIST_MIX ->
                                SoundprintConstellationSlide(
                                    slide = slide,
                                    stats = stats,
                                    palette = palette,
                                    tracks = tracks,
                                    settings = settings,
                                    strings = strings,
                                )
                            RecapSlideType.TOP_ALBUM ->
                                SoundprintRecordCrateSlide(
                                    slide = slide,
                                    palette = palette,
                                    animations = animations,
                                    strings = strings,
                                )
                            RecapSlideType.FINALE ->
                                SoundprintPassportSlide(
                                    slide = slide,
                                    stats = stats,
                                    label = cleanRecapHeading(label, kind, strings),
                                    palette = palette,
                                    tracks = tracks,
                                    settings = settings,
                                    animations = animations,
                                    strings = strings,
                                )
                        }
                    }
                }

                // Bottom Expressive Controls
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val backBg =
                        if (isPaperSlide) palette.paperInk.copy(alpha = 0.10f)
                        else palette.surfaceCard
                    IconButton(
                        onClick = ::stepBackward,
                        enabled = safePage > 0,
                        modifier = Modifier.size(46.dp).clip(CircleShape).background(backBg),
                    ) {
                        Icon(
                            Icons.Default.ChevronLeft,
                            strings[R.string.back],
                            tint = chromeColor.copy(alpha = if (safePage > 0) 1f else 0.32f),
                        )
                    }
                    Row(
                        Modifier.weight(1f),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        slides.indices.forEach { idx ->
                            val selected = idx == safePage
                            val w by
                                animateDpAsState(
                                    if (selected) 24.dp else 7.dp,
                                    LadMotion.fastSpatial(animations),
                                    label = "chapter pill",
                                )
                            Box(
                                Modifier.padding(horizontal = 3.dp)
                                    .width(w)
                                    .height(7.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (selected) {
                                            if (isPaperSlide) palette.paperAccent
                                            else palette.accentPrimary
                                        } else chromeColor.copy(alpha = 0.25f)
                                    )
                                    .clickable {
                                        navDirection = if (idx >= safePage) 1 else -1
                                        currentPage = idx
                                    }
                            )
                        }
                    }
                    val isFinal = safePage == slides.lastIndex
                    Button(
                        onClick = ::stepForward,
                        modifier = Modifier.height(46.dp),
                        contentPadding = PaddingValues(horizontal = 20.dp),
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor =
                                    if (isPaperSlide) palette.paperInk else palette.accentPrimary,
                                contentColor =
                                    if (isPaperSlide) palette.paperBg else palette.inkOnAccent,
                            ),
                        shapes = ButtonDefaults.shapes(),
                    ) {
                        Text(
                            if (isFinal) strings[R.string.done]
                            else strings[R.string.statistics_screens_next],
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.labelLarge,
                        )
                        Spacer(Modifier.width(5.dp))
                        Icon(
                            if (isFinal) Icons.Default.Check
                            else Icons.AutoMirrored.Filled.ArrowForward,
                            null,
                            Modifier.size(16.dp),
                        )
                    }
                }
            }
        }
    }
}

/** Clean M3E Eyebrow Tag with subtle leading shape dot (Riff's own editorial signature). */
@Composable
private fun SoundprintEyebrow(
    text: String,
    accent: Color,
    container: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = container,
        contentColor = contentColor,
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(accent))
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Slide 1 — Riff Soundprint Opener:
 * Flowing multi-harmonic acoustic sine ribbons + asymmetric 3-cover triptych
 * + giant Display period + connected 3-cell M3E Segmented Stat Bar.
 */
@Composable
private fun SoundprintHeroSlide(
    slide: RecapSlide,
    stats: MusicStats,
    kind: RecapKind,
    palette: SoundprintPalette,
    animations: Boolean,
    strings: TextResources,
) {
    val infinite = rememberInfiniteTransition(label = "wave phase")
    val phase by
        if (animations)
            infinite.animateFloat(
                initialValue = 0f,
                targetValue = (2.0 * PI).toFloat(),
                animationSpec = infiniteRepeatable(tween(6400, easing = LinearEasing)),
                label = "sine wave",
            )
        else remember { mutableFloatStateOf(0.8f) }

    val top1 = stats.tracks.getOrNull(0)
    val top2 = stats.tracks.getOrNull(1)
    val top3 = stats.tracks.getOrNull(2)
    val heading = remember(slide.value, kind, strings) { cleanRecapHeading(slide.value, kind, strings) }

    Box(Modifier.fillMaxSize()) {
        // Flowing Acoustic Sine-Wave Ribbons (echoing Riff's wavy seek bar)
        Canvas(
            Modifier.fillMaxWidth()
                .fillMaxHeight(0.62f)
                .align(Alignment.TopCenter)
                .clipToBounds()
        ) {
            val w = size.width
            val h = size.height
            val waves =
                listOf(
                    Triple(0.32f, 26.dp.toPx(), palette.accentPrimary.copy(alpha = 0.24f)),
                    Triple(0.50f, 34.dp.toPx(), palette.accentSecondary.copy(alpha = 0.20f)),
                    Triple(0.68f, 22.dp.toPx(), palette.accentPrimary.copy(alpha = 0.14f)),
                )
            waves.forEachIndexed { idx, (yFrac, amp, color) ->
                val p = Path()
                val baseY = h * yFrac
                val freq = 2.1f + idx * 0.55f
                val step = 18f
                var x = 0f
                var first = true
                while (x <= w + step) {
                    val norm = x / w
                    val y = baseY + sin(norm * freq * 2f * PI + phase + idx * 1.4f).toFloat() * amp
                    if (first) {
                        p.moveTo(x, y)
                        first = false
                    } else {
                        p.lineTo(x, y)
                    }
                    x += step
                }
                drawPath(
                    p,
                    color = color,
                    style = Stroke(width = (10 - idx * 2).dp.toPx(), cap = StrokeCap.Round),
                )
            }
        }

        Column(
            Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // Asymmetric 3-Cover Triptych Hero
            Box(
                Modifier.fillMaxWidth().weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Main hero cover (#1) framed with subtle M3E tonal border
                    Surface(
                        Modifier.size(204.dp),
                        shape = RoundedCornerShape(34.dp),
                        color = palette.surfaceCardElevated,
                        border = BorderStroke(2.dp, palette.accentPrimary.copy(alpha = 0.35f)),
                    ) {
                        if (top1 != null) {
                            Artwork(top1.artwork, top1.name, Modifier.fillMaxSize(), 0)
                        } else {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Default.GraphicEq,
                                    null,
                                    tint = palette.accentPrimary,
                                    modifier = Modifier.size(64.dp),
                                )
                            }
                        }
                    }
                    // Stacked side organic cutouts (#2 Flower + #3 Clover)
                    if (top2 != null || top3 != null) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            if (top2 != null) {
                                Box(Modifier.size(96.dp).clip(FlowerShape)) {
                                    Artwork(top2.artwork, top2.name, Modifier.fillMaxSize(), 0)
                                }
                            }
                            if (top3 != null) {
                                Box(Modifier.size(92.dp).clip(CloverShape)) {
                                    Artwork(top3.artwork, top3.name, Modifier.fillMaxSize(), 0)
                                }
                            }
                        }
                    }
                }
            }

            // Editorial Title + 3-Cell M3E Segmented Stat Bar
            Column(
                Modifier.fillMaxWidth().padding(bottom = 4.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                SoundprintEyebrow(
                    text = slide.title,
                    accent = palette.accentSecondary,
                    container = palette.surfaceCard,
                    contentColor = palette.inkPrimary,
                )
                val heroSize =
                    when {
                        heading.length <= 4 -> 84.sp
                        heading.length <= 8 -> 60.sp
                        heading.length <= 13 -> 46.sp
                        else -> 38.sp
                    }
                Text(
                    text = heading,
                    style =
                        MaterialTheme.typography.displayLarge.copy(
                            fontSize = heroSize,
                            lineHeight = heroSize * 1.0f,
                            letterSpacing = (-2.2).sp,
                            fontFeatureSettings = "tnum",
                        ),
                    fontWeight = FontWeight.Black,
                    color = palette.accentPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )

                // Connected 3-Cell Segmented Stat Strip (M3 Expressive)
                val cells =
                    listOf(
                        formatSpacedNumber(stats.plays.toLong()) to
                            strings.plural(R.plurals.plays, stats.plays),
                        formatSpacedNumber(stats.uniqueArtists.toLong()) to
                            strings[R.string.statistics_screens_artists],
                        formatSpacedNumber(stats.uniqueAlbums.toLong()) to
                            strings[R.string.albums],
                    )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    cells.forEachIndexed { idx, (num, cap) ->
                        val cellShape =
                            when (idx) {
                                0 ->
                                    RoundedCornerShape(
                                        topStart = 22.dp,
                                        bottomStart = 22.dp,
                                        topEnd = 6.dp,
                                        bottomEnd = 6.dp,
                                    )
                                cells.lastIndex ->
                                    RoundedCornerShape(
                                        topStart = 6.dp,
                                        bottomStart = 6.dp,
                                        topEnd = 22.dp,
                                        bottomEnd = 22.dp,
                                    )
                                else -> RoundedCornerShape(6.dp)
                            }
                        Surface(
                            Modifier.weight(1f),
                            shape = cellShape,
                            color = if (idx == 0) palette.accentContainer else palette.surfaceCard,
                            contentColor = palette.inkPrimary,
                        ) {
                            Column(
                                Modifier.padding(horizontal = 12.dp, vertical = 14.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    num,
                                    style =
                                        MaterialTheme.typography.titleLarge.copy(
                                            fontFeatureSettings = "tnum"
                                        ),
                                    fontWeight = FontWeight.Black,
                                    color =
                                        if (idx == 0) palette.accentPrimary
                                        else palette.inkPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    cap,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.inkMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Slide 2 — Listening Pulse:
 * Giant editorial minute counter + mood pill + 24-hour vertical M3E capsule equalizer
 * highlighting your peak listening hours + wavy Riff accent footer.
 */
@Composable
private fun SoundprintPulseSlide(
    slide: RecapSlide,
    stats: MusicStats,
    palette: SoundprintPalette,
    animations: Boolean,
    strings: TextResources,
) {
    val minutes = stats.totalMs / 60_000L
    var started by remember(slide) { mutableStateOf(!animations) }
    LaunchedEffect(slide, animations) { started = true }
    val roll by
        animateFloatAsState(
            targetValue = if (started) 1f else 0f,
            animationSpec = if (animations) tween(900, easing = FastOutSlowInEasing) else snap(),
            label = "minutes roll",
        )
    val shownMinutes = (minutes * roll).roundToLong()

    Column(
        Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        // Upper Hero Counter Card
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SoundprintEyebrow(
                text = slide.title,
                accent = palette.accentPrimary,
                container = palette.surfaceCard,
                contentColor = palette.inkPrimary,
            )
            Text(
                text = formatSpacedNumber(shownMinutes),
                style =
                    MaterialTheme.typography.displayLarge.copy(
                        fontSize = if (shownMinutes >= 100_000) 56.sp else 72.sp,
                        lineHeight = 76.sp,
                        letterSpacing = (-2.2).sp,
                        fontFeatureSettings = "tnum",
                    ),
                fontWeight = FontWeight.Black,
                color = palette.accentPrimary,
                maxLines = 1,
            )
            Text(
                text = slide.caption,
                style = MaterialTheme.typography.titleMedium,
                color = palette.inkMuted,
                fontWeight = FontWeight.SemiBold,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(
                    shape = CircleShape,
                    color = palette.accentPrimary,
                    contentColor = palette.inkOnAccent,
                ) {
                    Text(
                        formatCompactDuration(stats.totalMs, strings),
                        Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                        style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                        fontWeight = FontWeight.Bold,
                    )
                }
                Surface(
                    shape = CircleShape,
                    color = palette.accentSecondary,
                    contentColor = palette.inkOnAccent,
                ) {
                    Text(
                        listeningMoodLabel(stats.favoriteHour, strings),
                        Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }

        // 24-Hour Capsule Equalizer Bento Card
        Surface(
            Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(32.dp),
            color = palette.surfaceCard,
        ) {
            Column(
                Modifier.fillMaxWidth().padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        strings[R.string.time_for_music],
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = palette.inkPrimary,
                    )
                    Surface(
                        shape = CircleShape,
                        color = palette.accentContainer,
                        contentColor = palette.accentPrimary,
                    ) {
                        Text(
                            strings.format(R.string.recap_peak_hour_chip, stats.favoriteHour),
                            Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            style =
                                MaterialTheme.typography.labelMedium.copy(
                                    fontFeatureSettings = "tnum"
                                ),
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }

                val hours = stats.hours.ifEmpty { List(24) { 0L } }
                val maxH = (hours.maxOrNull() ?: 1L).coerceAtLeast(1L)
                Canvas(Modifier.fillMaxWidth().height(152.dp).clipToBounds()) {
                    val gap = 4.dp.toPx()
                    val barW = ((size.width - gap * 23f) / 24f).coerceAtLeast(2f)
                    val radius = CornerRadius(barW / 2f, barW / 2f)
                    // Subtle reference guide lines
                    listOf(0.25f, 0.55f, 0.85f).forEach { frac ->
                        drawLine(
                            color = Color.White.copy(alpha = 0.06f),
                            start = Offset(0f, size.height * frac),
                            end = Offset(size.width, size.height * frac),
                            strokeWidth = 1.dp.toPx(),
                        )
                    }
                    hours.forEachIndexed { h, value ->
                        val norm = (value.toFloat() / maxH).coerceAtLeast(0.08f) * roll
                        val barH = (size.height * norm).coerceAtLeast(barW)
                        val left = h * (barW + gap)
                        val isPeak = h == stats.favoriteHour
                        val isHot = value.toFloat() / maxH >= 0.65f
                        val barColor =
                            when {
                                isPeak -> palette.accentSecondary
                                isHot -> palette.accentPrimary
                                else -> palette.accentPrimary.copy(alpha = 0.30f)
                            }
                        drawRoundRect(
                            color = barColor,
                            topLeft = Offset(left, size.height - barH),
                            size = Size(barW, barH),
                            cornerRadius = radius,
                        )
                    }
                }

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    listOf("00:00", "06:00", "12:00", "18:00", "23:00").forEach { tick ->
                        Text(
                            tick,
                            style =
                                MaterialTheme.typography.labelSmall.copy(
                                    fontFeatureSettings = "tnum"
                                ),
                            color = palette.inkMuted,
                        )
                    }
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            LinearWavyProgressIndicator(
                progress = { 1f },
                modifier = Modifier.fillMaxWidth().height(12.dp),
                color = palette.accentSecondary,
                trackColor = palette.accentSecondary.copy(alpha = 0.16f),
                amplitude = { if (animations) 0.9f else 0.6f },
                wavelength = 32.dp,
            )
            Text(
                strings.format(
                    R.string.recap_time_footnote,
                    strings.plural(
                        R.plurals.play_count,
                        stats.plays,
                        formatSpacedNumber(stats.plays.toLong()),
                    ),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkMuted.copy(alpha = 0.8f),
                maxLines = 2,
            )
        }
    }
}

/**
 * Slide 3 — Top Track ("Riff Magazine Card"):
 * Lush tonal hero card with Cookie artwork + live Riff 7-bar capsule equalizer
 * + M3E Segmented #2-#4 track stack with relative listening-share bars.
 */
@Composable
private fun SoundprintTopTrackSlide(
    slide: RecapSlide,
    palette: SoundprintPalette,
    animations: Boolean,
    strings: TextResources,
) {
    val lead = slide.ranking.firstOrNull()
    val others = slide.ranking.drop(1).take(3)
    val maxMs = (lead?.listenedMs ?: 1L).coerceAtLeast(1L)

    val infinite = rememberInfiniteTransition(label = "mini eq")
    val eqPhase by
        if (animations)
            infinite.animateFloat(
                initialValue = 0f,
                targetValue = (2.0 * PI).toFloat(),
                animationSpec = infiniteRepeatable(tween(2200, easing = LinearEasing)),
                label = "eq bars",
            )
        else remember { mutableFloatStateOf(0.5f) }

    Column(
        Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Riff Magazine Hero Card for #1 Track
        Surface(
            Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(34.dp),
            color = palette.surfaceCard,
        ) {
            Column(
                Modifier.fillMaxWidth().padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SoundprintEyebrow(
                        text = slide.title,
                        accent = palette.accentSecondary,
                        container = palette.accentContainer,
                        contentColor = palette.inkPrimary,
                    )
                    // Signature Riff Mini Equalizer Capsule
                    Surface(
                        shape = CircleShape,
                        color = palette.bgTop,
                    ) {
                        Canvas(Modifier.padding(horizontal = 10.dp, vertical = 7.dp).size(44.dp, 16.dp)) {
                            val bars = 7
                            val gap = 3.dp.toPx()
                            val bw = (size.width - gap * (bars - 1)) / bars
                            for (i in 0 until bars) {
                                val f =
                                    (0.35f + 0.65f * ((sin(eqPhase + i * 0.9f) + 1f) * 0.5f))
                                        .coerceIn(0.25f, 1f)
                                val bh = size.height * f
                                drawRoundRect(
                                    color = if (i % 2 == 0) palette.accentPrimary else palette.accentSecondary,
                                    topLeft = Offset(i * (bw + gap), (size.height - bh) / 2f),
                                    size = Size(bw, bh),
                                    cornerRadius = CornerRadius(bw / 2f, bw / 2f),
                                )
                            }
                        }
                    }
                }

                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(132.dp)) {
                        Box(Modifier.fillMaxSize().clip(CookieShape)) {
                            if (lead != null) {
                                Artwork(lead.artwork, lead.name, Modifier.fillMaxSize(), 0)
                            } else {
                                Box(
                                    Modifier.fillMaxSize().background(palette.accentContainer),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(Icons.Default.MusicNote, null, tint = palette.accentPrimary)
                                }
                            }
                        }
                        Surface(
                            Modifier.align(Alignment.TopStart).size(34.dp),
                            shape = SunnyShape,
                            color = palette.accentSecondary,
                            contentColor = palette.inkOnAccent,
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text("1", fontWeight = FontWeight.Black, style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            slide.value,
                            style =
                                MaterialTheme.typography.headlineMedium.copy(
                                    fontSize = if (slide.value.length <= 16) 28.sp else 22.sp,
                                    lineHeight = 30.sp,
                                    letterSpacing = (-0.6).sp,
                                ),
                            fontWeight = FontWeight.Black,
                            color = palette.inkPrimary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (lead != null) {
                            Text(
                                lead.detail,
                                style = MaterialTheme.typography.titleSmall,
                                color = palette.accentPrimary,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Surface(
                                    shape = CircleShape,
                                    color = palette.accentPrimary,
                                    contentColor = palette.inkOnAccent,
                                ) {
                                    Text(
                                        strings.plural(R.plurals.times_count, lead.plays, lead.plays),
                                        Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                                Surface(
                                    shape = CircleShape,
                                    color = palette.surfaceCardElevated,
                                    contentColor = palette.inkPrimary,
                                ) {
                                    Text(
                                        formatCompactDuration(lead.listenedMs, strings),
                                        Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // M3E Segmented #2-#4 Track List with Relative Share Gauges
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            others.forEachIndexed { idx, r ->
                SegmentedShareRankCard(
                    rankNumber = idx + 2,
                    index = idx,
                    total = others.size,
                    title = r.name,
                    subtitle =
                        "${strings.plural(R.plurals.times_count, r.plays, r.plays)} · ${formatClockDuration(r.listenedMs)}",
                    shareFraction = (r.listenedMs.toFloat() / maxMs).coerceIn(0.12f, 1f),
                    palette = palette,
                ) {
                    Artwork(r.artwork, r.name, Modifier.size(46.dp), 12)
                }
            }
        }
    }
}

/**
 * Slide 4 — Top Artist ("Signature Voice"):
 * Oversized editorial watermarked numeral behind a halo-framed FlowerShape Deezer portrait
 * + compact segmented #2-#5 artists with real Deezer photos and share gauges.
 */
@Composable
private fun SoundprintTopArtistSlide(
    slide: RecapSlide,
    palette: SoundprintPalette,
    tracks: List<Track>,
    settings: Settings,
    animations: Boolean,
    strings: TextResources,
) {
    val lead = slide.ranking.firstOrNull()
    val others = slide.ranking.drop(1).take(4)
    val maxMs = (lead?.listenedMs ?: 1L).coerceAtLeast(1L)
    val avatarShapes = listOf(CircleShape, CookieShape, CloverShape, RoundedCornerShape(14.dp))

    Column(
        Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Spotlight Duotone Card with Watermark #1 & Framed Flower Portrait
        Surface(
            Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(34.dp),
            color = palette.surfaceCard,
        ) {
            Box(Modifier.fillMaxWidth().clipToBounds()) {
                // Subtle oversized architectural watermark numeral in corner
                Text(
                    "#1",
                    style =
                        MaterialTheme.typography.displayLarge.copy(
                            fontSize = 156.sp,
                            letterSpacing = (-8).sp,
                        ),
                    fontWeight = FontWeight.Black,
                    color = palette.accentPrimary.copy(alpha = 0.08f),
                    modifier = Modifier.align(Alignment.TopEnd).offset(x = 12.dp, y = (-24).dp),
                )
                Column(
                    Modifier.fillMaxWidth().padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    SoundprintEyebrow(
                        text = slide.title,
                        accent = palette.accentPrimary,
                        container = palette.accentContainer,
                        contentColor = palette.inkPrimary,
                    )
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (lead != null) {
                            val leadTracks =
                                remember(lead.name, tracks, settings.mergeArtists) {
                                    tracksForArtist(lead.name, tracks, settings.mergeArtists)
                                }
                            Box(Modifier.size(134.dp), contentAlignment = Alignment.Center) {
                                // Crisp halo ring around FlowerShape portrait
                                Box(
                                    Modifier.fillMaxSize()
                                        .border(2.dp, palette.accentSecondary.copy(alpha = 0.6f), FlowerShape)
                                        .padding(5.dp)
                                        .clip(FlowerShape)
                                ) {
                                    ArtistPortrait(
                                        name = lead.name,
                                        tracks = leadTracks,
                                        modifier = Modifier.fillMaxSize(),
                                        round = 0,
                                        fallbackArtwork = lead.artwork.ifBlank { null },
                                    )
                                }
                            }
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                slide.value,
                                style =
                                    MaterialTheme.typography.headlineLarge.copy(
                                        fontSize = if (slide.value.length <= 12) 34.sp else 26.sp,
                                        lineHeight = 34.sp,
                                        letterSpacing = (-0.8).sp,
                                    ),
                                fontWeight = FontWeight.Black,
                                color = palette.accentPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (lead != null) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Surface(
                                        shape = CircleShape,
                                        color = palette.accentSecondary,
                                        contentColor = palette.inkOnAccent,
                                    ) {
                                        Text(
                                            strings.plural(R.plurals.times_count, lead.plays, lead.plays),
                                            Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                        )
                                    }
                                    Surface(
                                        shape = CircleShape,
                                        color = palette.surfaceCardElevated,
                                        contentColor = palette.inkPrimary,
                                    ) {
                                        Text(
                                            formatCompactDuration(lead.listenedMs, strings),
                                            Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Segmented #2-#5 Artists Stack
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            others.forEachIndexed { idx, r ->
                val artistTrackList =
                    remember(r.name, tracks, settings.mergeArtists) {
                        tracksForArtist(r.name, tracks, settings.mergeArtists)
                    }
                val shape = avatarShapes[idx % avatarShapes.size]
                SegmentedShareRankCard(
                    rankNumber = idx + 2,
                    index = idx,
                    total = others.size,
                    title = r.name,
                    subtitle =
                        "${strings.plural(R.plurals.times_count, r.plays, r.plays)} · ${formatClockDuration(r.listenedMs)}",
                    shareFraction = (r.listenedMs.toFloat() / maxMs).coerceIn(0.14f, 1f),
                    palette = palette,
                ) {
                    Box(Modifier.size(44.dp).clip(shape)) {
                        ArtistPortrait(
                            name = r.name,
                            tracks = artistTrackList,
                            modifier = Modifier.fillMaxSize(),
                            round = 0,
                            fallbackArtwork = r.artwork.ifBlank { null },
                        )
                    }
                }
            }
        }
    }
}

/**
 * Slide 5 — Sound Constellation (Warm Paper-Light Contrast Poster):
 * Smooth topographic acoustic contour waves (ZERO zigzags!) + architectural Bento portrait mosaic
 * with micro-labels on top 3 artists + connected dark segmented count pills.
 */
@Composable
private fun SoundprintConstellationSlide(
    slide: RecapSlide,
    stats: MusicStats,
    palette: SoundprintPalette,
    tracks: List<Track>,
    settings: Settings,
    strings: TextResources,
) {
    val mixArtists = slide.ranking.take(9)
    val shapes = listOf(CookieShape, FlowerShape, CloverShape, RoundedCornerShape(22.dp), CircleShape, SunnyShape)

    Box(Modifier.fillMaxSize()) {
        // Cached smooth topographic acoustic contour curves
        Box(
            Modifier.fillMaxSize().clipToBounds().drawWithCache {
                val curves = Path()
                val rows = 9
                val w = size.width
                val h = size.height
                for (r in 0 until rows) {
                    val baseY = h * (0.10f + r * 0.082f)
                    val amp = (14 + (r % 3) * 8).dp.toPx()
                    curves.moveTo(-20f, baseY)
                    curves.cubicTo(
                        w * 0.28f,
                        baseY - amp,
                        w * 0.68f,
                        baseY + amp,
                        w + 20f,
                        baseY - amp * 0.35f,
                    )
                }
                val stroke = Stroke(width = 1.6.dp.toPx())
                onDrawBehind {
                    drawPath(curves, color = palette.paperContour.copy(alpha = 0.14f), style = stroke)
                }
            }
        )

        Column(
            Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            SoundprintEyebrow(
                text = slide.title,
                accent = palette.paperAccent,
                container = palette.paperInk.copy(alpha = 0.08f),
                contentColor = palette.paperInk,
            )

            // Architectural Bento Portrait Mosaic (3 columns, crisp varied shapes + top-3 name tags)
            val rows = mixArtists.chunked(3)
            Column(
                Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                rows.forEachIndexed { rIdx, rowItems ->
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        rowItems.forEachIndexed { cIdx, artist ->
                            val idx = rIdx * 3 + cIdx
                            val shape = shapes[idx % shapes.size]
                            val sizeDp = if (idx < 3) 96.dp else 80.dp
                            val artistTrackList =
                                remember(artist.name, tracks, settings.mergeArtists) {
                                    tracksForArtist(artist.name, tracks, settings.mergeArtists)
                                }
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Box(
                                    Modifier.size(sizeDp)
                                        .clip(shape)
                                        .background(palette.paperInk.copy(alpha = 0.10f))
                                ) {
                                    ArtistPortrait(
                                        name = artist.name,
                                        tracks = artistTrackList,
                                        modifier = Modifier.fillMaxSize(),
                                        round = 0,
                                        fallbackArtwork = artist.artwork.ifBlank { null },
                                    )
                                }
                                if (idx < 3) {
                                    Surface(
                                        shape = CircleShape,
                                        color = palette.paperInk,
                                        contentColor = palette.paperBg,
                                    ) {
                                        Text(
                                            artist.name,
                                            Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Bottom Bold Paper Typography + Connected Dark Segmented Pills
            Column(
                Modifier.fillMaxWidth().padding(bottom = 4.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text =
                        strings.plural(
                            R.plurals.artist_count,
                            stats.uniqueArtists,
                            formatSpacedNumber(stats.uniqueArtists.toLong()),
                        ),
                    style =
                        MaterialTheme.typography.displayMedium.copy(
                            fontSize = 42.sp,
                            lineHeight = 46.sp,
                            letterSpacing = (-1.4).sp,
                            fontFeatureSettings = "tnum",
                        ),
                    fontWeight = FontWeight.Black,
                    color = palette.paperInk,
                    maxLines = 2,
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Surface(
                        Modifier.weight(1f),
                        shape =
                            RoundedCornerShape(
                                topStart = 20.dp,
                                bottomStart = 20.dp,
                                topEnd = 6.dp,
                                bottomEnd = 6.dp,
                            ),
                        color = palette.paperInk,
                        contentColor = palette.paperBg,
                    ) {
                        Text(
                            strings.plural(
                                R.plurals.song_count,
                                stats.uniqueTracks,
                                formatSpacedNumber(stats.uniqueTracks.toLong()),
                            ),
                            Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center,
                        )
                    }
                    Surface(
                        Modifier.weight(1f),
                        shape =
                            RoundedCornerShape(
                                topStart = 6.dp,
                                bottomStart = 6.dp,
                                topEnd = 20.dp,
                                bottomEnd = 20.dp,
                            ),
                        color = palette.paperAccent,
                        contentColor = Color.White,
                    ) {
                        Text(
                            strings.plural(
                                R.plurals.album_count,
                                stats.uniqueAlbums,
                                formatSpacedNumber(stats.uniqueAlbums.toLong()),
                            ),
                            Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Slide 6 — Top Album ("Record-Crate Cascade"):
 * Animated overlapping 3-album horizontal fan cascade (#3 left-back, #2 right-back, #1 front hero)
 * + SunnyShape #1 stamp + M3E Segmented #2-#5 album stack with share gauges.
 */
@Composable
private fun SoundprintRecordCrateSlide(
    slide: RecapSlide,
    palette: SoundprintPalette,
    animations: Boolean,
    strings: TextResources,
) {
    val lead = slide.ranking.firstOrNull()
    val second = slide.ranking.getOrNull(1)
    val third = slide.ranking.getOrNull(2)
    val others = slide.ranking.drop(1).take(4)
    val maxMs = (lead?.listenedMs ?: 1L).coerceAtLeast(1L)

    var fanned by remember(slide) { mutableStateOf(!animations) }
    LaunchedEffect(slide, animations) { fanned = true }
    val fanOffset by
        animateDpAsState(
            targetValue = if (fanned) 74.dp else 12.dp,
            animationSpec =
                if (animations) spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessLow)
                else snap(),
            label = "crate fan",
        )

    Column(
        Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 3-Album Record-Crate Fan Stage
        Box(
            Modifier.fillMaxWidth().height(214.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (third != null) {
                Surface(
                    Modifier.offset(x = -fanOffset, y = 10.dp)
                        .rotate(-7f)
                        .size(144.dp),
                    shape = RoundedCornerShape(22.dp),
                    color = palette.surfaceCard,
                    border = BorderStroke(1.5.dp, Color.White.copy(alpha = 0.14f)),
                ) {
                    Artwork(third.artwork, third.name, Modifier.fillMaxSize(), 0)
                }
            }
            if (second != null) {
                Surface(
                    Modifier.offset(x = fanOffset, y = 10.dp)
                        .rotate(7f)
                        .size(144.dp),
                    shape = RoundedCornerShape(22.dp),
                    color = palette.surfaceCard,
                    border = BorderStroke(1.5.dp, Color.White.copy(alpha = 0.14f)),
                ) {
                    Artwork(second.artwork, second.name, Modifier.fillMaxSize(), 0)
                }
            }
            // Front #1 Hero Album Cover
            Box(Modifier.size(184.dp)) {
                Surface(
                    Modifier.fillMaxSize(),
                    shape = RoundedCornerShape(26.dp),
                    color = palette.surfaceCardElevated,
                    border = BorderStroke(2.5.dp, palette.accentPrimary.copy(alpha = 0.65f)),
                ) {
                    if (lead != null) {
                        Artwork(lead.artwork, lead.name, Modifier.fillMaxSize(), 0)
                    } else {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.Album, null, tint = palette.accentPrimary, modifier = Modifier.size(56.dp))
                        }
                    }
                }
                Surface(
                    Modifier.align(Alignment.TopEnd).offset(x = 12.dp, y = (-10).dp).size(48.dp),
                    shape = SunnyShape,
                    color = palette.accentPrimary,
                    contentColor = palette.inkOnAccent,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            "1",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Black,
                        )
                    }
                }
            }
        }

        // Album Headline & Chips
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SoundprintEyebrow(
                text = slide.title,
                accent = palette.accentPrimary,
                container = palette.surfaceCard,
                contentColor = palette.inkPrimary,
            )
            Text(
                slide.value,
                style =
                    MaterialTheme.typography.headlineLarge.copy(
                        fontSize = if (slide.value.length <= 16) 34.sp else 26.sp,
                        lineHeight = 36.sp,
                        letterSpacing = (-0.8).sp,
                    ),
                fontWeight = FontWeight.Black,
                color = palette.accentPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (lead != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Surface(
                        shape = CircleShape,
                        color = palette.accentSecondary,
                        contentColor = palette.inkOnAccent,
                    ) {
                        Text(
                            lead.detail,
                            Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                        )
                    }
                    Surface(
                        shape = CircleShape,
                        color = palette.surfaceCardElevated,
                        contentColor = palette.inkPrimary,
                    ) {
                        Text(
                            "${strings.plural(R.plurals.times_count, lead.plays, lead.plays)} · ${formatCompactDuration(lead.listenedMs, strings)}",
                            Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }

        // M3E Segmented #2-#5 Album Stack
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            others.forEachIndexed { idx, r ->
                SegmentedShareRankCard(
                    rankNumber = idx + 2,
                    index = idx,
                    total = others.size,
                    title = r.name,
                    subtitle =
                        "${strings.plural(R.plurals.times_count, r.plays, r.plays)} · ${formatClockDuration(r.listenedMs)}",
                    shareFraction = (r.listenedMs.toFloat() / maxMs).coerceIn(0.14f, 1f),
                    palette = palette,
                ) {
                    Artwork(r.artwork, r.name, Modifier.size(42.dp), 10)
                }
            }
        }
    }
}

/**
 * Slide 7 — Riff Music Passport / Concert Ticket Finale:
 * Collectible ticket stub with perforated divider, side notches, top trio highlights,
 * total metrics, and a 24-hour acoustic waveform barcode footer.
 */
@Composable
private fun SoundprintPassportSlide(
    slide: RecapSlide,
    stats: MusicStats,
    label: String,
    palette: SoundprintPalette,
    tracks: List<Track>,
    settings: Settings,
    animations: Boolean,
    strings: TextResources,
) {
    val topTrack = stats.tracks.firstOrNull()
    val topArtist = stats.artists.firstOrNull()
    val topAlbum = stats.albums.firstOrNull()
    val minutes = stats.totalMs / 60_000L

    Box(
        Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(32.dp),
            color = palette.surfaceCard,
            border = BorderStroke(1.5.dp, palette.accentPrimary.copy(alpha = 0.25f)),
        ) {
            Column(Modifier.fillMaxWidth()) {
                // Upper Ticket Stub Header + Highlights
                Column(
                    Modifier.fillMaxWidth().padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                strings[R.string.recap_passport_eyebrow],
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.accentSecondary,
                                fontWeight = FontWeight.Black,
                                letterSpacing = 1.4.sp,
                            )
                            Text(
                                label,
                                style =
                                    MaterialTheme.typography.headlineLarge.copy(
                                        fontSize = if (label.length <= 8) 38.sp else 28.sp,
                                        letterSpacing = (-1).sp,
                                    ),
                                fontWeight = FontWeight.Black,
                                color = palette.accentPrimary,
                            )
                        }
                        Surface(
                            shape = CircleShape,
                            color = palette.accentPrimary,
                            contentColor = palette.inkOnAccent,
                        ) {
                            Text(
                                listeningMoodLabel(stats.favoriteHour, strings),
                                Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }

                    val highlights =
                        buildList {
                            if (topTrack != null)
                                add(Triple(strings[R.string.recap_sticker_top_track], topTrack, false))
                            if (topArtist != null)
                                add(Triple(strings[R.string.recap_sticker_top_artist], topArtist, true))
                            if (topAlbum != null)
                                add(Triple(strings[R.string.recap_sticker_top_album], topAlbum, false))
                        }

                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        highlights.forEachIndexed { idx, (caption, item, isArtist) ->
                            Surface(
                                shape = segmentedItemShape(idx, highlights.size),
                                color = palette.surfaceCardElevated,
                            ) {
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    val shape =
                                        when (idx) {
                                            0 -> CookieShape
                                            1 -> FlowerShape
                                            else -> RoundedCornerShape(12.dp)
                                        }
                                    Box(Modifier.size(48.dp).clip(shape)) {
                                        if (isArtist) {
                                            val artistTrackList =
                                                remember(item.name, tracks, settings.mergeArtists) {
                                                    tracksForArtist(
                                                        item.name,
                                                        tracks,
                                                        settings.mergeArtists,
                                                    )
                                                }
                                            ArtistPortrait(
                                                name = item.name,
                                                tracks = artistTrackList,
                                                modifier = Modifier.fillMaxSize(),
                                                round = 0,
                                                fallbackArtwork = item.artwork.ifBlank { null },
                                            )
                                        } else {
                                            Artwork(item.artwork, item.name, Modifier.fillMaxSize(), 0)
                                        }
                                    }
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            caption,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = palette.accentPrimary,
                                            fontWeight = FontWeight.Bold,
                                        )
                                        Text(
                                            item.name,
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Black,
                                            color = palette.inkPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Text(
                                        formatCompactDuration(item.listenedMs, strings),
                                        style =
                                            MaterialTheme.typography.labelMedium.copy(
                                                fontFeatureSettings = "tnum"
                                            ),
                                        color = palette.inkMuted,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                        }
                    }
                }

                // Perforated Concert-Ticket Tear Line (clean dashes without gradient-mismatched circles)
                Canvas(Modifier.fillMaxWidth().height(20.dp)) {
                    val cy = size.height / 2f
                    val dashW = 7.dp.toPx()
                    val dashGap = 6.dp.toPx()
                    val inset = 16.dp.toPx()
                    var x = inset
                    while (x < size.width - inset) {
                        drawLine(
                            color = palette.inkMuted.copy(alpha = 0.28f),
                            start = Offset(x, cy),
                            end = Offset((x + dashW).coerceAtMost(size.width - inset), cy),
                            strokeWidth = 2.dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                        x += dashW + dashGap
                    }
                }

                // Lower Ticket Footer: Key Numbers + 24-Hour Soundprint Waveform Barcode
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        PassportMetric(
                            value = formatSpacedNumber(minutes),
                            label = strings.plural(R.plurals.statistics_screens_minutes, minutes),
                            accent = palette.accentPrimary,
                            muted = palette.inkMuted,
                        )
                        PassportMetric(
                            value = formatSpacedNumber(stats.plays.toLong()),
                            label = strings.plural(R.plurals.plays, stats.plays),
                            accent = palette.accentSecondary,
                            muted = palette.inkMuted,
                        )
                        PassportMetric(
                            value = formatSpacedNumber(stats.uniqueArtists.toLong()),
                            label = strings[R.string.statistics_screens_artists],
                            accent = palette.inkPrimary,
                            muted = palette.inkMuted,
                        )
                    }

                    // 24-Hour Soundprint Barcode Strip
                    val hours = stats.hours.ifEmpty { List(24) { 1L } }
                    val maxH = (hours.maxOrNull() ?: 1L).coerceAtLeast(1L)
                    Canvas(Modifier.fillMaxWidth().height(34.dp).clipToBounds()) {
                        val gap = 3.dp.toPx()
                        val bw = ((size.width - gap * 23f) / 24f).coerceAtLeast(2f)
                        hours.forEachIndexed { h, v ->
                            val norm = (v.toFloat() / maxH).coerceAtLeast(0.18f)
                            val bh = size.height * norm
                            val left = h * (bw + gap)
                            drawRoundRect(
                                color =
                                    if (h == stats.favoriteHour) palette.accentSecondary
                                    else palette.accentPrimary.copy(alpha = 0.45f + norm * 0.45f),
                                topLeft = Offset(left, (size.height - bh) / 2f),
                                size = Size(bw, bh),
                                cornerRadius = CornerRadius(bw / 2f, bw / 2f),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PassportMetric(
    value: String,
    label: String,
    accent: Color,
    muted: Color,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            value,
            style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.Black,
            color = accent,
        )
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = muted,
        )
    }
}

/** M3E Segmented Rank Card with subtle relative listening-share bar. */
@Composable
private fun SegmentedShareRankCard(
    rankNumber: Int,
    index: Int,
    total: Int,
    title: String,
    subtitle: String,
    shareFraction: Float,
    palette: SoundprintPalette,
    artwork: @Composable () -> Unit,
) {
    Surface(
        shape = segmentedItemShape(index, total),
        color = palette.surfaceCard,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "$rankNumber",
                style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.Black,
                color = palette.accentPrimary,
                modifier = Modifier.width(20.dp),
            )
            artwork()
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = palette.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = palette.inkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Box(
                    Modifier.fillMaxWidth()
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.08f))
                ) {
                    Box(
                        Modifier.fillMaxWidth(shareFraction)
                            .fillMaxHeight()
                            .clip(CircleShape)
                            .background(palette.accentPrimary.copy(alpha = 0.72f))
                    )
                }
            }
        }
    }
}

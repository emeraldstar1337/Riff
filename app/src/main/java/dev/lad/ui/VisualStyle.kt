package dev.lad.ui

import android.graphics.drawable.BitmapDrawable
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import coil.imageLoader
import coil.request.ImageRequest
import dev.lad.LadApplication
import dev.lad.data.Settings
import dev.lad.data.Track
import dev.lad.domain.CoverPalette
import dev.lad.util.attempt
import kotlin.math.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

val LocalLadSettings = staticCompositionLocalOf { Settings() }
val AccentColors =
    mapOf(
        "violet" to Color(0xFF865CE6),
        "ocean" to Color(0xFF167DB7),
        "mint" to Color(0xFF16836A),
        "rose" to Color(0xFFBB4476),
        "amber" to Color(0xFF956000),
    )

private val paletteCache = object : android.util.LruCache<String, Color>(96) {}

@Composable
fun artworkSeed(uri: String?, enabled: Boolean): Color? {
    val context = LocalContext.current
    val initial =
        remember(uri, enabled) {
            if (!enabled || uri.isNullOrBlank()) null
            else paletteCache.get(uri)?.takeUnless { it == Color.Unspecified }
        }
    val seed by
        produceState(initial, uri, enabled) {
            if (!enabled || uri.isNullOrBlank()) {
                value = null
            } else {
                val cached = paletteCache.get(uri)
                if (cached != null) {
                    value = cached.takeUnless { it == Color.Unspecified }
                } else {
                    value =
                        withContext(Dispatchers.IO) {
                            paletteCache.get(uri)?.let {
                                return@withContext it.takeUnless { c -> c == Color.Unspecified }
                            }
                            attempt {
                                    val result =
                                        context.imageLoader.execute(
                                            ImageRequest.Builder(context)
                                                .data(uri)
                                                .size(128)
                                                .allowHardware(false)
                                                .build()
                                        )
                                    val bitmap =
                                        (result.drawable as? BitmapDrawable)?.bitmap
                                            ?: return@attempt null
                                    val pixels = IntArray(bitmap.width * bitmap.height)
                                    bitmap.getPixels(
                                        pixels,
                                        0,
                                        bitmap.width,
                                        0,
                                        0,
                                        bitmap.width,
                                        bitmap.height,
                                    )
                                    val resolved = CoverPalette.seed(pixels)?.let { Color(it) }
                                    paletteCache.put(uri, resolved ?: Color.Unspecified)
                                    resolved
                                }
                                .getOrNull()
                        }
                }
            }
        }
    return seed
}

@Composable
fun trackSeed(track: Track, enabled: Boolean): Color? {
    val appearance = (LocalContext.current.applicationContext as? LadApplication)?.trackAppearance
    val revision = appearance?.changes?.collectAsStateWithLifecycle()?.value ?: 0
    val custom =
        remember(track.albumId, track.album, track.artist, revision, appearance) {
            appearance?.albumAccent(track)
        }
    val automatic = artworkSeed(track.artwork, enabled && custom == null)
    return if (enabled && custom != null) Color(custom) else automatic
}

fun ambientShapeColor(seed: Color, dark: Boolean): Color {
    val light = seed.luminance()
    val amount =
        if (dark) ((.35f - light) / .2f).coerceIn(0f, 1f) * .8f
        else ((light - .6f) / .3f).coerceIn(0f, 1f) * .35f
    return lerp(seed, if (dark) Color.White else Color.Black, amount)
}

private fun shiftHue(color: Color, degrees: Float, saturationScale: Float = 1f): Color {
    val r = color.red
    val g = color.green
    val b = color.blue
    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    val l = (max + min) / 2f
    val d = max - min
    if (d < 1e-4f) return color
    val s = (if (l > 0.5f) d / (2f - max - min) else d / (max + min)).coerceIn(0f, 1f)
    var h =
        when (max) {
            r -> ((g - b) / d + (if (g < b) 6f else 0f)) * 60f
            g -> ((b - r) / d + 2f) * 60f
            else -> ((r - g) / d + 4f) * 60f
        }
    h = ((h + degrees) % 360f + 360f) % 360f
    val ns = (s * saturationScale).coerceIn(0f, 1f)
    val c = (1f - abs(2f * l - 1f)) * ns
    val x = c * (1f - abs((h / 60f) % 2f - 1f))
    val m = l - c / 2f
    val (r1, g1, b1) =
        when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
    return Color(
        (r1 + m).coerceIn(0f, 1f),
        (g1 + m).coerceIn(0f, 1f),
        (b1 + m).coerceIn(0f, 1f),
        color.alpha,
    )
}

private fun ensureContrast(foreground: Color, background: Color, dark: Boolean, minRatio: Float = 4.6f): Color {
    var result = foreground
    val target = if (dark) Color.White else Color.Black
    repeat(12) {
        val ratio =
            (maxOf(result.luminance(), background.luminance()) + 0.05f) /
                (minOf(result.luminance(), background.luminance()) + 0.05f)
        if (ratio >= minRatio) return result
        result = lerp(result, target, 0.12f)
    }
    return result
}

private fun onColorFor(container: Color): Color =
    if (container.luminance() > 0.179f) Color(0xFF101318) else Color(0xFFF6F7FB)

fun coverScheme(seed: Color, base: ColorScheme): ColorScheme {
    val dark = base.surface.luminance() < 0.4f
    val surface = lerp(base.surface, seed, if (dark) 0.10f else 0.05f)
    val secondarySeed = shiftHue(seed, 18f, 0.52f)
    val tertiarySeed = shiftHue(seed, 58f, 0.90f)

    val primary =
        ensureContrast(
            lerp(seed, if (dark) Color.White else Color.Black, if (dark) 0.36f else 0.20f),
            surface,
            dark,
        )
    val secondary =
        ensureContrast(
            lerp(secondarySeed, if (dark) Color.White else Color.Black, if (dark) 0.38f else 0.22f),
            surface,
            dark,
        )
    val tertiary =
        ensureContrast(
            lerp(tertiarySeed, if (dark) Color.White else Color.Black, if (dark) 0.36f else 0.18f),
            surface,
            dark,
        )

    val primaryContainer = lerp(surface, seed, if (dark) 0.26f else 0.16f)
    val secondaryContainer = lerp(surface, secondarySeed, if (dark) 0.20f else 0.13f)
    val tertiaryContainer = lerp(surface, tertiarySeed, if (dark) 0.25f else 0.16f)

    return base.copy(
        primary = primary,
        onPrimary = onColorFor(primary),
        primaryContainer = primaryContainer,
        onPrimaryContainer = ensureContrast(base.onSurface, primaryContainer, dark),
        secondary = secondary,
        onSecondary = onColorFor(secondary),
        secondaryContainer = secondaryContainer,
        onSecondaryContainer = ensureContrast(base.onSurface, secondaryContainer, dark),
        tertiary = tertiary,
        onTertiary = onColorFor(tertiary),
        tertiaryContainer = tertiaryContainer,
        onTertiaryContainer = ensureContrast(base.onSurface, tertiaryContainer, dark),
        surface = surface,
        background = surface,
        surfaceContainerLowest = lerp(surface, if (dark) Color.Black else Color.White, 0.28f),
        surfaceContainerLow = lerp(surface, seed, if (dark) 0.05f else 0.03f),
        surfaceContainer = lerp(surface, seed, if (dark) 0.10f else 0.06f),
        surfaceContainerHigh = lerp(surface, seed, if (dark) 0.15f else 0.09f),
        surfaceContainerHighest = lerp(surface, seed, if (dark) 0.21f else 0.13f),
    )
}

fun recapScheme(seed: Color): ColorScheme {
    val backdrop = lerp(Color(0xFF101018), seed, 0.16f)
    val accent = lerp(seed, Color.White, 0.60f)
    val panel = lerp(backdrop, seed, 0.25f)
    return darkColorScheme(
        primary = accent,
        onPrimary = Color(0xFF111018),
        primaryContainer = panel,
        onPrimaryContainer = Color.White,
        secondary = accent,
        onSecondary = Color(0xFF111018),
        secondaryContainer = panel,
        onSecondaryContainer = Color.White,
        tertiary = accent,
        onTertiary = Color(0xFF111018),
        tertiaryContainer = panel,
        onTertiaryContainer = Color.White,
        surface = backdrop,
        background = backdrop,
        onSurface = Color.White,
        onBackground = Color.White,
        onSurfaceVariant = Color(0xFFE4E0EA),
        surfaceContainer = panel,
        surfaceContainerLow = backdrop,
        surfaceContainerHigh = panel,
    )
}

@Composable
fun AmbientBackdrop(
    seed: Color,
    enabled: Boolean,
    animations: Boolean,
    modifier: Modifier = Modifier,
    artwork: String? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val settings = LocalLadSettings.current
    val owner = LocalLifecycleOwner.current
    // Animate backdrop colors in the draw phase so FullPlayer never recomposes on every frame
    val animatedSurface =
        animateColorAsState(
            scheme.surface,
            if (settings.animations) tween(450, easing = FastOutSlowInEasing) else snap(),
            label = "backdrop surface",
        )
    val animatedSeed =
        animateColorAsState(
            seed,
            if (settings.animations) tween(450, easing = FastOutSlowInEasing) else snap(),
            label = "backdrop seed",
        )
    // Continuous non-wrapping clock synced to native VSync (60/90/120Hz).
    // Pauses in-place when playback pauses/seeks so shapes NEVER jump or reset!
    val motion = remember { mutableDoubleStateOf(0.0) }
    LaunchedEffect(
        enabled,
        settings.glowMotion,
        settings.animations,
        settings.glowShapes,
        settings.motionSpeed,
        animations,
        owner,
    ) {
        if (
            enabled &&
                (settings.glowMotion || settings.glowShapes) &&
                settings.animations &&
                animations
        ) {
            owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                var previous = 0L
                val speed = settings.motionSpeed.coerceIn(0.3f, 1.5f).toDouble()
                while (
                    isActive &&
                        (currentCoroutineContext()[MotionDurationScale]?.scaleFactor ?: 1f) > 0f
                ) {
                    withFrameNanos { now ->
                        if (previous != 0L) {
                            val dt = ((now - previous) / 1_000_000_000.0).coerceIn(0.0, 0.05)
                            motion.doubleValue += dt * speed * PI / 18.0
                        }
                        previous = now
                    }
                }
            }
        }
    }
    val saturation = settings.glowSaturation.coerceIn(0f, 1f)
    val strength = settings.glowStrength.coerceIn(0f, 1.8f)
    val radius = settings.glowRadius.coerceIn(0.5f, 1.6f)
    val glowShapesEnabled = settings.glowShapes
    val shapeType = settings.shapeType
    val shapeScale = settings.shapeScale.coerceIn(0.5f, 1.6f)
    val shapeOpacity = settings.shapeOpacity
    // Mutable draw-phase cache so 120Hz animation allocates zero Brush/Array/List/HSL objects per frame.
    val brushCache = remember { AmbientBrushCache() }
    Box(modifier) {
        Box(
            Modifier.matchParentSize().drawWithCache {
                fun buildSilhouettePath(kind: String, r0: Float): Path =
                    Path().apply {
                        val steps = 120
                        for (step in 0..steps) {
                            val angle = step.toDouble() / steps * 2.0 * PI
                            val polar =
                                when (kind) {
                                    "pebble" ->
                                        (0.86 + 0.14 * cos(angle * 3.0) + 0.03 * sin(angle * 2.0))
                                            .toFloat()
                                    else -> expressivePolarRadius(kind, angle)
                                }
                            val r = r0 * polar
                            val x = cos(angle).toFloat() * r
                            val y = sin(angle).toFloat() * r
                            if (step == 0) moveTo(x, y) else lineTo(x, y)
                        }
                        close()
                    }

                // 4 curated M3 Expressive depth-layered shapes framing the hero cover artwork
                val shapeSpecs =
                    if (enabled && glowShapesEnabled) {
                        val kinds =
                            when (shapeType) {
                                "circle" -> listOf("circle", "circle", "circle", "circle")
                                "flower" -> listOf("flower", "flower", "flower", "flower")
                                "pebble" -> listOf("pebble", "squircle", "pebble", "squircle")
                                else -> listOf("flower", "clover", "cookie", "sunny")
                            }
                        val radii = listOf(0.24f, 0.17f, 0.19f, 0.135f)
                        val anchors =
                            listOf(
                                Offset(size.width * 0.13f, size.height * 0.17f),
                                Offset(size.width * 0.88f, size.height * 0.23f),
                                Offset(size.width * 0.87f, size.height * 0.54f),
                                Offset(size.width * 0.14f, size.height * 0.50f),
                            )
                        kinds.indices.map { i ->
                            val r = size.minDimension * radii[i] * shapeScale
                            AmbientShapeSpec(
                                path = buildSilhouettePath(kinds[i], r),
                                anchor = anchors[i],
                                radius = r,
                                role = i % 3,
                                foreground = i == 1 || i == 3,
                                spinDirection = if (i % 2 == 0) 1f else -1f,
                                speedMultiplier = listOf(0.75f, 1.15f, 0.9f, 1.35f)[i],
                            )
                        }
                    } else emptyList()

                val baseHeroRadius = (size.minDimension * 0.95f * radius).coerceAtLeast(1f)
                val baseAccentRadius = (size.minDimension * 0.78f * radius).coerceAtLeast(1f)
                val baseTertRadius = (baseAccentRadius * 0.92f).coerceAtLeast(1f)

                onDrawBehind {
                    val surface = animatedSurface.value
                    drawRect(surface)
                    if (!enabled) return@onDrawBehind

                    val currentSeed = animatedSeed.value
                    val dark = surface.luminance() < 0.4f
                    val glow = ((if (dark) 0.62f else 0.28f) * strength).coerceAtMost(0.92f)
                    brushCache.update(
                        surface = surface,
                        seed = currentSeed,
                        dark = dark,
                        saturation = saturation,
                        glow = glow,
                        heroRadius = baseHeroRadius,
                        accentRadius = baseAccentRadius,
                        tertRadius = baseTertRadius,
                        height = size.height,
                    )

                    val phase = motion.doubleValue

                    // Layer 1: Primary hero cover halo breathing softly behind the artwork
                    val heroBreath = (1.0 + sin(phase * 1.2) * 0.06).toFloat()
                    val heroX = size.width * (0.50 + sin(phase * 0.7) * 0.055).toFloat()
                    val heroY = size.height * (0.33 + cos(phase * 0.5) * 0.030).toFloat()
                    withTransform({
                        translate(heroX, heroY)
                        scale(heroBreath, heroBreath, Offset.Zero)
                    }) {
                        drawCircle(
                            brush = brushCache.heroBrush!!,
                            radius = baseHeroRadius,
                            center = Offset.Zero,
                        )
                    }

                    // Layer 2: Warm-shifted secondary harmonic bloom orbiting upper-right
                    val secX = size.width * (0.82 + cos(phase * 0.9) * 0.11).toFloat()
                    val secY = size.height * (0.21 + sin(phase * 0.65) * 0.06).toFloat()
                    withTransform({ translate(secX, secY) }) {
                        drawCircle(
                            brush = brushCache.secBrush!!,
                            radius = baseAccentRadius,
                            center = Offset.Zero,
                        )
                    }

                    // Layer 3: Cool-shifted tertiary bloom countering on lower-left
                    val tertX = size.width * (0.17 + sin(phase * 0.85 + 1.4) * 0.10).toFloat()
                    val tertY = size.height * (0.49 + cos(phase * 0.6 + 0.8) * 0.055).toFloat()
                    withTransform({ translate(tertX, tertY) }) {
                        drawCircle(
                            brush = brushCache.tertBrush!!,
                            radius = baseTertRadius,
                            center = Offset.Zero,
                        )
                    }

                    // Layer 4: Crisp, flat chromatic M3 Expressive silhouettes (no glass/frosted rim)
                    if (shapeSpecs.isNotEmpty()) {
                        val baseShapeAlpha =
                            (shapeOpacity * (if (dark) 1.15f else 0.95f)).coerceIn(0.04f, 0.28f)
                        val roleTints = brushCache.roleTints

                        for (i in shapeSpecs.indices) {
                            val spec = shapeSpecs[i]
                            val tint = roleTints[spec.role]
                            val p = phase * spec.speedMultiplier.toDouble()
                            val driftX = (sin(p + i * 1.7) * size.width * 0.045).toFloat()
                            val driftY = (cos(p * 0.82 + i * 2.1) * size.height * 0.026).toFloat()
                            val pulse = (1.0 + sin(p * 1.15 + i) * 0.04).toFloat()
                            val baseAngle = i * 18.0 - 14.0
                            val rotDeg =
                                ((baseAngle + (p * 180.0 / PI) * 0.22 * spec.spinDirection) % 360.0)
                                    .toFloat()
                            val fillAlpha =
                                if (spec.foreground) baseShapeAlpha * 1.05f
                                else baseShapeAlpha * 0.75f
                            withTransform({
                                translate(spec.anchor.x + driftX, spec.anchor.y + driftY)
                                rotate(rotDeg, Offset.Zero)
                                scale(pulse, pulse, Offset.Zero)
                            }) {
                                drawPath(
                                    path = spec.path,
                                    color = tint.copy(alpha = fillAlpha),
                                )
                            }
                        }
                    }

                    // Layer 5: Gentle bottom vignette so player controls & lyrics remain razor-legible
                    drawRect(brushCache.vignetteBrush!!)
                }
            }
        )
        content()
    }
}

private class AmbientBrushCache {
    private var cachedSurface: Color = Color.Unspecified
    private var cachedVignetteDark: Boolean = false
    private var cachedSeed: Color = Color.Unspecified
    private var cachedGlowDark: Boolean = false
    private var cachedSat: Float = -1f
    private var cachedGlow: Float = -1f
    private var cachedHeroR: Float = -1f
    private var cachedAccentR: Float = -1f
    private var cachedHeight: Float = -1f

    var heroBrush: Brush? = null
    var secBrush: Brush? = null
    var tertBrush: Brush? = null
    var vignetteBrush: Brush? = null
    var roleTints: Array<Color> = arrayOf(Color.White, Color.White, Color.White)

    fun update(
        surface: Color,
        seed: Color,
        dark: Boolean,
        saturation: Float,
        glow: Float,
        heroRadius: Float,
        accentRadius: Float,
        tertRadius: Float,
        height: Float,
    ) {
        val vignetteChanged =
            vignetteBrush == null ||
                surface != cachedSurface ||
                dark != cachedVignetteDark ||
                height != cachedHeight
        if (vignetteChanged) {
            vignetteBrush =
                Brush.verticalGradient(
                    colorStops =
                        arrayOf(
                            0.00f to surface.copy(alpha = 0.08f),
                            0.58f to Color.Transparent,
                            0.86f to surface.copy(alpha = if (dark) 0.52f else 0.36f),
                            1.00f to surface.copy(alpha = if (dark) 0.78f else 0.58f),
                        ),
                    startY = 0f,
                    endY = height.coerceAtLeast(1f),
                )
            cachedSurface = surface
            cachedVignetteDark = dark
            cachedHeight = height
        }
        val glowChanged =
            heroBrush == null ||
                seed != cachedSeed ||
                dark != cachedGlowDark ||
                saturation != cachedSat ||
                glow != cachedGlow ||
                heroRadius != cachedHeroR ||
                accentRadius != cachedAccentR
        if (glowChanged) {
            val lum = seed.luminance()
            val grey = Color(lum, lum, lum, 1f)
            val primaryTint = lerp(grey, seed, saturation)
            val secondaryTint = lerp(grey, shiftHue(seed, 28f, 0.92f), saturation)
            val tertiaryTint = lerp(grey, shiftHue(seed, -34f, 0.88f), saturation)
            heroBrush =
                Brush.radialGradient(
                    colorStops =
                        arrayOf(
                            0.00f to primaryTint.copy(alpha = glow),
                            0.38f to primaryTint.copy(alpha = glow * 0.56f),
                            0.72f to primaryTint.copy(alpha = glow * 0.16f),
                            1.00f to Color.Transparent,
                        ),
                    center = Offset.Zero,
                    radius = heroRadius,
                )
            secBrush =
                Brush.radialGradient(
                    colorStops =
                        arrayOf(
                            0.00f to secondaryTint.copy(alpha = glow * 0.64f),
                            0.52f to secondaryTint.copy(alpha = glow * 0.22f),
                            1.00f to Color.Transparent,
                        ),
                    center = Offset.Zero,
                    radius = accentRadius,
                )
            tertBrush =
                Brush.radialGradient(
                    colorStops =
                        arrayOf(
                            0.00f to tertiaryTint.copy(alpha = glow * 0.54f),
                            0.50f to tertiaryTint.copy(alpha = glow * 0.18f),
                            1.00f to Color.Transparent,
                        ),
                    center = Offset.Zero,
                    radius = tertRadius,
                )
            fun richRoleColor(baseTint: Color): Color {
                val lifted =
                    if (dark) lerp(baseTint, Color.White, 0.08f)
                    else lerp(baseTint, Color.Black, 0.06f)
                return shiftHue(lifted, 0f, saturationScale = 1.18f)
            }
            roleTints =
                arrayOf(
                    richRoleColor(primaryTint),
                    richRoleColor(tertiaryTint),
                    richRoleColor(secondaryTint),
                )
            cachedSeed = seed
            cachedGlowDark = dark
            cachedSat = saturation
            cachedGlow = glow
            cachedHeroR = heroRadius
            cachedAccentR = accentRadius
        }
    }
}

private data class AmbientShapeSpec(
    val path: Path,
    val anchor: Offset,
    val radius: Float,
    val role: Int,
    val foreground: Boolean,
    val spinDirection: Float,
    val speedMultiplier: Float,
)

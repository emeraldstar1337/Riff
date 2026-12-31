@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
)

package dev.lad.ui

import android.content.Context
import android.content.Intent
import android.graphics.*
import android.graphics.drawable.BitmapDrawable
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import coil.imageLoader
import coil.request.ImageRequest
import dev.lad.R
import dev.lad.data.Track
import dev.lad.domain.CoverPalette
import dev.lad.domain.MusicCardContent
import dev.lad.i18n.AppLanguage
import dev.lad.i18n.TextResources
import dev.lad.i18n.rememberText
import java.io.File
import kotlin.math.*
import kotlinx.coroutines.*

internal suspend fun renderMusicCard(
    context: Context,
    track: Track,
    quote: String,
    story: Boolean,
    accent: Int?,
    coverShape: String = "rounded",
    cardStyle: String = "tinted",
): Bitmap =
    withContext(Dispatchers.IO) {
        val width = 1080
        val height = if (story) 1920 else 1350
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val cover =
            (context.imageLoader
                    .execute(
                        ImageRequest.Builder(context)
                            .data(track.artwork)
                            .size(1000)
                            .allowHardware(false)
                            .build()
                    )
                    .drawable as? BitmapDrawable)
                ?.bitmap
        val pixels =
            cover?.let { source ->
                val small = Bitmap.createScaledBitmap(source, 96, 96, true)
                IntArray(96 * 96).also { values ->
                    small.getPixels(values, 0, 96, 0, 0, 96, 96)
                    if (small !== source) small.recycle()
                }
            }
        val seed = accent ?: pixels?.let { CoverPalette.seed(it) } ?: 0xFF7B5CE6.toInt()
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(seed, hsl)
        val hue = if (hsl[1] < 0.08f) 248f else hsl[0]
        val aSat = if (hsl[1] < 0.08f) 0.28f else hsl[1].coerceIn(0.45f, 0.85f)
        val sSat = if (hsl[1] < 0.08f) 0.14f else (hsl[1] * 0.56f).coerceIn(0.24f, 0.54f)
        val hue2 = (hue + 44f) % 360f
        fun hslInt(h: Float, s: Float, l: Float) = ColorUtils.HSLToColor(floatArrayOf(h, s, l))

        val isLight = cardStyle == "light"
        val isObsidian = cardStyle == "dark"

        val bgTop =
            when {
                isLight -> hslInt(hue, (sSat * 0.55f).coerceAtMost(0.32f), 0.96f)
                isObsidian -> 0xFF0C0C11.toInt()
                else -> hslInt(hue, sSat, 0.15f)
            }
        val bgBottom =
            when {
                isLight -> hslInt(hue, (sSat * 0.48f).coerceAtMost(0.28f), 0.91f)
                isObsidian -> 0xFF060609.toInt()
                else -> hslInt(hue, sSat * 0.9f, 0.075f)
            }
        val cardSurface =
            when {
                isLight -> Color.WHITE
                isObsidian -> 0xFF15151E.toInt()
                else -> hslInt(hue, sSat, 0.21f)
            }
        val cardBorder =
            when {
                isLight -> ColorUtils.setAlphaComponent(hslInt(hue, sSat, 0.35f), 42)
                else -> ColorUtils.setAlphaComponent(hslInt(hue, aSat, 0.82f), 58)
            }
        fun readableOnLight(h: Float, s: Float, initialL: Float, bg: Int = Color.WHITE): Int {
            var l = initialL
            var c = hslInt(h, s, l)
            while (l > 0.14f && ColorUtils.calculateContrast(c, bg) < 4.6) {
                l -= 0.03f
                c = hslInt(h, s, l)
            }
            return c
        }
        val inkPrimary =
            if (isLight) hslInt(hue, (sSat * 0.85f).coerceAtMost(0.42f), 0.12f)
            else hslInt(hue, 0.20f, 0.97f)
        val inkMuted =
            if (isLight) readableOnLight(hue, (sSat * 0.60f).coerceAtMost(0.32f), 0.36f)
            else hslInt(hue, 0.18f, 0.76f)
        val accentPrimary =
            if (isLight) readableOnLight(hue, (aSat * 0.88f).coerceIn(0.38f, 0.72f), 0.38f)
            else hslInt(hue, aSat, 0.80f)
        val accentSecondary =
            if (isLight) readableOnLight(hue2, (aSat * 0.82f).coerceIn(0.34f, 0.68f), 0.40f)
            else hslInt(hue2, (aSat * 0.9f).coerceIn(0.42f, 0.80f), 0.78f)
        val pillBg =
            if (isLight) hslInt(hue, (sSat * 0.85f).coerceAtMost(0.40f), 0.14f)
            else ColorUtils.setAlphaComponent(accentPrimary, 42)
        val pillInk = if (isLight) Color.WHITE else accentPrimary

        // 1. Background gradient + subtle Riff acoustic sine ribbons (clean, zero floating blobs!)
        paint.shader =
            LinearGradient(0f, 0f, 0f, height.toFloat(), bgTop, bgBottom, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        paint.shader = null

        val wavePaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
            }
        listOf(
                Triple(height * 0.11f, 34f, ColorUtils.setAlphaComponent(accentPrimary, if (isLight) 34 else 38)),
                Triple(height * 0.89f, 28f, ColorUtils.setAlphaComponent(accentSecondary, if (isLight) 30 else 32)),
            )
            .forEachIndexed { idx, (cy, amp, waveColor) ->
                val wp = Path()
                var x = -20f
                var first = true
                while (x <= width + 20f) {
                    val y = cy + sin((x / width) * (2.6 + idx * 0.5) * 2.0 * PI + idx * 1.1).toFloat() * amp
                    if (first) {
                        wp.moveTo(x, y)
                        first = false
                    } else wp.lineTo(x, y)
                    x += 18f
                }
                wavePaint.color = waveColor
                wavePaint.strokeWidth = if (idx == 0) 14f else 10f
                canvas.drawPath(wp, wavePaint)
            }

        val font = ResourcesCompat.getFont(context, R.font.google_sans)
        val strings = TextResources(AppLanguage.context(context))
        fun makeLayout(
            value: String,
            size: Float,
            color: Int,
            maxWidth: Int,
            maxLines: Int,
            bold: Boolean = true,
            lineExtra: Float = 10f,
            align: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL,
        ): StaticLayout {
            val tp =
                TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    textSize = size
                    this.color = color
                    typeface = Typeface.create(font, if (bold) Typeface.BOLD else Typeface.NORMAL)
                }
            return StaticLayout.Builder.obtain(value, 0, value.length, tp, maxWidth.coerceAtLeast(100))
                .setAlignment(align)
                .setIncludePad(false)
                .setMaxLines(maxLines)
                .setEllipsize(android.text.TextUtils.TruncateAt.END)
                .setLineSpacing(lineExtra, 1f)
                .build()
        }

        fun drawArtwork(rect: RectF, shapeKey: String, cornerRadius: Float) {
            val artPath = buildCoverAndroidPath(rect, shapeKey, cornerRadius)
            paint.alpha = 255
            paint.style = Paint.Style.FILL
            canvas.save()
            canvas.clipPath(artPath)
            if (cover != null) {
                val side = minOf(cover.width, cover.height)
                val sx = (cover.width - side) / 2
                val sy = (cover.height - side) / 2
                canvas.drawBitmap(cover, Rect(sx, sy, sx + side, sy + side), rect, paint)
            } else {
                paint.color = hslInt(hue, sSat, 0.28f)
                canvas.drawRect(rect, paint)
                paint.color = accentPrimary
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 4f
                listOf(.22f, .31f).forEach {
                    canvas.drawCircle(rect.centerX(), rect.centerY(), rect.width() * it, paint)
                }
                paint.style = Paint.Style.FILL
                canvas.drawCircle(rect.centerX(), rect.centerY(), rect.width() * .08f, paint)
            }
            canvas.restore()
        }

        fun drawMiniWave(left: Float, right: Float, cy: Float, color: Int) {
            val p = Path()
            val span = right - left
            var x = 0f
            var first = true
            while (x <= span) {
                val y = cy + sin((x / 36f) * 2.0 * PI).toFloat() * 7f
                if (first) {
                    p.moveTo(left + x, y)
                    first = false
                } else p.lineTo(left + x, y)
                x += 6f
            }
            wavePaint.color = color
            wavePaint.strokeWidth = 6f
            canvas.drawPath(p, wavePaint)
        }

        val cleanQuote = quote.trim()
        val hasQuote = cleanQuote.isNotEmpty()
        val cardLeft = 72f
        val cardRight = width - 72f
        val cardW = cardRight - cardLeft
        val innerPad = 68f

        if (hasQuote) {
            // === EDITORIAL LYRICS QUOTE CARD ===
            val quoteTextSize = if (story) 64f else 52f
            val quoteMaxLines = if (story) 6 else 4
            val quoteW = (cardW - innerPad * 2 - 42f).toInt()
            val quoteLayout =
                makeLayout(
                    value = cleanQuote,
                    size = quoteTextSize,
                    color = inkPrimary,
                    maxWidth = quoteW,
                    maxLines = quoteMaxLines,
                    bold = true,
                    lineExtra = if (story) 16f else 12f,
                )
            val headerTextW = (cardW - innerPad * 2 - 156f - 36f - 96f).toInt()
            val titleLayout =
                makeLayout(
                    strings.metadata(track.title),
                    42f,
                    inkPrimary,
                    headerTextW,
                    2,
                    bold = true,
                    lineExtra = 6f,
                )
            val artistLayout =
                makeLayout(
                    strings.metadata(track.artist),
                    30f,
                    accentPrimary,
                    headerTextW,
                    1,
                    bold = false,
                )
            val headerHeight = maxOf(156f, titleLayout.height + 10f + artistLayout.height.toFloat())
            val dividerGap = 48f
            val quoteBlockH = 68f + quoteLayout.height
            val footerH = 84f
            val totalCardH =
                (innerPad + headerHeight + dividerGap + 2f + dividerGap + quoteBlockH + 56f + footerH + innerPad)
                    .coerceAtMost(height - 180f)
            val cardTop = (height - totalCardH) / 2f
            val cardRect = RectF(cardLeft, cardTop, cardRight, cardTop + totalCardH)

            // Card container + luminous hairline border
            paint.color = cardSurface
            paint.style = Paint.Style.FILL
            canvas.drawRoundRect(cardRect, 64f, 64f, paint)
            paint.color = cardBorder
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 3f
            canvas.drawRoundRect(cardRect, 64f, 64f, paint)
            paint.style = Paint.Style.FILL

            // Top track header: M3E shaped cover + Title + Artist + 5-bar Riff equalizer badge
            val artTop = cardTop + innerPad + (headerHeight - 156f) / 2f
            val artRect = RectF(cardLeft + innerPad, artTop, cardLeft + innerPad + 156f, artTop + 156f)
            drawArtwork(artRect, coverShape, 36f)

            val textX = artRect.right + 32f
            val textBlockH = titleLayout.height + 10f + artistLayout.height
            val textTop = cardTop + innerPad + (headerHeight - textBlockH) / 2f
            canvas.save()
            canvas.translate(textX, textTop)
            titleLayout.draw(canvas)
            canvas.translate(0f, titleLayout.height + 10f)
            artistLayout.draw(canvas)
            canvas.restore()

            // Mini 5-bar Riff equalizer motif on top-right
            val eqHeights = listOf(22f, 44f, 30f, 52f, 26f)
            val eqRight = cardRight - innerPad
            val eqCenterY = cardTop + innerPad + headerHeight / 2f
            eqHeights.forEachIndexed { idx, hBar ->
                val bx = eqRight - (eqHeights.size - idx) * 16f
                paint.color = if (idx % 2 == 0) accentPrimary else accentSecondary
                canvas.drawRoundRect(
                    RectF(bx, eqCenterY - hBar / 2f, bx + 9f, eqCenterY + hBar / 2f),
                    5f,
                    5f,
                    paint,
                )
            }

            // Hairline divider
            val divY = cardTop + innerPad + headerHeight + dividerGap
            paint.color = ColorUtils.setAlphaComponent(inkPrimary, 24)
            canvas.drawRect(cardLeft + innerPad, divY, cardRight - innerPad, divY + 2f, paint)

            // Quote mark glyph + vertical gradient accent pill + bold lyrics quote
            val quoteSectionTop = divY + dividerGap
            val quoteGlyphPaint =
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = accentSecondary
                    textSize = 112f
                    typeface = Typeface.create(font, Typeface.BOLD)
                }
            canvas.drawText("“", cardLeft + innerPad - 4f, quoteSectionTop + 68f, quoteGlyphPaint)

            val barTop = quoteSectionTop + 66f
            val barBottom = barTop + quoteLayout.height
            paint.shader =
                LinearGradient(
                    0f,
                    barTop,
                    0f,
                    barBottom,
                    accentPrimary,
                    accentSecondary,
                    Shader.TileMode.CLAMP,
                )
            canvas.drawRoundRect(
                RectF(cardLeft + innerPad, barTop + 6f, cardLeft + innerPad + 10f, barBottom - 4f),
                5f,
                5f,
                paint,
            )
            paint.shader = null

            canvas.save()
            canvas.translate(cardLeft + innerPad + 38f, barTop)
            quoteLayout.draw(canvas)
            canvas.restore()

            // Card footer: smooth Riff sine-wave + RIFF pill badge
            val footerCy = cardRect.bottom - innerPad - 28f
            val badgeW = 148f
            val badgeH = 56f
            val badgeRect = RectF(cardRight - innerPad - badgeW, footerCy - badgeH / 2f, cardRight - innerPad, footerCy + badgeH / 2f)
            drawMiniWave(cardLeft + innerPad, badgeRect.left - 36f, footerCy, ColorUtils.setAlphaComponent(accentPrimary, 165))
            paint.color = pillBg
            canvas.drawRoundRect(badgeRect, 28f, 28f, paint)
            val brandPaint =
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = pillInk
                    textSize = 28f
                    textAlign = Paint.Align.CENTER
                    typeface = Typeface.create(font, Typeface.BOLD)
                }
            canvas.drawText("RIFF", badgeRect.centerX(), footerCy + 10f, brandPaint)
        } else {
            // === PURE TRACK SHOWCASE CARD (NO LYRICS) ===
            val artSize = if (story) 680f else 520f
            val textMaxW = (cardW - innerPad * 2).toInt()
            val titleLayout =
                makeLayout(
                    strings.metadata(track.title),
                    if (story) 58f else 48f,
                    inkPrimary,
                    textMaxW,
                    2,
                    bold = true,
                )
            val artistLayout =
                makeLayout(
                    strings.metadata(track.artist),
                    if (story) 36f else 32f,
                    accentPrimary,
                    textMaxW,
                    1,
                    bold = false,
                )
            val albumText = track.album.takeIf { it.isNotBlank() }?.let { strings.metadata(it) }
            val albumLayout =
                albumText?.let { makeLayout(it, 26f, inkMuted, textMaxW, 1, bold = false) }
            val totalCardH =
                (innerPad +
                    artSize +
                    52f +
                    titleLayout.height +
                    14f +
                    artistLayout.height +
                    (albumLayout?.let { 12f + it.height } ?: 0f) +
                    54f +
                    64f +
                    innerPad)
                    .coerceAtMost(height - 144f)
            val cardTop = ((height - totalCardH) / 2f).coerceAtLeast(72f)
            val cardRect = RectF(cardLeft, cardTop, cardRight, cardTop + totalCardH)

            paint.color = cardSurface
            paint.style = Paint.Style.FILL
            canvas.drawRoundRect(cardRect, 68f, 68f, paint)
            paint.color = cardBorder
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 3f
            canvas.drawRoundRect(cardRect, 68f, 68f, paint)
            paint.style = Paint.Style.FILL

            val artRect =
                RectF(
                    (width - artSize) / 2f,
                    cardTop + innerPad,
                    (width + artSize) / 2f,
                    cardTop + innerPad + artSize,
                )
            drawArtwork(artRect, coverShape, 64f)

            var y = artRect.bottom + 52f
            canvas.save()
            canvas.translate(cardLeft + innerPad, y)
            titleLayout.draw(canvas)
            canvas.restore()
            y += titleLayout.height + 14f

            canvas.save()
            canvas.translate(cardLeft + innerPad, y)
            artistLayout.draw(canvas)
            canvas.restore()
            y += artistLayout.height

            albumLayout?.let {
                y += 12f
                canvas.save()
                canvas.translate(cardLeft + innerPad, y)
                it.draw(canvas)
                canvas.restore()
                y += it.height
            }

            val footerCy = cardRect.bottom - innerPad - 28f
            val badgeW = 148f
            val badgeH = 56f
            val badgeRect =
                RectF(
                    cardRight - innerPad - badgeW,
                    footerCy - badgeH / 2f,
                    cardRight - innerPad,
                    footerCy + badgeH / 2f,
                )
            drawMiniWave(
                cardLeft + innerPad,
                badgeRect.left - 36f,
                footerCy,
                ColorUtils.setAlphaComponent(accentPrimary, 165),
            )
            paint.color = pillBg
            canvas.drawRoundRect(badgeRect, 28f, 28f, paint)
            val brandPaint =
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = pillInk
                    textSize = 28f
                    textAlign = Paint.Align.CENTER
                    typeface = Typeface.create(font, Typeface.BOLD)
                }
            canvas.drawText("RIFF", badgeRect.centerX(), footerCy + 10f, brandPaint)
        }

        bitmap
    }

@Composable
internal fun MusicSharePanel(
    track: Track,
    vm: LadViewModel,
    initialQuote: String = "",
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val strings = rememberText()
    val scope = rememberCoroutineScope()
    var quote by remember { mutableStateOf(initialQuote) }
    var story by remember { mutableStateOf(true) }
    var cardStyle by remember { mutableStateOf("tinted") }
    var image by remember { mutableStateOf<Bitmap?>(null) }
    var renderedKey by remember { mutableStateOf<Triple<String, Boolean, String>?>(null) }
    val ready = image != null && renderedKey == Triple(quote, story, cardStyle)
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var quoteResolved by remember(track.id) { mutableStateOf(false) }
    val snapshot = remember(track.id) { vm.playback.state.value }
    val settings = LocalLadSettings.current
    LaunchedEffect(track.id) {
        try {
            if (initialQuote.isBlank() && snapshot.current?.id == track.id) {
                val record = vm.lyrics.load(track)
                val elapsed =
                    if (snapshot.playing)
                        ((android.os.SystemClock.elapsedRealtime() - snapshot.positionTimestampMs)
                                .coerceAtLeast(0) * snapshot.speed)
                            .toLong()
                    else 0L
                quote =
                    MusicCardContent.currentLine(
                        record?.text.orEmpty(),
                        snapshot.positionMs + elapsed,
                        vm.appearance.lyricsOffset(track.id),
                    )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            quote = initialQuote
        } finally {
            quoteResolved = true
        }
    }
    LaunchedEffect(quote, story, cardStyle, quoteResolved) {
        if (!quoteResolved) return@LaunchedEffect
        error = null
        try {
            image =
                renderMusicCard(
                    context = context,
                    track = track,
                    quote = quote,
                    story = story,
                    accent = vm.appearance.albumAccent(track),
                    coverShape = settings.coverShape,
                    cardStyle = cardStyle,
                )
            renderedKey = Triple(quote, story, cardStyle)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            error = strings[R.string.card_failed]
        }
    }
    val save =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri
            ->
            val current = image
            if (uri != null && current != null)
                scope.launch {
                    busy = true
                    error = null
                    try {
                        withContext(Dispatchers.IO) {
                            context.contentResolver.openOutputStream(uri)?.use {
                                current.compress(Bitmap.CompressFormat.PNG, 100, it)
                            } ?: error("Output unavailable")
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (e: Exception) {
                        error = strings[R.string.card_failed]
                    } finally {
                        busy = false
                    }
                }
        }
    ExpressiveSheet(onClose) {
        Column(
            Modifier.fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                strings[R.string.share_card],
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            ChoiceChips(
                if (story) "story" else "post",
                listOf("story" to "9:16", "post" to "4:5"),
            ) {
                story = it == "story"
            }
            ChoiceChips(
                cardStyle,
                listOf(
                    "tinted" to strings[R.string.share_style_tinted],
                    "dark" to strings[R.string.share_style_dark],
                    "light" to strings[R.string.share_style_light],
                ),
            ) {
                cardStyle = it
            }
            if (image == null) {
                LinearWavyProgressIndicator(Modifier.fillMaxWidth())
            }
            image?.let {
                Box(
                    Modifier.fillMaxWidth(),
                    contentAlignment = androidx.compose.ui.Alignment.Center,
                ) {
                    Image(
                        it.asImageBitmap(),
                        strings[R.string.preview],
                        Modifier.heightIn(max = 380.dp)
                            .aspectRatio(it.width.toFloat() / it.height.coerceAtLeast(1))
                            .clip(RoundedCornerShape(24.dp)),
                    )
                }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FilledTonalButton(
                    { save.launch("Riff-card.png") },
                    modifier = Modifier.weight(1f),
                    enabled = ready && !busy,
                    shapes = ButtonDefaults.shapes(),
                ) {
                    Text(strings[R.string.save])
                }
                Button(
                    {
                        val current = image ?: return@Button
                        busy = true
                        scope.launch {
                            try {
                                val file =
                                    withContext(Dispatchers.IO) {
                                        val folder =
                                            File(context.cacheDir, "recaps").apply { mkdirs() }
                                        folder
                                            .listFiles()
                                            ?.filter {
                                                it.name.startsWith("music-") &&
                                                    System.currentTimeMillis() - it.lastModified() >
                                                        86400000
                                            }
                                            ?.forEach { it.delete() }
                                        File(folder, "music-${System.currentTimeMillis()}.png")
                                            .also { file ->
                                                file.outputStream().use {
                                                    current.compress(
                                                        Bitmap.CompressFormat.PNG,
                                                        100,
                                                        it,
                                                    )
                                                }
                                            }
                                    }
                                val uri =
                                    FileProvider.getUriForFile(
                                        context,
                                        "${context.packageName}.files",
                                        file,
                                    )
                                context.startActivity(
                                    Intent.createChooser(
                                        Intent(Intent.ACTION_SEND)
                                            .setType("image/png")
                                            .putExtra(Intent.EXTRA_STREAM, uri)
                                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                                        null,
                                    )
                                )
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (e: Exception) {
                                error = strings[R.string.card_failed]
                            } finally {
                                busy = false
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                    enabled = ready && !busy,
                    shapes = ButtonDefaults.shapes(),
                ) {
                    Text(strings[R.string.share_action])
                }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}

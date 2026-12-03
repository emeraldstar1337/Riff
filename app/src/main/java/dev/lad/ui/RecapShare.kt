@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.lad.ui

import android.content.Intent
import android.graphics.*
import android.graphics.drawable.BitmapDrawable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import coil.imageLoader
import coil.request.ImageRequest
import dev.lad.LadApplication
import dev.lad.R
import dev.lad.data.Track
import dev.lad.domain.CoverPalette
import dev.lad.i18n.rememberText
import dev.lad.statistics.*
import dev.lad.util.attempt
import java.io.File
import kotlinx.coroutines.*

@Composable
fun RecapShareButton(
    stats: MusicStats,
    slide: RecapSlide,
    label: String,
    tracks: List<Track> = emptyList(),
) {
    val strings = rememberText()
    val context = LocalContext.current
    val settings = LocalLadSettings.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    IconButton(
        onClick = {
            busy = true
            scope.launch {
                try {
                    attempt {
                            val file =
                                withContext(Dispatchers.IO) {
                                    val bitmap =
                                        Bitmap.createBitmap(1080, 1920, Bitmap.Config.ARGB_8888)
                                    try {
                                        val c = Canvas(bitmap)
                                        val paint =
                                            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                                        val font =
                                            androidx.core.content.res.ResourcesCompat.getFont(
                                                context,
                                                R.font.google_sans,
                                            )
                                        val lead = slide.ranking.firstOrNull()
                                        val artistImage =
                                            if (lead?.detail == "Artist" && settings.artistPhotos) {
                                                val repo =
                                                    (context.applicationContext as? LadApplication)
                                                        ?.artistPhotos
                                                val matchingTracks =
                                                    tracks.filter {
                                                        it.artist.contains(
                                                            lead.name,
                                                            ignoreCase = true,
                                                        )
                                                    }
                                                repo?.peek(lead.name)?.image
                                                    ?: repo?.find(lead.name, matchingTracks)?.image
                                            } else null
                                        val cover =
                                            artistImage
                                                ?: lead?.artwork
                                                ?: stats.tracks.firstOrNull()?.artwork
                                        val image =
                                            cover
                                                ?.let {
                                                    context.imageLoader
                                                        .execute(
                                                            ImageRequest.Builder(context)
                                                                .data(it)
                                                                .size(900)
                                                                .allowHardware(false)
                                                                .build()
                                                        )
                                                        .drawable as? BitmapDrawable
                                                }
                                                ?.bitmap
                                        val seedColor =
                                            image?.let { bmp ->
                                                val small =
                                                    Bitmap.createScaledBitmap(bmp, 72, 72, true)
                                                val px = IntArray(72 * 72)
                                                small.getPixels(px, 0, 72, 0, 0, 72, 72)
                                                if (small !== bmp) small.recycle()
                                                CoverPalette.seed(px)
                                            } ?: 0xFF7B5CE6.toInt()
                                        fun mix(a: Int, b: Int, f: Float): Int =
                                            Color.rgb(
                                                (Color.red(a) + (Color.red(b) - Color.red(a)) * f)
                                                    .toInt(),
                                                (Color.green(a) +
                                                        (Color.green(b) - Color.green(a)) * f)
                                                    .toInt(),
                                                (Color.blue(a) +
                                                        (Color.blue(b) - Color.blue(a)) * f)
                                                    .toInt(),
                                            )
                                        val hsl = FloatArray(3)
                                        androidx.core.graphics.ColorUtils.colorToHSL(seedColor, hsl)
                                        val h = if (hsl[1] < 0.08f) 248f else hsl[0]
                                        val aSat = if (hsl[1] < 0.08f) 0.24f else hsl[1].coerceIn(0.46f, 0.84f)
                                        val sSat = if (hsl[1] < 0.08f) 0.14f else (hsl[1] * 0.58f).coerceIn(0.24f, 0.54f)
                                        val h2 = (h + 46f) % 360f
                                        fun hslInt(hue: Float, sat: Float, lig: Float) =
                                            androidx.core.graphics.ColorUtils.HSLToColor(floatArrayOf(hue, sat, lig))
                                        val bgTop = hslInt(h, sSat, 0.135f)
                                        val bgBottom = hslInt(h, sSat * 0.9f, 0.075f)
                                        val cardBg = hslInt(h, sSat, 0.195f)
                                        val accentPrimary = hslInt(h, aSat, 0.80f)
                                        val accentSecondary = hslInt(h2, (aSat * 0.9f).coerceIn(0.40f, 0.80f), 0.79f)
                                        val inkMuted = hslInt(h, 0.20f, 0.78f)
                                        paint.shader =
                                            LinearGradient(
                                                0f,
                                                0f,
                                                0f,
                                                1920f,
                                                bgTop,
                                                bgBottom,
                                                Shader.TileMode.CLAMP,
                                            )
                                        c.drawRect(0f, 0f, 1080f, 1920f, paint)
                                        paint.shader = null

                                        // Riff Soundprint Ticket Card container
                                        paint.color = cardBg
                                        c.drawRoundRect(
                                            RectF(64f, 156f, 1016f, 1744f),
                                            72f,
                                            72f,
                                            paint,
                                        )
                                        // Perforated ticket side notches & dashed tear line
                                        paint.color = bgBottom
                                        c.drawCircle(64f, 1340f, 34f, paint)
                                        c.drawCircle(1016f, 1340f, 34f, paint)
                                        paint.color = Color.argb(65, 255, 255, 255)
                                        var dx = 128f
                                        while (dx < 944f) {
                                            c.drawRoundRect(
                                                RectF(dx, 1337f, (dx + 22f).coerceAtMost(950f), 1343f),
                                                3f,
                                                3f,
                                                paint,
                                            )
                                            dx += 42f
                                        }

                                        var contentTop = 280f
                                        if (image != null) {
                                            val artSize = 460f
                                            val artRect =
                                                RectF(
                                                    (1080f - artSize) / 2f,
                                                    236f,
                                                    (1080f + artSize) / 2f,
                                                    236f + artSize,
                                                )
                                            val clipKey = slide.shape.name.lowercase()
                                            val artPath = buildCoverAndroidPath(artRect, clipKey, 64f)
                                            c.save()
                                            c.clipPath(artPath)
                                            val side = minOf(image.width, image.height)
                                            val sx = (image.width - side) / 2
                                            val sy = (image.height - side) / 2
                                            c.drawBitmap(
                                                image,
                                                Rect(sx, sy, sx + side, sy + side),
                                                artRect,
                                                paint,
                                            )
                                            c.restore()
                                            contentTop = 796f
                                        } else {
                                            contentTop = 380f
                                        }

                                        fun text(
                                            value: String,
                                            x: Float,
                                            y: Float,
                                            maxWidth: Float,
                                            size: Float,
                                            bold: Boolean = true,
                                            maxLines: Int = 3,
                                            color: Int = Color.WHITE,
                                        ): Float {
                                            paint.color = color
                                            paint.textSize = size
                                            paint.typeface =
                                                if (bold) Typeface.create(font, Typeface.BOLD)
                                                else Typeface.create(font, Typeface.NORMAL)
                                            var cursor = y
                                            var line = ""
                                            var count = 0
                                            value.split(Regex("\\s+")).forEach { word ->
                                                val next =
                                                    if (line.isBlank()) word else "$line $word"
                                                if (
                                                    paint.measureText(next) > maxWidth &&
                                                        line.isNotBlank()
                                                ) {
                                                    if (count < maxLines) {
                                                        c.drawText(line, x, cursor, paint)
                                                        cursor += size * 1.18f
                                                        count++
                                                    }
                                                    line = word
                                                } else line = next
                                            }
                                            if (count < maxLines && line.isNotBlank()) {
                                                c.drawText(line, x, cursor, paint)
                                                cursor += size * 1.18f
                                            }
                                            return cursor
                                        }

                                        text(
                                            strings.format(R.string.recap_share_lad, label),
                                            76f,
                                            114f,
                                            928f,
                                            30f,
                                            true,
                                            1,
                                            accentPrimary,
                                        )
                                        // Clean M3E eyebrow capsule
                                        paint.textSize = 30f
                                        paint.typeface = Typeface.create(font, Typeface.BOLD)
                                        val tagW = (paint.measureText(slide.title) + 76f).coerceAtMost(860f)
                                        paint.color = Color.argb(46, 213, 182, 255)
                                        c.drawRoundRect(
                                            RectF(112f, contentTop - 44f, 112f + tagW, contentTop + 22f),
                                            33f,
                                            33f,
                                            paint,
                                        )
                                        paint.color = accentSecondary
                                        c.drawCircle(142f, contentTop - 11f, 9f, paint)
                                        text(
                                            slide.title,
                                            166f,
                                            contentTop,
                                            tagW - 68f,
                                            30f,
                                            true,
                                            1,
                                            Color.WHITE,
                                        )

                                        var y =
                                            text(
                                                slide.value,
                                                112f,
                                                contentTop + 132f,
                                                856f,
                                                if (slide.value.length < 10) 118f else 70f,
                                                true,
                                                2,
                                                accentPrimary,
                                            )
                                        text(
                                            slide.caption,
                                            112f,
                                            y + 18f,
                                            856f,
                                            34f,
                                            false,
                                            2,
                                            inkMuted,
                                        )

                                        // Lower ticket barcode waveform from 24-hour distribution
                                        val hours = stats.hours.ifEmpty { List(24) { 1L } }
                                        val maxH = (hours.maxOrNull() ?: 1L).coerceAtLeast(1L)
                                        val barGap = 10f
                                        val barW = (856f - barGap * 23f) / 24f
                                        val barBaseY = 1560f
                                        hours.forEachIndexed { h, v ->
                                            val norm = (v.toFloat() / maxH).coerceAtLeast(0.18f)
                                            val bh = 160f * norm
                                            val left = 112f + h * (barW + barGap)
                                            paint.color =
                                                if (h == stats.favoriteHour) accentSecondary
                                                else accentPrimary
                                            c.drawRoundRect(
                                                RectF(
                                                    left,
                                                    barBaseY - bh / 2f,
                                                    left + barW,
                                                    barBaseY + bh / 2f,
                                                ),
                                                barW / 2f,
                                                barW / 2f,
                                                paint,
                                            )
                                        }

                                        text(
                                            strings[R.string.my_music_my_rhythm],
                                            76f,
                                            1848f,
                                            928f,
                                            28f,
                                            false,
                                            1,
                                            accentPrimary,
                                        )
                                        val directory =
                                            File(context.cacheDir, "recaps").apply { mkdirs() }
                                        val file = File(directory, "lad-recap.png")
                                        file.outputStream().use {
                                            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                                        }
                                        file
                                    } finally {
                                        bitmap.recycle()
                                    }
                                }
                            val uri =
                                FileProvider.getUriForFile(
                                    context,
                                    "${context.packageName}.files",
                                    file,
                                )
                            val intent =
                                Intent(Intent.ACTION_SEND).apply {
                                    type = "image/png"
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                            context.startActivity(
                                Intent.createChooser(
                                    intent,
                                    strings[R.string.save_or_share_your_recap],
                                )
                            )
                        }
                        .onFailure { error = it.message }
                } finally {
                    busy = false
                }
            }
        },
        enabled = !busy,
    ) {
        Icon(Icons.Default.Share, strings[R.string.save_recap_card])
    }
    error?.let {
        AlertDialog(
            onDismissRequest = { error = null },
            title = { Text(strings[R.string.could_not_create_the_recap_card]) },
            text = { Text(it) },
            confirmButton = {
                TextButton(
                    { error = null },
                    shapes = ButtonDefaults.shapes(),
                ) {
                    Text(strings[R.string.ok])
                }
            },
        )
    }
}

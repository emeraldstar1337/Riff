package dev.lad.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.graphics.drawable.BitmapDrawable
import android.os.Bundle
import android.widget.RemoteViews
import androidx.core.graphics.ColorUtils
import coil.imageLoader
import coil.request.ImageRequest
import dev.lad.LadApplication
import dev.lad.MainActivity
import dev.lad.R
import dev.lad.domain.CoverPalette
import dev.lad.i18n.AppLanguage
import dev.lad.playback.PlaybackState
import dev.lad.ui.buildCoverAndroidPath
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

open class RiffWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        refreshAsync(context, goAsync())
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        manager: AppWidgetManager,
        id: Int,
        options: Bundle,
    ) {
        refreshAsync(context, goAsync())
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val action =
            intent.action?.takeIf { it.startsWith("dev.lad.widget.") }?.substringAfterLast('.')
                ?: return
        if (action !in listOf("toggle", "next", "previous", "favorite")) return
        val app = context.applicationContext as? LadApplication ?: return
        val pending = goAsync()
        app.persistenceScope.launch {
            try {
                withTimeoutOrNull(4000) { app.playback.awaitCommand(action) }
            } finally {
                pending.finish()
            }
        }
    }

    private data class WidgetPalette(
        val bgTop: Int,
        val bgBottom: Int,
        val accentPrimary: Int,
        val accentSecondary: Int,
        val inkPrimary: Int,
        val inkOnAccent: Int,
    )

    companion object {
        private val update = AtomicReference<Job?>(null)
        @Volatile private var signature: String? = null

        fun changed(context: Context, state: PlaybackState) {
            val key =
                "${state.current?.id}:${state.current?.artwork}:${state.current?.title}:${state.current?.artist}:${state.current?.favorite}:${state.playing}"
            if (key == signature) return
            signature = key
            refresh(context)
        }

        private fun refreshAsync(context: Context, pending: PendingResult) {
            val app = context.applicationContext as? LadApplication
            if (app == null) {
                pending.finish()
                return
            }
            val job = refreshInternal(context, app)
            if (job == null) {
                pending.finish()
                return
            }
            app.persistenceScope.launch {
                try {
                    withTimeoutOrNull(8000) { job.join() }
                } finally {
                    pending.finish()
                }
            }
        }

        fun refresh(context: Context) {
            val app = context.applicationContext as? LadApplication ?: return
            refreshInternal(context, app)
        }

        private fun paletteFromBitmap(cover: Bitmap?): WidgetPalette {
            val seed =
                cover?.let { src ->
                    val small = Bitmap.createScaledBitmap(src, 64, 64, true)
                    val px = IntArray(64 * 64)
                    small.getPixels(px, 0, 64, 0, 0, 64, 64)
                    if (small !== src) small.recycle()
                    CoverPalette.seed(px)
                } ?: 0xFF7B5CE6.toInt()
            val hsl = FloatArray(3)
            ColorUtils.colorToHSL(seed, hsl)
            val hue = if (hsl[1] < 0.08f) 248f else hsl[0]
            val aSat = if (hsl[1] < 0.08f) 0.28f else hsl[1].coerceIn(0.45f, 0.84f)
            val sSat = if (hsl[1] < 0.08f) 0.16f else (hsl[1] * 0.56f).coerceIn(0.24f, 0.54f)
            val hue2 = (hue + 44f) % 360f
            fun hslInt(h: Float, s: Float, l: Float) =
                ColorUtils.HSLToColor(floatArrayOf(h, s, l))
            return WidgetPalette(
                bgTop = hslInt(hue, sSat, 0.17f),
                bgBottom = hslInt(hue, sSat * 0.9f, 0.09f),
                accentPrimary = hslInt(hue, aSat, 0.80f),
                accentSecondary = hslInt(hue2, (aSat * 0.9f).coerceIn(0.40f, 0.80f), 0.79f),
                inkPrimary = hslInt(hue, 0.20f, 0.97f),
                inkOnAccent = hslInt(hue, sSat, 0.11f),
            )
        }

        private fun renderShapedCover(source: Bitmap, sizePx: Int, shapeKey: String): Bitmap {
            val out = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            val rect = RectF(0f, 0f, sizePx.toFloat(), sizePx.toFloat())
            val path = buildCoverAndroidPath(rect, shapeKey, sizePx * 0.24f)
            canvas.save()
            canvas.clipPath(path)
            val side = minOf(source.width, source.height)
            val sx = (source.width - side) / 2
            val sy = (source.height - side) / 2
            canvas.drawBitmap(source, Rect(sx, sy, sx + side, sy + side), rect, paint)
            canvas.restore()
            return out
        }

        private fun renderCompactBackdrop(palette: WidgetPalette): Bitmap {
            val w = 320
            val h = 96
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
            val c = Canvas(out)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.shader =
                LinearGradient(
                    0f,
                    0f,
                    w.toFloat(),
                    h.toFloat(),
                    palette.bgTop,
                    palette.bgBottom,
                    Shader.TileMode.CLAMP,
                )
            c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
            p.shader = null
            val wp =
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = 3f
                    strokeCap = Paint.Cap.ROUND
                    color = ColorUtils.setAlphaComponent(palette.accentPrimary, 46)
                }
            val wave = Path()
            var x = 0f
            while (x <= w) {
                val y = h * 0.65f + sin((x / w) * 3.0 * 2.0 * PI).toFloat() * 7f
                if (x == 0f) wave.moveTo(x, y) else wave.lineTo(x, y)
                x += 10f
            }
            c.drawPath(wave, wp)
            return out
        }

        private fun renderArtworkBackdrop(cover: Bitmap?, palette: WidgetPalette): Bitmap {
            val w = 240
            val h = 160
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
            val c = Canvas(out)
            val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            if (cover != null) {
                val tiny = Bitmap.createScaledBitmap(cover, 24, 24, true)
                c.drawBitmap(tiny, null, RectF(0f, 0f, w.toFloat(), h.toFloat()), p)
                if (tiny !== cover) tiny.recycle()
                p.shader =
                    LinearGradient(
                        0f,
                        0f,
                        0f,
                        h.toFloat(),
                        intArrayOf(
                            ColorUtils.setAlphaComponent(palette.bgTop, 212),
                            ColorUtils.setAlphaComponent(palette.bgBottom, 238),
                            ColorUtils.setAlphaComponent(palette.bgBottom, 252),
                        ),
                        floatArrayOf(0f, 0.56f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
                p.shader = null
            } else {
                p.shader =
                    LinearGradient(
                        0f,
                        0f,
                        w.toFloat(),
                        h.toFloat(),
                        palette.bgTop,
                        palette.bgBottom,
                        Shader.TileMode.CLAMP,
                    )
                c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
                p.shader = null
            }
            return out
        }

        private fun renderPlayButtonBg(
            w: Int,
            h: Int,
            color: Int,
            playing: Boolean,
        ): Bitmap {
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(out)
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
            // M3 Expressive play/pause shape morph right on the home screen: squircle when playing, pill/circle when paused
            val radius = if (playing) h * 0.30f else h * 0.50f
            c.drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), radius, radius, p)
            return out
        }

        private fun refreshInternal(context: Context, app: LadApplication): Job? {
            val manager = AppWidgetManager.getInstance(context)
            val ids =
                (manager.getAppWidgetIds(ComponentName(context, RiffWidget::class.java)).toList() +
                        manager
                            .getAppWidgetIds(ComponentName(context, RiffArtworkWidget::class.java))
                            .toList())
                    .distinct()
            if (ids.isEmpty()) return null
            val job =
                app.persistenceScope.launch {
                    val state = app.playback.state.value
                    val coverShape =
                        runCatching { app.settings.settings.first().coverShape }
                            .getOrDefault("rounded")
                    val prefs = app.getSharedPreferences("widget_state", Context.MODE_PRIVATE)
                    val current = state.current
                    if (current != null) {
                        prefs
                            .edit()
                            .putString("title", current.title)
                            .putString("artist", current.artist)
                            .putString("artwork", current.artwork)
                            .putBoolean("favorite", current.favorite)
                            .apply()
                    } else if (
                        state.queueLoaded &&
                            state.queue.entries.isEmpty() &&
                            state.queue.source.isEmpty()
                    ) {
                        // Queue was explicitly cleared / all tracks removed — don't show stale removed track
                        prefs.edit().clear().apply()
                    }
                    val local = AppLanguage.context(app)
                    val resources = dev.lad.i18n.TextResources(local)
                    val title =
                        current?.title
                            ?: prefs.getString("title", null)
                            ?: local.getString(R.string.lad)
                    val artist =
                        current?.artist
                            ?: prefs.getString("artist", null)
                            ?: local.getString(R.string.widget_open_music)
                    val favorite = current?.favorite ?: prefs.getBoolean("favorite", false)
                    val art = current?.artwork ?: prefs.getString("artwork", null)
                    val rawCover =
                        try {
                            (app.imageLoader
                                    .execute(
                                        ImageRequest.Builder(app)
                                            .data(art)
                                            .size(360)
                                            .allowHardware(false)
                                            .build()
                                    )
                                    .drawable as? BitmapDrawable)
                                ?.bitmap
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            null
                        }
                    val palette = paletteFromBitmap(rawCover)
                    val widgetModes =
                        ids.associateWith { id ->
                            val options = manager.getAppWidgetOptions(id)
                            manager.getAppWidgetInfo(id)?.provider?.className ==
                                RiffArtworkWidget::class.java.name ||
                                options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT) >= 180
                        }
                    val needsCompact = widgetModes.values.any { !it }
                    val needsLarge = widgetModes.values.any { it }
                    val shapedCover = rawCover?.let { renderShapedCover(it, 176, coverShape) }
                    val compactBg = if (needsCompact) renderCompactBackdrop(palette) else null
                    val artworkBg = if (needsLarge) renderArtworkBackdrop(rawCover, palette) else null
                    val compactPlayBg =
                        if (needsCompact) renderPlayButtonBg(96, 96, palette.accentPrimary, state.playing)
                        else null
                    val largePlayBg =
                        if (needsLarge) renderPlayButtonBg(144, 96, palette.accentPrimary, state.playing)
                        else null

                    ids.forEach { id ->
                        val large = widgetModes[id] == true
                        val views =
                            RemoteViews(
                                app.packageName,
                                if (large) R.layout.widget_artwork else R.layout.widget_compact,
                            )
                        val bg = if (large) artworkBg else compactBg
                        if (bg != null) views.setImageViewBitmap(R.id.widget_bg, bg)
                        views.setTextViewText(R.id.widget_title, resources.metadata(title))
                        views.setTextViewText(R.id.widget_artist, resources.metadata(artist))
                        views.setTextColor(R.id.widget_title, palette.inkPrimary)
                        views.setTextColor(R.id.widget_artist, palette.accentPrimary)
                        if (large) {
                            views.setTextColor(R.id.widget_badge, palette.accentSecondary)
                            views.setImageViewResource(
                                R.id.widget_favorite,
                                if (favorite) R.drawable.widget_fav_on else R.drawable.widget_fav_off,
                            )
                            views.setInt(
                                R.id.widget_favorite,
                                "setColorFilter",
                                if (favorite) palette.accentSecondary else palette.inkPrimary,
                            )
                            views.setContentDescription(
                                R.id.widget_favorite,
                                local.getString(
                                    if (favorite) R.string.remove_from_favourites
                                    else R.string.add_to_favourites
                                ),
                            )
                        }
                        if (shapedCover != null) {
                            views.setImageViewBitmap(R.id.widget_cover, shapedCover)
                        } else {
                            views.setImageViewResource(
                                R.id.widget_cover,
                                R.drawable.ic_riff_foreground,
                            )
                        }
                        val playBg = if (large) largePlayBg else compactPlayBg
                        if (playBg != null) views.setImageViewBitmap(R.id.widget_play_bg, playBg)
                        views.setImageViewResource(
                            R.id.widget_play,
                            if (state.playing) R.drawable.widget_pause else R.drawable.widget_play,
                        )
                        views.setInt(R.id.widget_play, "setColorFilter", palette.inkOnAccent)
                        views.setInt(R.id.widget_previous, "setColorFilter", palette.inkPrimary)
                        views.setInt(R.id.widget_next, "setColorFilter", palette.inkPrimary)
                        views.setContentDescription(
                            R.id.widget_play,
                            local.getString(
                                if (state.playing) R.string.pause else R.string.library_screens_play
                            ),
                        )
                        views.setContentDescription(
                            R.id.widget_next,
                            local.getString(R.string.next),
                        )
                        views.setContentDescription(
                            R.id.widget_previous,
                            local.getString(R.string.previous),
                        )
                        views.setOnClickPendingIntent(
                            R.id.widget_root,
                            PendingIntent.getActivity(
                                app,
                                0,
                                Intent(app, MainActivity::class.java),
                                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                            ),
                        )
                        val actions =
                            buildList {
                                add(R.id.widget_play to "toggle")
                                add(R.id.widget_next to "next")
                                add(R.id.widget_previous to "previous")
                                if (large) add(R.id.widget_favorite to "favorite")
                            }
                        actions.forEach { (view, action) ->
                            views.setOnClickPendingIntent(
                                view,
                                PendingIntent.getBroadcast(
                                    app,
                                    view,
                                    Intent(app, RiffWidget::class.java)
                                        .setAction("dev.lad.widget.$action"),
                                    PendingIntent.FLAG_UPDATE_CURRENT or
                                        PendingIntent.FLAG_IMMUTABLE,
                                ),
                            )
                        }
                        manager.updateAppWidget(id, views)
                    }
                }
            update.getAndSet(job)?.cancel()
            return job
        }
    }
}

class RiffArtworkWidget : RiffWidget()

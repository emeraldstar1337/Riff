package dev.lad.data

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import dev.lad.BuildConfig
import dev.lad.R
import dev.lad.domain.LyricsMatch
import dev.lad.domain.OnlineLyrics
import dev.lad.i18n.AppLanguage
import dev.lad.i18n.TextResources
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class LyricsRepository(
    private val context: Context,
    private val dao: MusicDao,
    private val fetch: (suspend (String) -> LyricsHttpReply)? = null,
) {
    private val strings
        get() = TextResources(AppLanguage.context(context))

    private val stateLock = Mutex()
    private val cache = linkedMapOf<String, Pair<Long, String?>>()
    private var lastRequest = 0L
    private var retryAfter = 0L

    suspend fun load(track: Track): LyricsRecord? = dao.lyrics(track.id)

    suspend fun import(id: Long, uri: Uri) =
        withContext(Dispatchers.IO) {
            val bytes =
                context.contentResolver.openInputStream(uri)?.use { it.readBytesLimited(2_000_000) }
                    ?: error(strings[R.string.could_not_open_the_lyrics_file])
            dao.saveLyrics(
                LyricsRecord(
                    id,
                    bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF"),
                    strings[R.string.lrc_txt_file],
                )
            )
        }

    suspend fun search(
        title: String,
        artist: String,
        durationMs: Long = 0,
        album: String = "",
    ): List<OnlineLyrics> {
        if (title.isBlank()) return emptyList()
        val body =
            request("search?" + query("track_name" to title.trim(), "artist_name" to artist.trim()))
                ?: return emptyList()
        val array = runCatching { JSONArray(body) }.getOrNull() ?: return emptyList()
        val candidates =
            (0 until array.length()).mapNotNull { i ->
                runCatching { parseOnline(array.getJSONObject(i)) }.getOrNull()
            }
        return LyricsMatch.rank(candidates, title, artist, durationMs, album)
    }

    suspend fun findSynced(track: Track): OnlineLyrics? {
        if (track.title.isBlank() || track.artist.isBlank()) return null
        val signature =
            query(
                "track_name" to track.title,
                "artist_name" to track.artist,
                "album_name" to track.album,
                "duration" to (track.durationMs / 1000.0).toString(),
            )
        if (track.durationMs in 1000..3_600_000) {
            request("get?$signature")?.let { body ->
                val candidate = runCatching { parseOnline(JSONObject(body)) }.getOrNull()
                if (
                    candidate != null &&
                        LyricsMatch.exact(candidate, track.title, track.artist, track.durationMs)
                )
                    return candidate
            }
        }
        return search(track.title, track.artist, track.durationMs, track.album).firstOrNull {
            LyricsMatch.exact(it, track.title, track.artist, track.durationMs)
        }
    }

    suspend fun save(id: Long, text: String, source: String) =
        dao.saveLyrics(LyricsRecord(id, text, source))

    private suspend fun request(path: String): String? =
        withContext(Dispatchers.IO) {
            val waitMs =
                stateLock.withLock {
                    val now = SystemClock.elapsedRealtime()
                    cache[path]
                        ?.takeIf { now - it.first < 600_000 }
                        ?.let {
                            return@withContext it.second
                        }
                    if (now < retryAfter) {
                        error(
                            strings.format(
                                R.string.lrclib_asks_you_to_wait_s,
                                (retryAfter - now) / 1000 + 1,
                            )
                        )
                    }
                    val scheduled = maxOf(now, lastRequest + 300L)
                    lastRequest = scheduled
                    (scheduled - now).coerceAtLeast(0L)
                }
            if (waitMs > 0L) delay(waitMs)
            currentCoroutineContext().ensureActive()
            val url = "https://lrclib.net/api/$path"
            val response = fetch?.invoke(url) ?: fetchLyricsUrl(url)
            currentCoroutineContext().ensureActive()
            if (response.code == 429) {
                val safeRetry = response.retrySeconds.coerceIn(1L, 3600L)
                stateLock.withLock {
                    retryAfter = SystemClock.elapsedRealtime() + safeRetry * 1000L
                }
                error(strings.format(R.string.lrclib_is_busy_try_again_in, safeRetry))
            }
            if (response.code != 200 && response.code != 404)
                error(strings.format(R.string.lyrics_service_response, response.code))
            val body = response.body.takeIf { response.code == 200 }
            stateLock.withLock {
                if (cache.size >= 64 && !cache.containsKey(path)) cache.remove(cache.keys.first())
                cache[path] = SystemClock.elapsedRealtime() to body
            }
            body
        }
}

private fun JSONObject.optCleanString(key: String): String =
    if (isNull(key)) "" else optString(key).takeUnless { it == "null" }.orEmpty()

internal fun parseOnline(item: JSONObject): OnlineLyrics {
    val synced = item.optCleanString("syncedLyrics").takeIf { it.isNotBlank() }
    return OnlineLyrics(
        item.optCleanString("trackName"),
        item.optCleanString("artistName"),
        item.optCleanString("albumName"),
        item.optDouble("duration", 0.0).toInt(),
        synced.orEmpty(),
        synced != null,
    )
}

data class LyricsHttpReply(val code: Int, val body: String, val retrySeconds: Long = 60)

private val lyricsHttpClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .build()
}

private fun query(vararg pairs: Pair<String, String>) =
    pairs.joinToString("&") { it.first + "=" + URLEncoder.encode(it.second, "UTF-8") }

private suspend fun fetchLyricsUrl(url: String): LyricsHttpReply {
    val request =
        Request.Builder()
            .url(url)
            .header("User-Agent", "Lad/${BuildConfig.VERSION_NAME} (personal Android music player)")
            .build()
    val call = lyricsHttpClient.newCall(request)
    return suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        response.use { res ->
                            val code = res.code
                            val body =
                                if (code == 200) {
                                    res.body?.byteStream()?.use {
                                        it.readBytesLimited(2_000_000).toString(Charsets.UTF_8)
                                    } ?: ""
                                } else ""
                            val retry =
                                res.header("Retry-After")?.toLongOrNull()?.coerceIn(1L, 3600L)
                                    ?: 60L
                            if (cont.isActive) cont.resume(LyricsHttpReply(code, body, retry))
                        }
                    } catch (t: Throwable) {
                        if (cont.isActive) cont.resumeWithException(t)
                    }
                }
            }
        )
    }
}

private fun java.io.InputStream.readBytesLimited(limit: Int): ByteArray {
    val output = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val n = read(buffer)
        if (n < 0) break
        require(output.size() + n <= limit) { "The lyrics file is too large" }
        output.write(buffer, 0, n)
    }
    return output.toByteArray()
}

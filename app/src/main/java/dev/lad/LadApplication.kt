package dev.lad

import android.app.Application
import androidx.room.Room
import androidx.room.withTransaction
import dev.lad.data.*
import dev.lad.domain.QueueRevision
import dev.lad.domain.QueueSnapshot
import dev.lad.domain.SoundProfile
import dev.lad.i18n.AppLanguage
import dev.lad.i18n.TextResources
import dev.lad.playback.PlaybackRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class LadApplication : Application(), coil.ImageLoaderFactory {
    private val artwork by lazy { ArtworkRepository(this) }

    override fun newImageLoader() =
        coil.ImageLoader.Builder(this)
            .components { add(ArtworkRepository.Factory(artwork)) }
            .crossfade(false)
            .build()

    val trackAppearance by lazy { TrackAppearance(this) }
    val artistPhotos by lazy { ArtistPhotos(this) }
    val lyrics by lazy { LyricsRepository(this, music.dao) }
    val mediaTools by lazy { MediaTools(this) }

    val persistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Single process-wide serialized persistence channels so PlaybackService restarts
    // can never race or let an older delayed write overwrite newer queue/EQ/stats state.
    internal val queueSaves = Channel<Pair<QueueSnapshot, List<QueueRevision>>>(Channel.CONFLATED)
    internal val listenWrites = Channel<Any?>(Channel.UNLIMITED)
    internal val soundWrites = Channel<Pair<String, SoundProfile>>(Channel.UNLIMITED)

    lateinit var database: LadDatabase
        private set

    lateinit var settings: SettingsStore
        private set

    lateinit var music: MusicRepository
        private set

    lateinit var playback: PlaybackRepository
        private set

    private suspend fun persistWithRetry(block: suspend () -> Unit) {
        var failure: Exception? = null
        repeat(3) { index ->
            try {
                block()
                return
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                failure = error
                if (index < 2) delay(500L * (index + 1))
            }
        }
        val message = TextResources(AppLanguage.context(this))[R.string.save_failed]
        android.util.Log.w("LadPersistence", message, failure)
        playback.reportError(message)
    }

    override fun onCreate() {
        super.onCreate()
        AppLanguage.sync(this)
        database =
            Room.databaseBuilder(this, LadDatabase::class.java, "lad.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                .build()
        settings = SettingsStore(this)
        music = MusicRepository(this, database)
        playback = PlaybackRepository(this)
        persistenceScope.launch {
            for ((snapshot, history) in queueSaves) persistWithRetry {
                settings.saveQueue(snapshot, history)
            }
        }
        persistenceScope.launch {
            for (row in listenWrites) persistWithRetry {
                when (row) {
                    null -> {
                        database.withTransaction {
                            music.dao.clearStatistics()
                            music.dao.clearRuns()
                        }
                    }
                    is Listen -> music.dao.saveListen(row)
                    is PlaybackRun -> music.dao.saveRun(row)
                }
            }
        }
        persistenceScope.launch {
            for (first in soundWrites) {
                delay(250)
                val pending = mutableMapOf(first.first to first.second)
                while (true) {
                    val next = soundWrites.tryReceive().getOrNull() ?: break
                    pending[next.first] = next.second
                }
                pending.forEach { (device, profile) ->
                    persistWithRetry { settings.updateAudioProfile(device, profile) }
                }
            }
        }
        val power = getSystemService(android.os.PowerManager::class.java)
        playback.systemSaving.value = power.isPowerSaveMode
        androidx.core.content.ContextCompat.registerReceiver(
            this,
            object : android.content.BroadcastReceiver() {
                override fun onReceive(
                    context: android.content.Context,
                    intent: android.content.Intent,
                ) {
                    playback.systemSaving.value = power.isPowerSaveMode
                }
            },
            android.content.IntentFilter(android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }
}

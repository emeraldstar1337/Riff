package dev.lad.playback

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.core.net.toUri
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.*
import androidx.room.withTransaction
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import dev.lad.LadApplication
import dev.lad.MainActivity
import dev.lad.R
import dev.lad.data.*
import dev.lad.domain.*
import dev.lad.i18n.AppLanguage
import dev.lad.i18n.TextResources
import dev.lad.util.attempt
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first

@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class PlaybackService : MediaSessionService() {
    private val strings
        get() = TextResources(AppLanguage.context(this))

    companion object {
        @Volatile internal var serviceTicks = 0L
        @Volatile internal var timerTicks = 0L
        @Volatile internal var incomingPrepared = false
    }

    private class Slot(val player: ExoPlayer, val gain: GainAudioProcessor) {
        var gainTag: String? = null
        var peakTag: String? = null
        var audioTrack: android.media.AudioTrack? = null
        var routingListener: android.media.AudioRouting.OnRoutingChangedListener? = null
        @Volatile var released = false
    }

    private lateinit var active: Slot
    private val player
        get() = active.player

    private var spare: Slot? = null
    private var fadeActive = false
    private var fadeListen: ListeningSession? = null
    private var fadeFraction = 0f
    private var fadeAnchorElapsedMs = 0L
    private var fadeTotalMs = 0L
    private var fadePausedElapsedMs = 0L
    private var fadeJob: Job? = null
    private var failedFadeNextId: Long? = null
    private lateinit var session: MediaSession
    private val audioAttributes =
        AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val ready = CompletableDeferred<Unit>()
    private val queue = QueueManager()
    private val app
        get() = application as LadApplication

    private var tracks = emptyMap<Long, Track>()
    @Volatile private var settings = Settings()
    private val effectiveSpeed
        get() = if (settings.bitPerfect) 1f else settings.speed

    private val effectiveFade
        get() = if (settings.bitPerfect) 0 else settings.crossfadeSeconds

    private var destroying = false
    private val usb by lazy {
        UsbBitPerfect(this) { if (::active.isInitialized && !destroying) publish() }
    }
    private val liveProfiles = mutableMapOf<String, SoundProfile>()
    private var deviceKey = "speaker"
    private var deviceName = "Phone speaker"
    private val audioManager by lazy { getSystemService(android.media.AudioManager::class.java) }
    private val deviceCallback =
        object : android.media.AudioDeviceCallback() {
            override fun onAudioDevicesAdded(
                addedDevices: Array<out android.media.AudioDeviceInfo>
            ) {
                updateRoute()
            }

            override fun onAudioDevicesRemoved(
                removedDevices: Array<out android.media.AudioDeviceInfo>
            ) {
                updateRoute()
            }
        }
    private var listen: ListeningSession? = null
    private var sleepUntil = 0L
    private var syncing = false
    private var error: String? = null
    private var failures = 0
    private var offloadBlocked = false
    private var recoveredTrackId: Long? = null
    private var previousTick = SystemClock.elapsedRealtime()
    private var wasPlaying = false
    private val journal = QueueHistory()
    private val wakeups = Channel<Unit>(Channel.CONFLATED)
    private var runId = UUID.randomUUID().toString()
    private var runStarted = System.currentTimeMillis()
    private var runTotal = 0L
    private var pausedAt = 0L

    override fun onCreate() {
        super.onCreate()
        usb.start()
        active = createSlot(true)
        audioManager.registerAudioDeviceCallback(deviceCallback, android.os.Handler(mainLooper))
        updateRoute()
        val activity =
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        session =
            MediaSession.Builder(this, player)
                .setSessionActivity(activity)
                .setCallback(
                    object : MediaSession.Callback {
                        override fun onConnect(
                            session: MediaSession,
                            controller: MediaSession.ControllerInfo,
                        ): MediaSession.ConnectionResult {
                            val commands =
                                if (controller.packageName == packageName)
                                    MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
                                        .buildUpon()
                                        .add(SessionCommand(COMMAND, Bundle.EMPTY))
                                        .build()
                                else MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
                            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                                .setAvailableSessionCommands(commands)
                                .build()
                        }

                        override fun onCustomCommand(
                            session: MediaSession,
                            controller: MediaSession.ControllerInfo,
                            command: SessionCommand,
                            args: Bundle,
                        ): ListenableFuture<SessionResult> {
                            val result = SettableFuture.create<SessionResult>()
                            if (
                                command.customAction != COMMAND ||
                                    controller.packageName != packageName
                            ) {
                                result.set(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
                                return result
                            }
                            scope.launch {
                                ready.await()
                                attempt { handle(args) }
                                    .onSuccess {
                                        result.set(SessionResult(SessionResult.RESULT_SUCCESS))
                                    }
                                    .onFailure {
                                        error = it.message ?: strings[R.string.playback_error]
                                        publish()
                                        result.set(SessionResult(SessionError.ERROR_UNKNOWN))
                                    }
                            }
                            return result
                        }
                    }
                )
                .build()
        scope.launch {
            try {
                journal.load(app.settings.queueHistory.first())
                settings = app.settings.settings.first()
                usb.setEnabled(settings.bitPerfect)
                player.setHandleAudioBecomingNoisy(settings.pauseOnDisconnect)
                player.setPlaybackSpeed(effectiveSpeed)
                updateRoute()
                updateGain(active)
                tracks =
                    app.music.dao
                        .availableTracks()
                        .filter { eligible(it, settings) }
                        .associateBy { it.id }
                app.settings.queue.first()?.let { saved ->
                    val kept =
                        saved.entries.mapIndexedNotNull { i, e ->
                            if (e.trackId in tracks) i to e else null
                        }
                    if (kept.isNotEmpty()) {
                        val index =
                            kept
                                .indexOfFirst { it.first >= saved.index }
                                .let { if (it < 0) kept.lastIndex else it }
                        queue.restore(
                            saved.copy(
                                source = saved.source.filter { it in tracks },
                                entries = kept.map { it.second },
                                index = index,
                                playbackMs =
                                    if (kept[index].first == saved.index) saved.playbackMs else 0,
                            )
                        )
                        rebuild(false, queue.state.playbackMs)
                    }
                }
            } catch (e: Exception) {
                error = e.message
            } finally {
                ready.complete(Unit)
                publish()
            }
            launch {
                app.settings.settings.collect { next ->
                    val previous = settings
                    val fadeChanged = previous.crossfadeSeconds != next.crossfadeSeconds
                    val bitChanged = previous.bitPerfect != next.bitPerfect
                    val hadNativeOutput = usb.hasNativeOutput
                    if (!next.statistics && settings.statistics) {
                        flushListen()
                        listen = null
                        fadeListen = null
                    }
                    settings = next
                    if (bitChanged) usb.setEnabled(next.bitPerfect)
                    if (previous.pauseOnDisconnect != next.pauseOnDisconnect)
                        player.setHandleAudioBecomingNoisy(next.pauseOnDisconnect)
                    spare?.player?.setHandleAudioBecomingNoisy(next.pauseOnDisconnect)
                    if (previous.speed != next.speed || bitChanged) {
                        player.setPlaybackSpeed(effectiveSpeed)
                        spare?.player?.setPlaybackSpeed(effectiveSpeed)
                    }
                    if (previous.audioProfiles != next.audioProfiles || bitChanged) updateRoute()
                    if (previous.replayGain != next.replayGain) {
                        updateGain(active)
                        spare?.let { updateGain(it) }
                    }
                    if (
                        previous.speed != next.speed ||
                            previous.replayGain != next.replayGain ||
                            fadeChanged ||
                            previous.visualizer != next.visualizer ||
                            bitChanged
                    ) {
                        applyAudioPolicy()
                        wakeups.trySend(Unit)
                    }
                    if (fadeChanged || bitChanged || previous.speed != next.speed) {
                        failedFadeNextId = null
                        cancelFade()
                        if (!(bitChanged && (hadNativeOutput || usb.hasNativeOutput))) {
                            prepareFade()
                        }
                    }
                    if (bitChanged) {
                        app.playback.publishLevels(List(24) { 0f })
                        if (hadNativeOutput || usb.hasNativeOutput) restartAudioOutput()
                        else publish()
                    }
                    if (previous.coverShape != next.coverShape) {
                        dev.lad.widget.RiffWidget.refresh(this@PlaybackService)
                    }
                    if (next.statistics && listen == null && player.isPlaying) beginListen()
                }
            }
            launch {
                combine(
                        app.music.dao.tracks(),
                        app.settings.settings.distinctUntilChanged { old, next ->
                            old.minimumSeconds == next.minimumSeconds &&
                                old.includedFolders == next.includedFolders &&
                                old.excludedFolders == next.excludedFolders
                        },
                    ) { rows, rules ->
                        rows.filter { eligible(it, rules) }
                    }
                    .distinctUntilChanged()
                    .collect { rows ->
                        alignQueueWithPlayer()
                        val allowed = rows.associateBy { it.id }
                        val old = queue.state
                        val kept = old.entries.withIndex().filter { it.value.trackId in allowed }
                        val removed =
                            old.entries.any { it.trackId !in allowed } ||
                                old.source.any { it !in allowed }
                        val currentRemoved = old.current?.trackId?.let { it !in allowed } == true
                        if (currentRemoved) {
                            cancelFade()
                            flushListen()
                            listen = null
                        }
                        tracks = allowed
                        if (removed) {
                            val currentKept = kept.indexOfFirst { it.index == old.index }
                            val next = kept.indexOfFirst { it.index > old.index }
                            queue.restore(
                                old.copy(
                                    source = old.source.filter { it in allowed },
                                    entries = kept.map { it.value },
                                    index =
                                        if (kept.isEmpty()) 0
                                        else if (currentKept >= 0) currentKept
                                        else if (next >= 0) next else kept.lastIndex,
                                    playbackMs = if (currentKept >= 0) player.currentPosition else 0,
                                )
                            )
                            if (kept.isEmpty()) {
                                cancelFade()
                                player.stop()
                                player.clearMediaItems()
                            } else if (currentRemoved || currentKept < 0) {
                                cancelFade()
                                rebuild(player.playWhenReady, queue.state.playbackMs)
                            } else {
                                failedFadeNextId = null
                                if (spare != null) cancelFade()
                                reorderQueue()
                            }
                            if (currentRemoved && kept.isNotEmpty()) beginListen()
                            save()
                        }
                        publish()
                    }
            }
            launch {
                combine(
                        app.playback.uiVisible,
                        app.playback.meterVisible,
                        app.playback.lyricsVisible,
                        app.playback.systemSaving,
                    ) { _, _, _, _ ->
                        Unit
                    }
                    .collect {
                        applyAudioPolicy()
                        wakeups.trySend(Unit)
                    }
            }
            launch { app.playback.lyricsDeadline.collect { wakeups.trySend(Unit) } }
            var checkpoint = SystemClock.elapsedRealtime()
            var publication = checkpoint
            while (isActive) {
                val nowBefore = SystemClock.elapsedRealtime()
                val fade =
                    if (spare != null)
                        Crossfade.effectiveDurationMs(
                            effectiveFade,
                            player.duration,
                            spare?.player?.duration ?: 0L,
                            effectiveSpeed,
                        )
                    else
                        PlaybackPowerPolicy.fadeWindow(
                            effectiveFade,
                            player.duration,
                            effectiveSpeed,
                        )
                val remaining =
                    if (player.duration > 0) player.duration - player.currentPosition
                    else Long.MAX_VALUE
                val preparation =
                    if (
                        fade > 0 &&
                            !fadeActive &&
                            queue.state.repeat != RepeatMode.ONE &&
                            (queue.state.index + 1 < queue.state.entries.size ||
                                queue.state.repeat == RepeatMode.QUEUE) &&
                            remaining != Long.MAX_VALUE
                    )
                        (remaining / effectiveSpeed.coerceAtLeast(0.25f) -
                                fade -
                                if (spare == null) 4500 else 0)
                            .toLong()
                    else null
                val nextLyric = app.playback.lyricsDeadline.value
                val lyricsDelay =
                    if (nextLyric == Long.MAX_VALUE) 1000L
                    else
                        ((nextLyric - player.currentPosition) / effectiveSpeed.coerceAtLeast(0.25f))
                            .toLong()
                            .coerceIn(50, 1000)
                val baseInterval =
                    PlaybackPowerPolicy.waitMs(
                        player.isPlaying,
                        app.playback.uiVisible.value,
                        app.playback.lyricsVisible.value,
                        saving(),
                        fadeActive,
                        nowBefore - checkpoint,
                        if (sleepUntil > 0) sleepUntil - nowBefore else null,
                        preparation,
                        lyricsDelay,
                    )
                val spareReady = spare?.player?.playbackState == Player.STATE_READY
                val interval =
                    if (
                        player.isPlaying &&
                            spare != null &&
                            !fadeActive &&
                            fade > 0L &&
                            preparation != null &&
                            preparation < 250L
                    )
                        minOf(baseInterval, if (spareReady) preparation.coerceAtLeast(25L) else 200L)
                    else baseInterval
                val timedOut =
                    if (interval == Long.MAX_VALUE) {
                        wakeups.receive()
                        false
                    } else
                        withTimeoutOrNull(interval) {
                            wakeups.receive()
                            true
                        } == null
                serviceTicks++
                if (timedOut) timerTicks++
                tick()
                prepareFade()
                updateFade()
                val now = SystemClock.elapsedRealtime()
                if (sleepUntil > 0 && now >= sleepUntil) {
                    player.pause()
                    sleepUntil = 0
                    publish()
                }
                if (player.isPlaying && now - checkpoint >= 30_000) {
                    flushListen()
                    save()
                    failures = 0
                    error = null
                    checkpoint = now
                }
                if (
                    player.isPlaying &&
                        app.playback.uiVisible.value &&
                        now - publication >=
                            if (
                                app.playback.lyricsVisible.value &&
                                    !saving() &&
                                    player.currentPosition >= app.playback.lyricsDeadline.value
                            )
                                50
                            else 1000
                ) {
                    publish()
                    publication = now
                }
            }
        }
    }

    private fun createSlot(focus: Boolean): Slot {
        val processor = GainAudioProcessor()
        lateinit var slot: Slot
        lateinit var directSink: BitPerfectAudioSink
        val renderers =
            object : androidx.media3.exoplayer.DefaultRenderersFactory(this) {
                init {
                    setEnableDecoderFallback(true)
                }

                override fun buildAudioSink(
                    context: android.content.Context,
                    enableFloatOutput: Boolean,
                    enableAudioTrackPlaybackParams: Boolean,
                ): androidx.media3.exoplayer.audio.AudioSink {
                    val normal =
                        androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
                            .setEnableFloatOutput(false)
                            .setAudioTrackProvider { config, attributes, sessionId, sinkContext ->
                                val audioTrack =
                                    androidx.media3.exoplayer.audio.DefaultAudioSink
                                        .AudioTrackProvider
                                        .DEFAULT
                                        .getAudioTrack(config, attributes, sessionId, sinkContext)
                                attachAudioTrack(slot, audioTrack)
                                audioTrack
                            }
                            .setAudioProcessors(arrayOf(processor))
                            .build()
                    directSink =
                        BitPerfectAudioSink(
                            normal,
                            usb,
                            { settings.bitPerfect },
                            { track -> attachAudioTrack(slot, track) },
                            {
                                scope.launch {
                                    if (::active.isInitialized && slot === active) player.pause()
                                }
                            },
                            { track -> detachAudioTrack(slot, track) },
                        )
                    return directSink
                }

                override fun buildAudioRenderers(
                    context: android.content.Context,
                    extensionRendererMode: Int,
                    mediaCodecSelector: androidx.media3.exoplayer.mediacodec.MediaCodecSelector,
                    enableDecoderFallback: Boolean,
                    audioSink: androidx.media3.exoplayer.audio.AudioSink,
                    eventHandler: android.os.Handler,
                    eventListener: androidx.media3.exoplayer.audio.AudioRendererEventListener,
                    out: java.util.ArrayList<androidx.media3.exoplayer.Renderer>,
                ) {
                    out.add(
                        object :
                            androidx.media3.exoplayer.audio.MediaCodecAudioRenderer(
                                context,
                                codecAdapterFactory,
                                mediaCodecSelector,
                                enableDecoderFallback,
                                eventHandler,
                                eventListener,
                                audioSink,
                                if (
                                    android.os.Build.VERSION.SDK_INT >= 35 &&
                                        !settings.bitPerfect &&
                                        !offloadBlocked
                                )
                                    attempt {
                                            androidx.media3.exoplayer.mediacodec
                                                .LoudnessCodecController()
                                        }
                                        .getOrNull()
                                else null,
                            ) {
                            override fun onInputFormatChanged(
                                holder: androidx.media3.exoplayer.FormatHolder
                            ): androidx.media3.exoplayer.DecoderReuseEvaluation? {
                                holder.format?.let { directSink.setSource(it) }
                                return super.onInputFormatChanged(holder)
                            }
                        }
                    )
                }
            }
        val p =
            ExoPlayer.Builder(this, renderers)
                .setAudioAttributes(audioAttributes, focus)
                .setHandleAudioBecomingNoisy(settings.pauseOnDisconnect)
                .build()

        p.trackSelectionParameters =
            p.trackSelectionParameters
                .buildUpon()
                .setAudioOffloadPreferences(
                    TrackSelectionParameters.AudioOffloadPreferences.Builder()
                        .setAudioOffloadMode(
                            TrackSelectionParameters.AudioOffloadPreferences
                                .AUDIO_OFFLOAD_MODE_DISABLED
                        )
                        .build()
                )
                .build()
        p.setWakeMode(C.WAKE_MODE_LOCAL)
        slot = Slot(p, processor)
        processor.onLevels = { levels ->
            if (::active.isInitialized && slot === active) app.playback.publishLevels(levels)
        }
        processor.dsp.profile =
            liveProfiles[deviceKey] ?: SoundProfiles.read(settings.audioProfiles, deviceKey)
        p.addListener(
            object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) {
                    if (!::active.isInitialized || slot !== active || syncing) return
                    if (
                        events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) ||
                            events.contains(Player.EVENT_TIMELINE_CHANGED) ||
                            events.contains(Player.EVENT_POSITION_DISCONTINUITY)
                    ) {
                        alignQueueWithPlayer()
                        publish()
                    }
                }

                override fun onMetadata(metadata: Metadata) {
                    updateGainTags(slot, metadata)
                }

                override fun onTracksChanged(tracks: Tracks) {
                    tracks.groups.forEach { g ->
                        for (i in 0 until g.length) g.getTrackFormat(i).metadata?.let {
                            updateGainTags(slot, it)
                        }
                    }
                }

                override fun onMediaItemTransition(item: MediaItem?, reason: Int) {

                    if (!::active.isInitialized || slot !== active || syncing) return
                    if (
                        reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO &&
                            fadeActive &&
                            spare?.player?.currentMediaItem?.mediaId == item?.mediaId
                    ) {
                        commitFade()
                        return
                    }
                    cancelFade()
                    failedFadeNextId = null
                    flushListen()
                    recoveredTrackId = null
                    slot.gainTag = null
                    slot.peakTag = null
                    slot.gain.gain = 1f
                    if (p.currentMediaItemIndex in queue.state.entries.indices)
                        queue.setIndex(p.currentMediaItemIndex)
                    beginListen()
                    extendQueue()
                    prepareFade()
                    save()
                    publish()
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (!::active.isInitialized || slot !== active || syncing) return
                    tick()
                    wasPlaying = isPlaying
                    if (isPlaying) {
                        if (pausedAt > 0 && SystemClock.elapsedRealtime() - pausedAt >= 300000) {
                            flushRun()
                            runId = UUID.randomUUID().toString()
                            runTotal = 0
                            runStarted = System.currentTimeMillis()
                        }
                        if (runTotal == 0L) runStarted = System.currentTimeMillis()
                        pausedAt = 0
                    } else if (!p.playWhenReady) pausedAt = SystemClock.elapsedRealtime()
                    if (isPlaying && listen == null) beginListen()
                    if (fadeActive) {
                        if (isPlaying) {
                            fadeAnchorElapsedMs =
                                SystemClock.elapsedRealtime() - fadePausedElapsedMs
                            spare?.player?.playWhenReady = true
                            startFadeLoop()
                        } else {
                            fadeJob?.cancel()
                            fadeJob = null
                            fadePausedElapsedMs =
                                (SystemClock.elapsedRealtime() - fadeAnchorElapsedMs)
                                    .coerceAtLeast(0L)
                            spare?.player?.playWhenReady = false
                        }
                    }
                    if (!isPlaying) {
                        if (!fadeActive) cancelFade()
                        app.playback.publishLevels(List(24) { 0f })
                        flushListen()
                        save()
                    }
                    publish()
                }

                override fun onPositionDiscontinuity(
                    oldPosition: Player.PositionInfo,
                    newPosition: Player.PositionInfo,
                    reason: Int,
                ) {
                    if (!::active.isInitialized || slot !== active || syncing) return
                    if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                        tick()
                        cancelFade()
                        prepareFade()
                    }
                    alignQueueWithPlayer()
                    save()
                    publish()
                }

                override fun onPlayerError(e: PlaybackException) {
                    if (!::active.isInitialized) return
                    if (slot === spare) {
                        failedFadeNextId =
                            queue.state.entries.getOrNull(queue.state.index + 1)?.trackId
                        cancelFade()
                        return
                    }
                    if (slot !== active) return
                    cancelFade()
                    val currentId = queue.state.current?.trackId
                    val recoverable = isRecoverableAudioError(e.errorCode)
                    if (recoverable && currentId != null && recoveredTrackId != currentId) {
                        recoveredTrackId = currentId
                        if (
                            e.errorCode ==
                                PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_INIT_FAILED ||
                                e.errorCode ==
                                    PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_WRITE_FAILED
                        ) {
                            offloadBlocked = true
                        }
                        error = null
                        val resumePos =
                            player.currentPosition.coerceAtLeast(queue.state.playbackMs)
                        val shouldPlay = player.playWhenReady
                        android.util.Log.w(
                            "RiffPlayback",
                            "Recovering from ${e.errorCodeName} on track $currentId at ${resumePos}ms",
                            e,
                        )
                        restartAudioOutput(resumePos, shouldPlay)
                        return
                    }
                    recoveredTrackId = null
                    error = friendlyPlaybackError(e)
                    publish()
                    failures++
                    if (failures < minOf(queue.state.source.size, 10) && p.hasNextMediaItem()) {
                        p.seekToNextMediaItem()
                        p.prepare()
                    } else p.pause()
                }

                override fun onPlaybackStateChanged(state: Int) {
                    if (::active.isInitialized && slot === active) {
                        if (state == Player.STATE_READY && error == null) {
                            failures = 0
                            recoveredTrackId = null
                        }
                        publish()
                    }
                }
            }
        )
        return slot
    }

    private suspend fun handle(args: Bundle) {
        val action = args.getString("action")
        if (action == "clearError") {
            error = null
            publish()
            return
        }
        if (action !in listOf("sleep", "clearStats", "sound", "toggle", "enqueueNext")) cancelFade()
        alignQueueWithPlayer()
        fun recordJournal(label: String) {
            queue.savePosition(player.currentPosition)
            journal.record(label, queue.state)
        }
        when (action) {
            "next" -> {
                extendQueue()
                if (player.hasNextMediaItem()) player.seekToNextMediaItem()
            }
            "previous" -> {
                if (player.currentPosition > 3000) player.seekTo(0)
                else if (player.hasPreviousMediaItem()) player.seekToPreviousMediaItem()
            }
            "toggle" -> {
                if (player.playbackState == Player.STATE_ENDED) {
                    flushListen()
                    withSyncing { player.seekTo(0) }
                    beginListen()
                    player.play()
                } else if (player.playWhenReady) {
                    player.pause()
                } else {
                    if (player.playbackState == Player.STATE_IDLE) player.prepare()
                    player.play()
                }
            }
            "favorite" ->
                queue.state.current?.trackId?.let { id ->
                    tracks[id]?.let { app.music.toggleFavorite(it) }
                }
            "jump" -> {
                val index = args.getInt("index", -1)
                val id = args.getLong("id", -1)
                if (queue.state.entries.getOrNull(index)?.trackId == id) {
                    player.seekTo(index, 0)
                    player.play()
                }
            }
            "restoreQueue" -> {
                val revision = args.getLong("revision")
                val saved =
                    journal.revisions.firstOrNull { it.id == revision }?.snapshot
                        ?: error(strings[R.string.the_queue_history_has_changed])
                tracks =
                    app.music.dao
                        .availableTracks()
                        .filter { eligible(it, settings) }
                        .associateBy { it.id }
                val kept =
                    saved.entries.mapIndexedNotNull { index, entry ->
                        if (entry.trackId in tracks) index to entry else null
                    }
                require(kept.isNotEmpty()) {
                    strings[R.string.tracks_in_this_queue_are_unavailable]
                }
                val index =
                    kept
                        .indexOfFirst { it.first >= saved.index }
                        .let { if (it < 0) kept.lastIndex else it }
                val play = player.playWhenReady
                flushListen()
                journal.restore(revision)
                queue.restore(
                    saved.copy(
                        source = saved.source.filter { it in tracks },
                        entries = kept.map { it.second },
                        index = index,
                        playbackMs = if (kept[index].first == saved.index) saved.playbackMs else 0,
                    )
                )
                rebuild(play, queue.state.playbackMs)
                beginListen()
            }
            "sound" -> {
                val device = args.getString("device") ?: deviceKey
                val bands = args.getFloatArray("bands")
                fun Float.safe(min: Float, max: Float, fallback: Float = 0f) =
                    if (isFinite()) coerceIn(min, max) else fallback
                val profile =
                    SoundProfile(
                        args.getBoolean("enabled"),
                        List(5) { (bands?.getOrNull(it) ?: 0f).safe(-12f, 12f) },
                        args.getFloat("balance").safe(-1f, 1f),
                        args.getFloat("volume", 1f).safe(0f, 1f, 1f),
                    )
                liveProfiles[device] = profile
                if (device == deviceKey) {
                    active.gain.dsp.profile = profile
                    spare?.gain?.dsp?.profile = profile
                }
                app.soundWrites.trySend(device to profile)
                applyAudioPolicy()
            }
            "start" -> {
                tracks =
                    app.music.dao
                        .availableTracks()
                        .filter { eligible(it, settings) }
                        .associateBy { it.id }
                val ids =
                    (args.getLongArray("ids")?.toList() ?: emptyList()).filter { it in tracks }
                val selected = args.getLong("selected")
                require(selected in ids) { strings[R.string.this_track_is_no_longer_available] }
                recordJournal(strings[R.string.new_queue])
                flushListen()
                queue.start(
                    ids,
                    selected,
                    args.getBoolean("shuffle"),
                    args.getString("context") ?: strings[R.string.all_tracks],
                )
                error = null
                failures = 0
                rebuild(true)
                beginListen()
            }
            "restart" -> {
                flushListen()
                withSyncing { player.seekTo(0) }
                beginListen()
                player.play()
            }
            "insert" -> {
                val id = args.getLong("id")
                app.music.dao
                    .track(id)
                    ?.takeIf { it.available && eligible(it, settings) }
                    ?.let { tracks = tracks + (id to it) }
                    ?: error(strings[R.string.track_unavailable])
                recordJournal(strings[R.string.manual_selection])
                val existing =
                    if (!queue.state.shuffle && id in queue.state.source)
                        queue.state.entries.indexOfFirst {
                            it.trackId == id && it.cycle == queue.state.current?.cycle && !it.manual
                        }
                    else -1
                error = null
                failures = 0
                if (existing >= 0) {
                    val sameIndex = existing == player.currentMediaItemIndex
                    if (sameIndex) flushListen()
                    player.seekTo(existing, 0)
                    if (sameIndex) beginListen()
                    player.play()
                } else {
                    flushListen()
                    queue.insertNow(id)
                    rebuild(true)
                    player.play()
                    beginListen()
                }
            }
            "enqueueNext" -> {
                val id = args.getLong("id")
                app.music.dao
                    .track(id)
                    ?.takeIf { it.available && eligible(it, settings) }
                    ?.let { tracks = tracks + (id to it) }
                    ?: error(strings[R.string.track_unavailable])
                recordJournal(strings[R.string.play_next])
                val wasEmpty = queue.state.current == null
                queue.enqueueNext(id)
                if (wasEmpty) {
                    error = null
                    failures = 0
                    rebuild(true)
                    beginListen()
                } else {
                    cancelFade()
                    reorderQueue()
                }
            }
            "shuffle" -> {
                recordJournal(strings[R.string.shuffle])
                queue.toggleShuffle(args.getBoolean("enabled"))
                reorderQueue()
            }
            "repeat" -> {
                recordJournal(strings[R.string.repeat_mode])
                val next =
                    RepeatMode.entries[(queue.state.repeat.ordinal + 1) % RepeatMode.entries.size]
                queue.setRepeat(next)
                if (next != RepeatMode.QUEUE) {
                    val s = queue.state
                    val last = s.entries.indexOfLast { it.cycle == s.current?.cycle }
                    if (last >= 0 && last < s.entries.lastIndex) {
                        queue.restore(s.copy(entries = s.entries.take(last + 1)))
                        player.removeMediaItems(last + 1, player.mediaItemCount)
                    }
                }
                player.repeatMode =
                    if (next == RepeatMode.ONE) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            }
            "clearStats" -> {
                runId = UUID.randomUUID().toString()
                runTotal = 0
                runStarted = System.currentTimeMillis()
                listen = null
                fadeListen = null
                app.listenWrites.trySend(null)
                beginListen()
            }
            "sleep" ->
                sleepUntil =
                    if (args.getInt("minutes") > 0)
                        SystemClock.elapsedRealtime() + args.getInt("minutes") * 60_000L
                    else 0
            "remove" -> {
                val index = args.getInt("index")
                require(index > queue.state.index && index in queue.state.entries.indices)
                recordJournal(strings[R.string.remove_track])
                queue.removeUpcoming(index)
                player.removeMediaItem(index)
            }
            "move" -> {
                val from = args.getInt("from")
                val to = args.getInt("to")
                require(
                    from > queue.state.index &&
                        to > queue.state.index &&
                        from in queue.state.entries.indices &&
                        to in queue.state.entries.indices &&
                        queue.state.entries[from].cycle == queue.state.entries[to].cycle
                )
                recordJournal(strings[R.string.reorder_tracks])
                queue.moveUpcoming(from, to)
                player.moveMediaItem(from, to)
            }
        }
        extendQueue()
        prepareFade()
        save()
        publish()
    }

    private fun updateGainTags(slot: Slot, metadata: Metadata) {
        for (i in 0 until metadata.length()) {
            val pair =
                when (val entry = metadata[i]) {
                    is androidx.media3.extractor.metadata.vorbis.VorbisComment ->
                        entry.key to entry.value
                    is androidx.media3.extractor.metadata.id3.TextInformationFrame ->
                        (entry.description ?: entry.id) to (entry.values.firstOrNull() ?: "")
                    else -> null
                } ?: continue
            when (pair.first.uppercase()) {
                "REPLAYGAIN_TRACK_GAIN" -> slot.gainTag = pair.second
                "REPLAYGAIN_TRACK_PEAK" -> slot.peakTag = pair.second
            }
        }
        updateGain(slot)
    }

    private fun updateRoute() {
        val hadNativeOutput = usb.hasNativeOutput
        val usbChanged = usb.refreshDevices()
        val outputs = audioManager.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)
        val routed =
            if (::active.isInitialized) attempt { active.audioTrack?.routedDevice }.getOrNull()
            else null
        val preferred =
            routed
                ?: outputs.firstOrNull {
                    it.type in
                        listOf(
                            android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                            if (android.os.Build.VERSION.SDK_INT >= 31)
                                android.media.AudioDeviceInfo.TYPE_BLE_HEADSET
                            else -1,
                        )
                }
                ?: outputs.firstOrNull {
                    it.type in
                        listOf(
                            android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                            android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET,
                            android.media.AudioDeviceInfo.TYPE_USB_HEADSET,
                            android.media.AudioDeviceInfo.TYPE_USB_DEVICE,
                        )
                }
        val external =
            preferred?.takeUnless {
                it.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER ||
                    it.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
            }
        deviceKey =
            external?.let {
                val legacy = "${it.type}:${it.productName}"
                val address =
                    if (android.os.Build.VERSION.SDK_INT >= 28)
                        attempt { it.address }.getOrNull().orEmpty()
                    else ""
                if (address.isBlank()) legacy else "$legacy@$address"
            } ?: "speaker"
        deviceName = external?.productName?.toString() ?: strings[R.string.phone_speaker]
        if (::active.isInitialized)
            active.gain.dsp.profile =
                liveProfiles[deviceKey] ?: SoundProfiles.read(settings.audioProfiles, deviceKey)
        spare?.gain?.dsp?.profile =
            liveProfiles[deviceKey] ?: SoundProfiles.read(settings.audioProfiles, deviceKey)
        if (::active.isInitialized) {
            applyAudioPolicy()
            if (ready.isCompleted) publish()
            if (usbChanged && settings.bitPerfect && ready.isCompleted) {
                if (
                    settings.pauseOnDisconnect && usb.state().status == BitPerfectStatus.CONNECT_USB
                )
                    player.pause()
                if (hadNativeOutput || usb.hasNativeOutput) restartAudioOutput()
            }
        } else wakeups.trySend(Unit)
    }

    private fun eligible(track: Track, rules: Settings) =
        track.durationMs >= rules.minimumSeconds * 1000L &&
            FolderRules.accepts(
                FolderRules.folder(track.path),
                rules.includedFolders,
                rules.excludedFolders,
            )

    private fun saving() = app.playback.systemSaving.value

    private fun applyAudioPolicy() {
        if (!::active.isInitialized) return
        active.gain.bypassed = settings.bitPerfect
        spare?.gain?.bypassed = settings.bitPerfect
        val activeProfile =
            if (settings.bitPerfect) SoundProfile()
            else liveProfiles[deviceKey] ?: SoundProfiles.read(settings.audioProfiles, deviceKey)
        active.gain.dsp.profile = activeProfile
        spare?.gain?.dsp?.profile = activeProfile
        updateGain(active)
        spare?.let { updateGain(it) }
        val meter =
            app.playback.uiVisible.value &&
                app.playback.meterVisible.value &&
                settings.visualizer &&
                !saving() &&
                !settings.bitPerfect
        active.gain.meterEnabled = meter
        spare?.gain?.meterEnabled = false
        val offload =
            !settings.bitPerfect &&
                !offloadBlocked &&
                PlaybackPowerPolicy.offload(
                    active.gain.dsp.profile,
                    settings.replayGain,
                    effectiveFade,
                    effectiveSpeed,
                    settings.visualizer,
                )
        val preferences =
            TrackSelectionParameters.AudioOffloadPreferences.Builder()
                .setAudioOffloadMode(
                    if (offload)
                        TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED
                    else
                        TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED
                )
                .setIsGaplessSupportRequired(false)
                .build()
        val next =
            player.trackSelectionParameters
                .buildUpon()
                .setAudioOffloadPreferences(preferences)
                .build()
        if (player.trackSelectionParameters != next) player.trackSelectionParameters = next
    }

    private fun updateGain(slot: Slot) {
        slot.gain.gain =
            if (settings.replayGain && !settings.bitPerfect)
                ReplayGain.factor(slot.gainTag, slot.peakTag)
            else 1f
    }

    private fun media(t: Track) =
        MediaItem.Builder()
            .setMediaId(t.id.toString())
            .setUri(t.uri)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(t.title)
                    .setArtist(t.artist)
                    .setAlbumTitle(t.album)
                    .setArtworkUri(t.customArtwork?.toUri())
                    .build()
            )
            .build()

    private inline fun withSyncing(block: () -> Unit) {
        syncing = true
        try {
            block()
        } finally {
            syncing = false
        }
    }

    private fun mediaItemsFor(entries: List<QueueEntry>): List<MediaItem> =
        entries.mapNotNull { tracks[it.trackId]?.let(::media) }

    private fun rebuild(play: Boolean, position: Long = 0) {
        withSyncing {
            if (player.currentMediaItem?.mediaId != queue.state.current?.trackId?.toString()) {
                active.gainTag = null
                active.peakTag = null
                active.gain.gain = 1f
            }
            val items = mediaItemsFor(queue.state.entries)
            if (items.isEmpty()) {
                player.stop()
                player.clearMediaItems()
                return
            }
            val safeIndex = queue.state.index.coerceIn(0, items.lastIndex)
            player.setMediaItems(items, safeIndex, position)
            player.repeatMode =
                if (queue.state.repeat == RepeatMode.ONE) Player.REPEAT_MODE_ONE
                else Player.REPEAT_MODE_OFF
            player.shuffleModeEnabled = false
            player.setPlaybackSpeed(effectiveSpeed)
            player.prepare()
            player.playWhenReady = play
        }
        extendQueue()
    }

    private fun reorderQueue() {
        val current = queue.state.current ?: return
        if (player.currentMediaItem?.mediaId != current.trackId.toString()) {
            rebuild(player.playWhenReady, player.currentPosition)
            return
        }
        withSyncing {
            val index = player.currentMediaItemIndex
            player.removeMediaItems(index + 1, player.mediaItemCount)
            player.removeMediaItems(0, index)
            player.addMediaItems(0, mediaItemsFor(queue.state.entries.take(queue.state.index)))
            player.addMediaItems(mediaItemsFor(queue.state.entries.drop(queue.state.index + 1)))
        }
        extendQueue()
    }

    private fun isRecoverableAudioError(code: Int): Boolean =
        code in
            setOf(
                PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
                PlaybackException.ERROR_CODE_DECODING_FAILED,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED,
                PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
                PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
                PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_WRITE_FAILED,
                PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_INIT_FAILED,
            )

    private fun friendlyPlaybackError(e: PlaybackException): String =
        when (e.errorCode) {
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
            PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
            PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED -> strings[R.string.playback_error_file]
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED,
            PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
            PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
            PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_WRITE_FAILED,
            PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_INIT_FAILED ->
                strings[R.string.playback_error_audio]
            else -> strings.format(R.string.could_not_open_the_track, e.errorCodeName)
        }

    private fun restartAudioOutput(
        resumePosition: Long = player.currentPosition,
        shouldPlay: Boolean = player.playWhenReady,
    ) {
        if (queue.state.current?.trackId !in tracks) return
        val position = resumePosition.coerceAtLeast(0L)
        cancelFade()
        tick()
        val old = active
        active = createSlot(true)
        session.setPlayer(player)
        releaseSlot(old)
        applyAudioPolicy()
        rebuild(shouldPlay, position)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (
            !::active.isInitialized ||
                player.playbackState == Player.STATE_ENDED ||
                (!player.playWhenReady && !player.isPlaying)
        ) {
            save()
            stopSelf()
        }
    }

    private fun attachAudioTrack(slot: Slot, audioTrack: android.media.AudioTrack) {
        if (slot.released || destroying) return
        val listener =
            android.media.AudioRouting.OnRoutingChangedListener {
                if (::active.isInitialized && slot === active && !slot.released && !destroying)
                    updateRoute()
            }
        attempt { audioTrack.addOnRoutingChangedListener(listener, android.os.Handler(mainLooper)) }
        scope.launch {
            if (slot.released || destroying) {
                attempt { audioTrack.removeOnRoutingChangedListener(listener) }
                return@launch
            }
            slot.audioTrack?.let { old ->
                slot.routingListener?.let { attempt { old.removeOnRoutingChangedListener(it) } }
            }
            slot.audioTrack = audioTrack
            slot.routingListener = listener
            if (::active.isInitialized && slot === active) updateRoute()
        }
    }

    private fun detachAudioTrack(slot: Slot, audioTrack: android.media.AudioTrack) {
        scope.launch {
            if (slot.audioTrack === audioTrack) {
                slot.routingListener?.let {
                    attempt { audioTrack.removeOnRoutingChangedListener(it) }
                }
                slot.routingListener = null
                slot.audioTrack = null
            }
        }
    }

    private fun extendQueue() {
        val playedManual = queue.removePlayedManualEntries()
        if (playedManual.isNotEmpty()) {
            withSyncing {
                playedManual.asReversed().forEach { index ->
                    if (index in 0 until player.mediaItemCount) player.removeMediaItem(index)
                }
            }
        }
        val appended = queue.appendCycleIfNeeded()
        if (appended.isNotEmpty()) player.addMediaItems(mediaItemsFor(appended))
        val remove = queue.trimHistory()
        if (remove > 0) {
            withSyncing {
                val safeRemove = remove.coerceAtMost(player.mediaItemCount)
                if (safeRemove > 0) player.removeMediaItems(0, safeRemove)
            }
        }
    }

    private fun prepareFade() {
        if (effectiveFade <= 0 || queue.state.repeat == RepeatMode.ONE) return
        if (queue.state.index + 1 >= queue.state.entries.size) extendQueue()
        if (queue.state.index + 1 >= queue.state.entries.size) return
        if (spare != null || !player.isPlaying || player.duration <= 0L) return
        val fade = PlaybackPowerPolicy.fadeWindow(effectiveFade, player.duration, effectiveSpeed)
        if (fade < 600L) return
        val remaining = (player.duration - player.currentPosition).coerceAtLeast(0L)
        val safeSpeed = effectiveSpeed.coerceAtLeast(0.25f)
        if (remaining / safeSpeed > fade + 4500L) return

        val items = mediaItemsFor(queue.state.entries)
        val nextIndex = queue.state.index + 1
        if (nextIndex !in items.indices) return
        val nextTrackId = queue.state.entries.getOrNull(nextIndex)?.trackId
        if (nextTrackId != null && nextTrackId == failedFadeNextId) return
        incomingPrepared = true
        val activeProfile =
            if (settings.bitPerfect) SoundProfile()
            else liveProfiles[deviceKey] ?: SoundProfiles.read(settings.audioProfiles, deviceKey)
        spare =
            createSlot(false).also { slot ->
                slot.player.volume = 0f
                slot.player.repeatMode = Player.REPEAT_MODE_OFF
                slot.player.setPlaybackSpeed(effectiveSpeed)
                slot.gain.bypassed = settings.bitPerfect
                slot.gain.dsp.profile = activeProfile
                updateGain(slot)
                slot.player.setMediaItems(items, nextIndex, 0)
                slot.player.prepare()
            }
    }

    private fun startFadeLoop() {
        fadeJob?.cancel()
        fadeJob =
            scope.launch {
                while (isActive && fadeActive && ::active.isInitialized && player.isPlaying) {
                    stepFade()
                    delay(16L)
                }
            }
    }

    private fun updateFade() {
        if (effectiveFade <= 0 || !player.isPlaying || player.duration <= 0L) return
        val next = spare ?: return
        val fadeMs =
            Crossfade.effectiveDurationMs(
                effectiveFade,
                player.duration,
                next.player.duration,
                effectiveSpeed,
            )
        if (fadeMs <= 0L) {
            cancelFade()
            return
        }
        if (!fadeActive) {
            val remaining = (player.duration - player.currentPosition).coerceAtLeast(0L)
            val rawFraction = Crossfade.fraction(remaining, effectiveSpeed, fadeMs)
            if (rawFraction <= 0f || next.player.playbackState != Player.STATE_READY) return
            val safeSpeed = effectiveSpeed.coerceAtLeast(0.25f)
            val remainingRealMs = (remaining / safeSpeed).toLong()
            if (remainingRealMs < 350L) {
                cancelFade()
                return
            }
            fadeActive = true
            fadeAnchorElapsedMs = SystemClock.elapsedRealtime()
            fadeTotalMs = remainingRealMs.coerceAtMost(fadeMs)
            fadePausedElapsedMs = 0L
            fadeFraction = 0f
            fadeListen = newListen(queue.state.entries.getOrNull(queue.state.index + 1)?.trackId)
            next.player.volume = 0f
            updateGain(next)
            next.player.play()
            startFadeLoop()
            return
        }
        stepFade()
    }

    private fun stepFade() {
        val next = spare ?: return
        if (!fadeActive || !player.isPlaying || player.duration <= 0L) return
        val expectedNextId = queue.state.entries.getOrNull(queue.state.index + 1)?.trackId?.toString()
        if (
            expectedNextId == null ||
                next.player.currentMediaItem?.mediaId != expectedNextId ||
                next.player.playbackState == Player.STATE_IDLE ||
                next.player.playerError != null
        ) {
            cancelFade()
            return
        }
        val elapsedReal = (SystemClock.elapsedRealtime() - fadeAnchorElapsedMs).coerceAtLeast(0L)
        val remainingMediaMs = (player.duration - player.currentPosition).coerceAtLeast(0L)
        val safeSpeed = effectiveSpeed.coerceAtLeast(0.25f)
        val remainingRealMs = (remainingMediaMs / safeSpeed).toLong()
        val timeFraction =
            if (fadeTotalMs > 0L) (elapsedReal.toFloat() / fadeTotalMs).coerceIn(0f, 1f) else 1f
        val fraction = if (remainingRealMs <= 80L) 1f else timeFraction
        fadeFraction = fraction
        val (outGain, inGain) = Crossfade.gains(fraction)
        player.volume = outGain
        next.player.volume = inGain
        if (fraction >= 0.995f || remainingRealMs <= 80L) {
            commitFade()
        }
    }

    private fun commitFade() {
        val next = spare ?: return
        fadeJob?.cancel()
        fadeJob = null
        tick()
        writeListen(listen)
        writeListen(fadeListen)
        val old = active
        active = next
        spare = null
        fadeActive = false
        failedFadeNextId = null
        incomingPrepared = false
        val nextTrackId = queue.state.entries.getOrNull(next.player.currentMediaItemIndex)?.trackId
        listen = fadeListen ?: newListen(nextTrackId)
        fadeListen = null
        fadeFraction = 0f
        fadeAnchorElapsedMs = 0L
        fadeTotalMs = 0L
        fadePausedElapsedMs = 0L

        withSyncing {
            // Silence and detach the outgoing slot BEFORE handing AudioFocus to the incoming slot
            // so the old slot never enters track B or triggers an AudioFocus ducking glitch.
            old.player.volume = 0f
            old.player.pause()
            old.player.setAudioAttributes(audioAttributes, false)
            player.volume = 1f
            player.repeatMode =
                if (queue.state.repeat == RepeatMode.ONE) Player.REPEAT_MODE_ONE
                else Player.REPEAT_MODE_OFF
            player.setAudioAttributes(audioAttributes, true)
            player.setHandleAudioBecomingNoisy(settings.pauseOnDisconnect)
            session.setPlayer(player)
            releaseSlot(old)
        }
        updateRoute()
        applyAudioPolicy()
        if (player.currentMediaItemIndex in queue.state.entries.indices)
            queue.setIndex(player.currentMediaItemIndex)
        previousTick = SystemClock.elapsedRealtime()
        wasPlaying = player.isPlaying
        if (!wasPlaying && !player.playWhenReady) {
            pausedAt = SystemClock.elapsedRealtime()
            app.playback.publishLevels(List(24) { 0f })
            flushListen()
        }
        extendQueue()
        prepareFade()
        save()
        publish()
    }

    private fun cancelFade() {
        fadeJob?.cancel()
        fadeJob = null
        if (spare == null && !fadeActive) return
        tick()
        writeListen(fadeListen)
        fadeActive = false
        fadeListen = null
        fadeFraction = 0f
        fadeAnchorElapsedMs = 0L
        fadeTotalMs = 0L
        fadePausedElapsedMs = 0L
        val old = spare
        spare = null
        incomingPrepared = false
        old?.let(::releaseSlot)
        if (::active.isInitialized) player.volume = 1f
    }

    private fun newListen(id: Long?): ListeningSession? =
        id?.let {
            ListeningSession(
                it,
                tracks[it]?.durationMs ?: 0,
                System.currentTimeMillis(),
                UUID.randomUUID().toString(),
            )
        }

    private fun beginListen() {
        listen = newListen(queue.state.current?.trackId)
        previousTick = SystemClock.elapsedRealtime()
        wasPlaying = player.isPlaying
    }

    private fun tick() {
        val now = SystemClock.elapsedRealtime()
        val elapsed = (now - previousTick).coerceAtLeast(0)
        if (wasPlaying && settings.statistics) runTotal += elapsed
        val (first, second) =
            Crossfade.split(
                elapsed,
                if (fadeActive && spare?.player?.isPlaying == true) fadeFraction else 0f,
            )
        listen?.accrue(first, wasPlaying && settings.statistics)
        fadeListen?.accrue(second, wasPlaying && settings.statistics)
        previousTick = now
        wasPlaying = player.isPlaying
    }

    private fun writeListen(s: ListeningSession?) {
        if (s == null || s.listenedMs <= 0 || !settings.statistics) return
        val t = tracks[s.trackId] ?: return
        s.segments.forEachIndexed { index, segment ->
            app.listenWrites.trySend(
                Listen(
                    "${s.sessionId}:${segment.bucket}",
                    t.id,
                    t.title,
                    t.artist,
                    t.album,
                    t.genre,
                    t.artwork,
                    segment.startedAt,
                    segment.listenedMs,
                    s.qualified && index == 0,
                )
            )
        }
    }

    private fun flushRun() {
        if (runTotal > 0 && settings.statistics)
            app.listenWrites.trySend(PlaybackRun(runId, runStarted, runTotal))
    }

    private fun flushListen() {
        tick()
        flushRun()
        writeListen(listen)
        writeListen(fadeListen)
    }

    private fun save() {
        queue.savePosition(player.currentPosition)
        app.queueSaves.trySend(queue.state to journal.revisions)
    }

    private fun alignQueueWithPlayer() {
        if (!::active.isInitialized || syncing) return
        val index = player.currentMediaItemIndex
        val id = player.currentMediaItem?.mediaId?.toLongOrNull() ?: return
        if (queue.state.entries.getOrNull(index)?.trackId == id && queue.state.index != index)
            queue.setIndex(index)
    }

    private fun publish() {
        if (!::active.isInitialized) return
        alignQueueWithPlayer()
        wakeups.trySend(Unit)
        app.playback.publish(
            PlaybackState(
                queue.state.current?.trackId?.let { tracks[it] },
                queue.state,
                player.isPlaying,
                player.currentPosition,
                player.duration.takeIf { it > 0 }
                    ?: queue.state.current?.trackId?.let { tracks[it]?.durationMs }
                    ?: 0,
                player.playbackState == Player.STATE_BUFFERING,
                error,
                sleepUntil,
                deviceKey,
                deviceName,
                journal.revisions,
                bitPerfect = usb.state(),
                speed = effectiveSpeed,
                soundProfile = liveProfiles[deviceKey],
                queueLoaded = ready.isCompleted,
            )
        )
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession = session

    private fun releaseSlot(slot: Slot) {
        slot.released = true
        slot.audioTrack?.let { track ->
            slot.routingListener?.let { attempt { track.removeOnRoutingChangedListener(it) } }
        }
        slot.routingListener = null
        slot.audioTrack = null
        slot.player.release()
    }

    override fun onDestroy() {
        destroying = true
        fadeJob?.cancel()
        fadeJob = null
        app.playback.publish(app.playback.state.value.copy(playing = false, loading = false))
        flushListen()
        save()
        audioManager.unregisterAudioDeviceCallback(deviceCallback)
        spare?.let(::releaseSlot)
        releaseSlot(active)
        usb.close()
        session.release()
        scope.cancel()
        super.onDestroy()
    }
}

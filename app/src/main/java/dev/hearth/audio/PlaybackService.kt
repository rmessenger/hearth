@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package dev.hearth.audio

import android.app.PendingIntent
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.*
import androidx.media3.common.util.Util
import androidx.media3.cast.CastPlayer
import androidx.media3.cast.RemoteCastPlayer
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.MediaStatus
import java.io.IOException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.session.*
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.sqrt

class PlaybackService : MediaLibraryService(), SensorEventListener {
    private lateinit var player: Player
    private lateinit var localPlayer: ExoPlayer
    private lateinit var castMedia: CastMedia
    private var castPlayer: CastPlayer? = null
    private var lastVolume = 1f
    private var transferFailed = false
    private val casting get() = castPlayer?.isCastSessionAvailable == true
    private lateinit var session: MediaLibrarySession
    private lateinit var repo: LibraryRepository
    private val handler = Handler(Looper.getMainLooper())
    private var sleepTimer: SleepTimer = SleepTimer.Off
    private val chapterCheck = Runnable { scheduleChapterStop() }
    private var lastShake = 0L
    private var pausedAt = 0L
    private var lastTick = 0L
    private var saveTicks = 0
    private var listenedDeltaMs = 0L
    private var equalizer: Equalizer? = null
    private var loudness: LoudnessEnhancer? = null
    private var currentBookId = ""
    private var playbackError: String? = null
    private val ticker = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            if (player.isPlaying && lastTick > 0 && currentBookId.isNotEmpty()) {
                val elapsed = (now - lastTick).coerceAtMost(2000)
                listenedDeltaMs += elapsed
            }
            lastTick = now
            val countdown = sleepTimer as? SleepTimer.Countdown
            if (countdown != null && countdown.remainingMs(now) == 0L) finishSleepTimer()
            applyTimerVolume(now)
            if (casting) {
                if (!castMedia.networkAvailable()) disconnectCast("Wi-Fi changed or disconnected. Reconnect to the same Wi-Fi as your Cast device and try again.")
                val status = CastContext.getSharedInstance(this@PlaybackService).sessionManager.currentCastSession?.remoteMediaClient?.mediaStatus
                if (status?.idleReason == MediaStatus.IDLE_REASON_ERROR) {
                    playbackError = "The Cast device could not play this file. Check Wi-Fi access and try an MP3 or AAC audiobook; supported formats depend on the receiver."
                }
            }
            if (++saveTicks >= 5) { save(); saveTicks = 0 }
            publish()
            handler.postDelayed(this, 1000)
        }
    }
    override fun onCreate() {
        super.onCreate()
        repo = (application as HearthApp).library
        localPlayer = ExoPlayer.Builder(this).setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true)
            .setHandleAudioBecomingNoisy(true).setWakeMode(C.WAKE_MODE_LOCAL).setSeekBackIncrementMs(10_000).setSeekForwardIncrementMs(30_000).build()
        localPlayer.skipSilenceEnabled = repo.preferences.getBoolean("skipSilence", false)
        castMedia = CastMedia(this) { message -> handler.post { playbackError = message; publish() } }
        val remote = RemoteCastPlayer.Builder(this).setMediaItemConverter(castMedia)
            .setSeekBackIncrementMs(10_000).setSeekForwardIncrementMs(30_000).build()
        castPlayer = CastPlayer.Builder(this).setLocalPlayer(localPlayer).setRemotePlayer(remote)
            .setTransferCallback { source, target ->
                save()
                pausedAt = 0
                if (target === remote) {
                    try {
                        transferFailed = false
                        castMedia.start()
                        castMedia.retain((0 until source.mediaItemCount).map(source::getMediaItemAt))
                        CastPlayer.TransferCallback.DEFAULT.transferState(source, target)
                        playbackError = null
                    } catch (_: IOException) {
                        transferFailed = true
                        source.pause()
                        handler.post { disconnectCast("Casting needs a reachable Wi-Fi connection. Connect both devices to the same network and try again.") }
                    } catch (_: SecurityException) {
                        transferFailed = true
                        source.pause()
                        handler.post { disconnectCast("Android blocked access to the local network. Check Hearth’s network permissions and try again.") }
                    }
                } else {
                    if (!transferFailed) CastPlayer.TransferCallback.DEFAULT.transferState(source, target)
                    transferFailed = false
                    target.pause()
                    castMedia.stop()
                }
                lastVolume = 1f
            }.build()
        player = checkNotNull(castPlayer)
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying && sleepTimer is SleepTimer.Ended) sleepTimer = SleepTimer.Off
                save(); publish(); HearthWidget.updateAll(this@PlaybackService)
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                pausedAt = if (playWhenReady) 0 else SystemClock.elapsedRealtime()
            }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                val target = sleepTimer as? SleepTimer.Chapter
                if (target != null && mediaItem != null) {
                    when {
                        target.bookId != mediaItem.mediaMetadata.extras?.getString("bookId") -> sleepTimer = SleepTimer.Off
                        reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO -> finishSleepTimer()
                    }
                }
                currentBookId = mediaItem?.mediaMetadata?.extras?.getString("bookId").orEmpty()
                save(); publish()
            }
            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                    pausedAt = 0
                    val target = sleepTimer as? SleepTimer.Chapter
                    if (target != null && target.bookId == newPosition.mediaItem?.mediaMetadata?.extras?.getString("bookId")) {
                        sleepTimer = currentChapterTimer()
                    }
                }
                if (reason == Player.DISCONTINUITY_REASON_SEEK && currentBookId.isNotEmpty()) {
                    repo.history(currentBookId, oldPosition.mediaItem?.localConfiguration?.uri?.toString().orEmpty(), oldPosition.positionMs, "Before seeking")
                }
                save(); publish()
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED && currentBookId.isNotEmpty()) {
                    save(); repo.updateProgress(currentBookId) { it.copy(status = "Finished") }
                    when (sleepTimer) {
                        is SleepTimer.Chapter -> finishSleepTimer()
                        is SleepTimer.Countdown -> sleepTimer = SleepTimer.Off
                        else -> Unit
                    }
                }
                publish()
            }
            override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
                player.currentMediaItem?.mediaMetadata?.extras?.getString("bookId")?.let { bookId ->
                    repo.updateProgress(bookId) { it.copy(speed = playbackParameters.speed) }
                }
                publish()
            }
            override fun onEvents(player: Player, events: Player.Events) {
                if (events.containsAny(Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_PLAYBACK_SUPPRESSION_REASON_CHANGED)) {
                    publish()
                    HearthWidget.updateAll(this@PlaybackService)
                }
                if (events.containsAny(Player.EVENT_POSITION_DISCONTINUITY, Player.EVENT_IS_PLAYING_CHANGED,
                        Player.EVENT_PLAYBACK_PARAMETERS_CHANGED, Player.EVENT_TIMELINE_CHANGED)) scheduleChapterStop()
            }
            override fun onPlayerError(error: PlaybackException) {
                playbackError = "This audio could not be played. Check that the file is complete and the folder is accessible. (${error.errorCodeName})"
                publish()
            }
        })
        localPlayer.addAnalyticsListener(object : AnalyticsListener {
            override fun onAudioSessionIdChanged(eventTime: AnalyticsListener.EventTime, audioSessionId: Int) {
                equalizer?.release(); loudness?.release()
                try {
                    equalizer = Equalizer(0, audioSessionId)
                    loudness = LoudnessEnhancer(audioSessionId)
                    applyEffects()
                } catch (_: UnsupportedOperationException) {
                    playbackError = "This device does not support the selected audio effects. Normal playback is available."
                }
            }
        })
        val forwardingPlayer = object : ForwardingPlayer(player) {
            override fun play() {
                playbackError = null
                val rewind = repo.preferences.getInt("rewind", 5)
                val shouldRewind = pausedAt > 0 && SystemClock.elapsedRealtime() - pausedAt > 3000 && rewind > 0
                pausedAt = 0
                val ended = sleepTimer as? SleepTimer.Ended
                if (shouldRewind && ended?.minutes != 0L) skip(-rewind * 1000L)
                if (player.playbackState == Player.STATE_ENDED) player.seekTo(0, 0)
                if (player.playbackState == Player.STATE_IDLE) player.prepare()
                super.play()
            }
        }
        session = MediaLibrarySession.Builder(this, forwardingPlayer, Callback()).setSessionActivity(
            PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        ).build()
        (getSystemService(SENSOR_SERVICE) as SensorManager).let { sensors ->
            sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
        }
        repo.beforeBookDeletion = ::clearBook
        restoreLastBook()
        handler.post(ticker)
    }
    private inner class Callback : MediaLibrarySession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
            if (controller.packageName == packageName) listOf(OPEN, SLEEP, SKIP, EFFECTS).forEach { commands.add(SessionCommand(it, Bundle.EMPTY)) }
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session).setAvailableSessionCommands(commands.build()).build()
        }
        override fun onCustomCommand(session: MediaSession, controller: MediaSession.ControllerInfo, customCommand: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
            when (customCommand.customAction) {
                OPEN -> {
                    val book = repo.playableBooks.firstOrNull { it.id == args.getString("book") }
                        ?: return Futures.immediateFuture(SessionResult(SessionError.ERROR_BAD_VALUE))
                    openBook(book, args.getBoolean("play", false))
                }
                SLEEP -> {
                    val now = SystemClock.elapsedRealtime()
                    val minutes = args.getLong("minutes")
                    val extra = args.getLong("extendMinutes")
                    val current = sleepTimer
                    sleepTimer = when {
                        extra > 0 -> if (current is SleepTimer.Countdown && current.remainingMs(now) > 0 && extra in listOf(5L, 10L))
                            current.extend(extra) else current
                        args.getBoolean("endOfChapter") || args.getBoolean("endOfTrack") -> currentChapterTimer()
                        minutes in 1..60 -> SleepTimer.Countdown.start(minutes, now)
                        else -> SleepTimer.Off
                    }
                    scheduleChapterStop()
                    applyTimerVolume(now)
                }
                SKIP -> skip(args.getLong("delta"))
                EFFECTS -> { localPlayer.skipSilenceEnabled = repo.preferences.getBoolean("skipSilence", false); applyEffects() }
            }
            publish()
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }
        override fun onGetLibraryRoot(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, params: LibraryParams?): ListenableFuture<LibraryResult<MediaItem>> =
            Futures.immediateFuture(LibraryResult.ofItem(MediaItem.Builder().setMediaId("library").setMediaMetadata(MediaMetadata.Builder().setTitle("Hearth").setIsBrowsable(true).setIsPlayable(false).setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_AUDIO_BOOKS).build()).build(), params))
        override fun onGetChildren(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, parentId: String, page: Int, pageSize: Int, params: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val items = if (parentId == "library") repo.state.value.books.map { book ->
                MediaItem.Builder().setMediaId(book.id).setMediaMetadata(MediaMetadata.Builder().setTitle(book.title).setArtist(book.author).setIsBrowsable(false).setIsPlayable(true).setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK).setArtworkUri(book.cover?.let(Uri::parse)).build()).build()
            } else emptyList()
            return Futures.immediateFuture(LibraryResult.ofItemList(items.drop(page * pageSize).take(pageSize), params))
        }
        override fun onSetMediaItems(session: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val requested = mediaItems.firstOrNull()
            val query = requested?.requestMetadata?.searchQuery.orEmpty()
            val book = repo.playableBooks.firstOrNull { it.id == requested?.mediaId }
                ?: repo.playableBooks.firstOrNull { query.isNotBlank() && (it.title.contains(query, true) || it.author.contains(query, true)) }
                ?: return Futures.immediateFailedFuture(IllegalArgumentException("Choose a book from the Hearth library"))
            save(); currentBookId = book.id
            repo.preferences.edit().putString("currentBook", book.id).apply()
            val progress = repo.getProgress(book.id)
            player.setPlaybackSpeed(progress.speed)
            return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(items(book), book.tracks.indexOfFirst { it.uri == progress.trackUri }.coerceAtLeast(0), progress.positionMs))
        }
        override fun onPlaybackResumption(session: MediaSession, controller: MediaSession.ControllerInfo): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val book = repo.playableBooks.firstOrNull { it.id == repo.preferences.getString("currentBook", null) }
                ?: return Futures.immediateFailedFuture(IllegalStateException("Choose an audiobook first"))
            currentBookId = book.id
            val progress = repo.getProgress(book.id)
            return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(items(book), book.tracks.indexOfFirst { it.uri == progress.trackUri }.coerceAtLeast(0), progress.positionMs))
        }
    }
    private fun items(book: Book): List<MediaItem> = book.tracks.map { track ->
        MediaItem.Builder().setMediaId(track.uri).setUri(track.uri).setMediaMetadata(MediaMetadata.Builder()
            .setTitle(book.title).setArtist(book.author.ifBlank { track.name }).setAlbumTitle(book.title).setSubtitle(track.name)
            .setArtworkUri(book.cover?.let(Uri::parse)).setExtras(Bundle().apply { putString("bookId", book.id); putLong("durationMs", track.durationMs) }).setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK).build()).build()
    }.also { castMedia.retain(it) }
    private fun clearBook(bookId: String) {
        if (currentBookId != bookId) return
        sleepTimer = SleepTimer.Off
        scheduleChapterStop()
        applyTimerVolume(SystemClock.elapsedRealtime())
        player.pause()
        player.stop()
        player.clearMediaItems()
        castMedia.retain(emptyList())
        currentBookId = ""
        playbackError = null
        listenedDeltaMs = 0
        // An intentionally empty Cast queue must not restore the previous book.
        mutableState.value = PlaybackState()
        publish()
    }

    private fun restoreLastBook() {
        repo.playableBooks.firstOrNull { it.id == repo.preferences.getString("currentBook", null) }?.let { openBook(it, false) }
    }
    private fun openBook(book: Book, play: Boolean) {
        if (currentBookId == book.id && player.mediaItemCount > 0) { if (play) session.player.play(); return }
        save(); player.pause(); currentBookId = ""
        val progress = repo.getProgress(book.id)
        val index = book.tracks.indexOfFirst { it.uri == progress.trackUri }.coerceAtLeast(0)
        val mediaItems = items(book)
        player.setMediaItems(mediaItems, index, progress.positionMs)
        currentBookId = book.id
        player.setPlaybackSpeed(progress.speed)
        playbackError = null; pausedAt = 0
        repo.preferences.edit().putString("currentBook", book.id).apply()
        player.prepare(); if (play) player.play()
        repo.history(book.id, book.tracks[index].uri, progress.positionMs, "Opened book")
        publish()
    }
    private fun save() {
        val uri = player.currentMediaItem?.localConfiguration?.uri?.toString() ?: return
        val bookId = player.currentMediaItem?.mediaMetadata?.extras?.getString("bookId") ?: return
        val listened = listenedDeltaMs
        listenedDeltaMs = 0
        repo.updateProgress(bookId) {
            it.copy(listenedMs = it.listenedMs + listened, trackUri = uri, positionMs = player.currentPosition.coerceAtLeast(0), speed = player.playbackParameters.speed,
                status = if (player.isPlaying) "Started" else it.status,
                lastPlayed = if (player.isPlaying) System.currentTimeMillis() else it.lastPlayed)
        }
    }
    private fun skip(delta: Long) {
        val book = repo.state.value.books.firstOrNull { it.id == currentBookId } ?: return
        val uri = player.currentMediaItem?.localConfiguration?.uri?.toString() ?: return
        val (index, position) = BookMath.locate(book, BookMath.absolute(book, uri, player.currentPosition) + delta)
        player.seekTo(index, position)
    }
    private fun currentChapterTimer(): SleepTimer {
        val bookId = player.currentMediaItem?.mediaMetadata?.extras?.getString("bookId") ?: return SleepTimer.Off
        val book = repo.state.value.books.firstOrNull { it.id == bookId } ?: return SleepTimer.Off
        val index = BookMath.chapterIndex(book, player.currentMediaItemIndex, player.currentPosition)
        val chapter = book.chapters.getOrNull(index) ?: return SleepTimer.Off
        return SleepTimer.Chapter(bookId, chapter, book.chapters.getOrNull(index + 1)?.trackIndex == chapter.trackIndex)
    }

    private fun scheduleChapterStop() {
        handler.removeCallbacks(chapterCheck)
        val target = sleepTimer as? SleepTimer.Chapter ?: return
        // Track transitions and STATE_ENDED handle boundaries at the end of a file.
        if (!target.endsWithinFile || !player.isPlaying || player.currentMediaItemIndex != target.chapter.trackIndex ||
            player.currentMediaItem?.mediaMetadata?.extras?.getString("bookId") != target.bookId) return
        val remaining = target.chapter.endMs - player.currentPosition
        if (remaining <= 0) {
            finishSleepTimer()
            publish()
        } else {
            val delay = (remaining / player.playbackParameters.speed.toDouble()).toLong().coerceAtLeast(1)
            handler.postDelayed(chapterCheck, delay)
        }
    }

    private fun finishSleepTimer() {
        val minutes = (sleepTimer as? SleepTimer.Countdown)?.totalMinutes ?: 0L
        sleepTimer = SleepTimer.Ended(minutes, SystemClock.elapsedRealtime(), player.playWhenReady)
        player.pause()
    }

    private fun applyTimerVolume(now: Long) {
        val countdown = sleepTimer as? SleepTimer.Countdown
        val volume = if (countdown != null && player.isPlaying) (countdown.remainingMs(now) / 15_000f).coerceIn(0f, 1f) else 1f
        if (volume != lastVolume) { player.volume = volume; lastVolume = volume }
    }

    private fun applyEffects() {
        val preset = repo.preferences.getInt("equalizer", 0)
        equalizer?.let { effect ->
            for (band in 0 until effect.numberOfBands) {
                val level = when (preset) { 1 -> if (band in 1..3) 300 else -150; 2 -> if (band < 2) 400 else 0; else -> 0 }
                effect.setBandLevel(band.toShort(), level.toShort())
            }
            effect.enabled = preset != 0
        }
        loudness?.let { effect ->
            val boost = repo.preferences.getInt("boost", 0)
            effect.setTargetGain(boost * 100); effect.enabled = boost > 0
        }
    }
    private fun publish() {
        val next = PlaybackState(currentBookId, player.currentMediaItemIndex.coerceAtLeast(0), player.currentPosition.coerceAtLeast(0), player.isPlaying, player.playbackParameters.speed,
            (sleepTimer as? SleepTimer.Countdown)?.remainingMs(SystemClock.elapsedRealtime()) ?: 0, sleepTimer, playbackError,
            if (casting) CastContext.getSharedInstance(this).sessionManager.currentCastSession?.castDevice?.friendlyName ?: "Cast device" else null,
            showPause = !Util.shouldShowPlayButton(player))
            .withCastLoadingFallback(mutableState.value, player.currentMediaItem?.mediaMetadata?.extras?.getString("bookId") != null)
        currentBookId = next.bookId
        mutableState.value = next
    }
    private fun disconnectCast(message: String) {
        playbackError = message
        CastContext.getSharedInstance(this).sessionManager.endCurrentSession(true)
        publish()
    }
    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession = session
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            "dev.hearth.TOGGLE" -> if (Util.shouldShowPlayButton(player)) session.player.play() else player.pause()
            "dev.hearth.BACK" -> skip(-10_000)
            "dev.hearth.FORWARD" -> skip(30_000)
        }
        return super.onStartCommand(intent, flags, startId)
    }
    override fun onTaskRemoved(rootIntent: Intent?) { if (!player.playWhenReady && !casting) stopSelf() }
    override fun onSensorChanged(event: SensorEvent) {
        if (!repo.preferences.getBoolean("shake", true)) return
        val force = sqrt(event.values.sumOf { (it * it).toDouble() }) / SensorManager.GRAVITY_EARTH
        val now = SystemClock.elapsedRealtime()
        if (force > 2.5 && now - lastShake > 1500) {
            lastShake = now
            when (val timer = sleepTimer) {
                is SleepTimer.Countdown -> sleepTimer = SleepTimer.Countdown.start(timer.totalMinutes, now)
                is SleepTimer.Ended -> if (timer.minutes > 0 && timer.pausedPlayback && now - timer.endedAtMs < 30_000) {
                    sleepTimer = SleepTimer.Countdown.start(timer.minutes, now)
                    player.play()
                }
                else -> Unit
            }
            applyTimerVolume(now)
            publish()
        }
    }
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    override fun onDestroy() {
        repo.beforeBookDeletion = null
        save(); handler.removeCallbacksAndMessages(null)
        (getSystemService(SENSOR_SERVICE) as SensorManager).unregisterListener(this)
        equalizer?.release(); loudness?.release(); session.release(); player.release(); castMedia.stop()
        mutableState.value = PlaybackState()
        super.onDestroy()
    }
    companion object {
        const val OPEN = "dev.hearth.OPEN"
        const val SLEEP = "dev.hearth.SLEEP"
        const val SKIP = "dev.hearth.SKIP"
        const val EFFECTS = "dev.hearth.EFFECTS"
        private val mutableState = MutableStateFlow(PlaybackState())
        val state = mutableState.asStateFlow()
    }
}

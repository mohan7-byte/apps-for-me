package com.mohan.litebeat.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.media.app.NotificationCompat.MediaStyle
import androidx.media.session.MediaButtonReceiver
import com.mohan.litebeat.LiteBeatApp
import com.mohan.litebeat.R
import com.mohan.litebeat.data.RepeatMode
import com.mohan.litebeat.data.Song
import com.mohan.litebeat.ui.MainActivity
import com.mohan.litebeat.ui.PlayerActivity
import java.util.concurrent.Executors
import kotlin.random.Random

/**
 * Ultra-lightweight foreground playback service using native MediaPlayer + MediaSessionCompat.
 * Provides uninterrupted background playback, lock screen controls, album art, seek bar,
 * audio focus, headphone-unplug pause, smart play-count tracking, and sleep timer fade-out.
 */
class MusicService : Service() {

    private lateinit var app: LiteBeatApp
    private lateinit var audioManager: AudioManager
    private lateinit var notificationManager: NotificationManager
    private lateinit var mediaSession: MediaSessionCompat
    private lateinit var sleepTimer: SleepTimer

    private var mediaPlayer: MediaPlayer? = null
    private var isPrepared = false
    private var prepareGeneration = 0
    private var pendingSeekMs: Int = 0
    private var playWhenPrepared = false
    private var resumeOnFocusGain = false
    private var hasAudioFocus = false
    private var currentVolumeScale = 1f

    private var queue: MutableList<Song> = ArrayList()
    private var currentIndex: Int = -1
    private var currentSong: Song? = null
    private var shuffleEnabled = false
    private var repeatMode = RepeatMode.OFF

    // Smart play-count tracking (counts only after listening >= min(30s, 50% duration))
    private val mainHandler = Handler(Looper.getMainLooper())
    private val artExecutor = Executors.newSingleThreadExecutor()
    private var playedAccumMs = 0L
    private var lastTickMs = 0L
    private var countedCurrentSong = false
    private var currentArtBitmap: android.graphics.Bitmap? = null
    private var currentArtSongId: Long = -1L
    private var isForeground = false

    private var focusRequest: AudioFocusRequest? = null

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                pausePlayback()
            }
        }
    }

    private val playCountTicker = object : Runnable {
        override fun run() {
            val mp = mediaPlayer
            val song = currentSong
            if (mp != null && isPrepared && song != null && safeIsPlaying(mp)) {
                val now = System.currentTimeMillis()
                if (lastTickMs > 0L) {
                    val delta = (now - lastTickMs).coerceIn(0L, 2_000L)
                    playedAccumMs += delta
                }
                lastTickMs = now

                val threshold = (song.durationMs / 2L).coerceAtMost(30_000L).coerceAtLeast(5_000L)
                if (!countedCurrentSong && playedAccumMs >= threshold) {
                    countedCurrentSong = true
                    artExecutor.execute {
                        app.db.incrementPlayCount(song.id)
                        PlaybackState.notifyLibraryStatsChanged()
                    }
                }

                // Periodically persist resume position
                val pos = safeGetPosition(mp)
                app.prefs.lastPositionMs = pos
                publishSnapshot(isPlaying = true, posMs = pos.toLong())
                mainHandler.postDelayed(this, 1_000L)
            } else {
                lastTickMs = 0L
            }
        }
    }

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                resumeOnFocusGain = false
                hasAudioFocus = false
                pausePlayback()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                resumeOnFocusGain = isCurrentlyPlaying()
                hasAudioFocus = false
                pausePlayback(keepFocusFlag = true)
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                applyVolume(0.25f)
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                hasAudioFocus = true
                applyVolume(currentVolumeScale)
                if (resumeOnFocusGain) {
                    resumeOnFocusGain = false
                    resumePlayback()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        app = LiteBeatApp.instance
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        shuffleEnabled = app.prefs.shuffleEnabled
        repeatMode = app.prefs.repeatMode

        createNotificationChannel()
        setupMediaSession()
        sleepTimer = SleepTimer(
            onVolumeScale = { scale ->
                currentVolumeScale = scale
                applyVolume(scale)
            },
            onTick = { _, _ -> publishSnapshot() },
            onFinished = {
                pausePlayback()
                currentVolumeScale = 1f
                applyVolume(1f)
            }
        )

        registerReceiver(noisyReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        restoreLastSessionIfAvailable()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) return START_NOT_STICKY
        MediaButtonReceiver.handleIntent(mediaSession, intent)

        when (intent.action) {
            ACTION_PLAY_QUEUE -> {
                val pending = PlaybackState.pendingQueue
                if (pending.isNotEmpty()) {
                    queue = pending.toMutableList()
                    syncActiveQueue()
                    currentIndex = PlaybackState.pendingStartIndex.coerceIn(0, queue.lastIndex)
                    PlaybackState.pendingShuffle?.let { sh ->
                        shuffleEnabled = sh
                        app.prefs.shuffleEnabled = sh
                    }
                    PlaybackState.pendingShuffle = null
                    ensureForegroundPlaceholder()
                    playSongAt(currentIndex, startPosMs = 0, autoPlay = true)
                }
            }
            ACTION_PLAY_NEXT -> {
                val song = PlaybackState.pendingQueueSong
                PlaybackState.pendingQueueSong = null
                if (song != null) {
                    insertPlayNext(song)
                }
            }
            ACTION_ADD_TO_QUEUE -> {
                val song = PlaybackState.pendingQueueSong
                PlaybackState.pendingQueueSong = null
                if (song != null) {
                    appendToQueue(song)
                }
            }
            ACTION_JUMP_QUEUE -> {
                val targetIdx = intent.getIntExtra(EXTRA_QUEUE_INDEX, -1)
                if (targetIdx in queue.indices) {
                    ensureForegroundPlaceholder()
                    playSongAt(targetIdx, startPosMs = 0, autoPlay = true)
                }
            }
            ACTION_REMOVE_QUEUE_INDEX -> {
                val removeIdx = intent.getIntExtra(EXTRA_QUEUE_INDEX, -1)
                removeFromQueueAt(removeIdx)
            }
            ACTION_CLEAR_UPCOMING -> {
                clearUpcomingQueue()
            }
            ACTION_TOGGLE_PLAY -> {
                ensureForegroundPlaceholder()
                togglePlayPause()
            }
            ACTION_PLAY -> {
                ensureForegroundPlaceholder()
                resumePlayback()
            }
            ACTION_PAUSE -> pausePlayback()
            ACTION_NEXT -> {
                ensureForegroundPlaceholder()
                playNext(fromUser = true)
            }
            ACTION_PREV -> {
                ensureForegroundPlaceholder()
                playPrevious()
            }
            ACTION_SEEK_TO -> {
                val pos = intent.getLongExtra(EXTRA_POSITION_MS, 0L)
                seekTo(pos)
            }
            ACTION_TOGGLE_SHUFFLE -> {
                shuffleEnabled = !shuffleEnabled
                app.prefs.shuffleEnabled = shuffleEnabled
                publishSnapshot()
            }
            ACTION_CYCLE_REPEAT -> {
                repeatMode = repeatMode.next()
                app.prefs.repeatMode = repeatMode
                publishSnapshot()
            }
            ACTION_TOGGLE_FAVORITE -> {
                currentSong?.let { song ->
                    artExecutor.execute {
                        app.db.toggleFavorite(song.id)
                        mainHandler.post {
                            publishSnapshot()
                            updateNotification()
                        }
                    }
                }
            }
            ACTION_TIMER_MINUTES -> {
                val mins = intent.getIntExtra(EXTRA_MINUTES, 0)
                if (mins > 0) sleepTimer.startMinutes(mins)
            }
            ACTION_TIMER_END_TRACK -> sleepTimer.startEndOfTrack()
            ACTION_TIMER_CANCEL -> sleepTimer.cancel()
            ACTION_STOP -> {
                saveCurrentPosition()
                sleepTimer.cancel()
                pausePlayback()
                queue.clear()
                currentIndex = -1
                currentSong = null
                syncActiveQueue()
                PlaybackState.update(
                    PlaybackSnapshot(
                        shuffleEnabled = shuffleEnabled,
                        repeatMode = repeatMode,
                        statsVersion = PlaybackState.currentStatsVersion(),
                        queueVersion = PlaybackState.currentQueueVersion()
                    )
                )
                stopForegroundCompat(removeNotification = true)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        saveCurrentPosition()
        sleepTimer.cancel()
        mainHandler.removeCallbacks(playCountTicker)
        try {
            unregisterReceiver(noisyReceiver)
        } catch (_: Exception) {
        }
        abandonAudioFocus()
        releaseMediaPlayer()
        mediaSession.isActive = false
        mediaSession.release()
        artExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun setupMediaSession() {
        val openIntent = Intent(this, PlayerActivity::class.java)
        val sessionActivity = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        mediaSession = MediaSessionCompat(this, "LiteBeatSession").apply {
            setSessionActivity(sessionActivity)
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() {
                    resumePlayback()
                }

                override fun onPause() {
                    pausePlayback()
                }

                override fun onSkipToNext() {
                    playNext(fromUser = true)
                }

                override fun onSkipToPrevious() {
                    playPrevious()
                }

                override fun onSeekTo(pos: Long) {
                    seekTo(pos)
                }

                override fun onStop() {
                    pausePlayback()
                    stopForegroundCompat(removeNotification = true)
                }
            })
            isActive = true
        }
    }

    private fun restoreLastSessionIfAvailable() {
        val lastId = app.prefs.lastSongId
        if (lastId <= 0L) return
        val cached = app.mediaRepo.getCachedSongs()
        val list = if (cached.isNotEmpty()) cached else return
        val idx = list.indexOfFirst { it.id == lastId }
        if (idx >= 0) {
            queue = list.toMutableList()
            syncActiveQueue()
            currentIndex = idx
            currentSong = queue[idx]
            pendingSeekMs = app.prefs.lastPositionMs
            publishSnapshot(isPlaying = false, posMs = pendingSeekMs.toLong())
        }
    }

    private fun playSongAt(index: Int, startPosMs: Int, autoPlay: Boolean) {
        if (queue.isEmpty()) return
        currentIndex = index.coerceIn(0, queue.lastIndex)
        val song = queue[currentIndex]
        currentSong = song
        isPrepared = false
        pendingSeekMs = startPosMs.coerceAtLeast(0)
        playWhenPrepared = autoPlay
        playedAccumMs = 0L
        lastTickMs = 0L
        countedCurrentSong = false

        app.prefs.lastSongId = song.id
        app.prefs.lastPositionMs = pendingSeekMs

        if (autoPlay && !requestAudioFocus()) {
            playWhenPrepared = false
        }

        val gen = ++prepareGeneration
        val mp = ensureMediaPlayer()
        try {
            mp.reset()
            mp.setDataSource(this, song.contentUri)
            mp.setOnPreparedListener { player ->
                if (gen != prepareGeneration) return@setOnPreparedListener
                isPrepared = true
                if (pendingSeekMs > 0 && pendingSeekMs < player.duration) {
                    player.seekTo(pendingSeekMs)
                }
                applyVolume(currentVolumeScale)
                if (playWhenPrepared) {
                    player.start()
                    lastTickMs = System.currentTimeMillis()
                    mainHandler.removeCallbacks(playCountTicker)
                    mainHandler.postDelayed(playCountTicker, 1_000L)
                    artExecutor.execute {
                        app.db.markStartedPlaying(song.id)
                        PlaybackState.notifyLibraryStatsChanged()
                    }
                }
                updateMediaMetadataAndState(isPlaying = playWhenPrepared)
                publishSnapshot(isPlaying = playWhenPrepared, posMs = safeGetPosition(player).toLong())
                updateNotification()
            }
            mp.setOnCompletionListener {
                if (gen != prepareGeneration) return@setOnCompletionListener
                onTrackCompleted()
            }
            mp.setOnErrorListener { _, _, _ ->
                if (gen != prepareGeneration) return@setOnErrorListener true
                isPrepared = false
                if (queue.size > 1) {
                    mainHandler.postDelayed({ playNext(fromUser = false) }, 250L)
                } else {
                    publishSnapshot(isPlaying = false)
                }
                true
            }
            mp.prepareAsync()
        } catch (_: Exception) {
            isPrepared = false
            publishSnapshot(isPlaying = false)
        }

        updateMediaMetadataAndState(isPlaying = autoPlay)
        publishSnapshot(isPlaying = autoPlay, posMs = startPosMs.toLong())
        updateNotification()
    }

    private fun onTrackCompleted() {
        mainHandler.removeCallbacks(playCountTicker)
        lastTickMs = 0L

        if (sleepTimer.consumeEndOfTrack()) {
            pausePlayback()
            return
        }

        when (repeatMode) {
            RepeatMode.ONE -> playSongAt(currentIndex, startPosMs = 0, autoPlay = true)
            RepeatMode.ALL -> playNext(fromUser = false, wrap = true)
            RepeatMode.OFF -> {
                if (shuffleEnabled && queue.size > 1) {
                    playNext(fromUser = false, wrap = true)
                } else if (currentIndex + 1 < queue.size) {
                    playSongAt(currentIndex + 1, startPosMs = 0, autoPlay = true)
                } else {
                    seekTo(0L)
                    pausePlayback()
                }
            }
        }
    }

    private fun togglePlayPause() {
        if (isCurrentlyPlaying()) {
            pausePlayback()
        } else {
            resumePlayback()
        }
    }

    private fun resumePlayback() {
        val mp = mediaPlayer
        val song = currentSong
        if (song == null) {
            val cached = app.mediaRepo.getCachedSongs()
            if (cached.isNotEmpty()) {
                queue = cached.toMutableList()
                syncActiveQueue()
                playSongAt(0, 0, autoPlay = true)
            }
            return
        }
        if (mp != null && isPrepared) {
            if (!requestAudioFocus()) return
            applyVolume(currentVolumeScale)
            try {
                mp.start()
                lastTickMs = System.currentTimeMillis()
                mainHandler.removeCallbacks(playCountTicker)
                mainHandler.postDelayed(playCountTicker, 1_000L)
                updateMediaMetadataAndState(isPlaying = true)
                publishSnapshot(isPlaying = true)
                updateNotification()
            } catch (_: IllegalStateException) {
                playSongAt(currentIndex.coerceAtLeast(0), pendingSeekMs, autoPlay = true)
            }
        } else {
            playSongAt(currentIndex.coerceAtLeast(0), pendingSeekMs, autoPlay = true)
        }
    }

    private fun pausePlayback(keepFocusFlag: Boolean = false) {
        mainHandler.removeCallbacks(playCountTicker)
        lastTickMs = 0L
        val mp = mediaPlayer
        if (mp != null && isPrepared) {
            try {
                if (mp.isPlaying) mp.pause()
                pendingSeekMs = mp.currentPosition
                app.prefs.lastPositionMs = pendingSeekMs
            } catch (_: IllegalStateException) {
            }
        }
        if (!keepFocusFlag) {
            resumeOnFocusGain = false
        }
        updateMediaMetadataAndState(isPlaying = false)
        publishSnapshot(isPlaying = false)
        updateNotification(keepForeground = false)
    }

    private fun playNext(fromUser: Boolean, wrap: Boolean = true) {
        if (queue.isEmpty()) return
        val nextIdx = if (shuffleEnabled && queue.size > 1) {
            var pick = Random.nextInt(queue.size)
            if (pick == currentIndex) pick = (pick + 1) % queue.size
            pick
        } else if (currentIndex + 1 < queue.size) {
            currentIndex + 1
        } else if (wrap || fromUser) {
            0
        } else {
            return
        }
        playSongAt(nextIdx, startPosMs = 0, autoPlay = true)
    }

    private fun playPrevious() {
        if (queue.isEmpty()) return
        val mp = mediaPlayer
        val pos = if (mp != null && isPrepared) safeGetPosition(mp) else 0
        if (pos > 3_500) {
            seekTo(0L)
            return
        }
        val prevIdx = if (currentIndex > 0) currentIndex - 1 else queue.lastIndex
        playSongAt(prevIdx, startPosMs = 0, autoPlay = true)
    }

    private fun seekTo(positionMs: Long) {
        val song = currentSong ?: return
        val clamped = positionMs.coerceIn(0L, song.durationMs.coerceAtLeast(0L))
        pendingSeekMs = clamped.toInt()
        app.prefs.lastPositionMs = pendingSeekMs
        val mp = mediaPlayer
        if (mp != null && isPrepared) {
            try {
                mp.seekTo(clamped.toInt())
            } catch (_: IllegalStateException) {
            }
        }
        updateMediaMetadataAndState(isPlaying = isCurrentlyPlaying())
        publishSnapshot(posMs = clamped)
    }

    private fun ensureMediaPlayer(): MediaPlayer {
        val existing = mediaPlayer
        if (existing != null) return existing
        return MediaPlayer().apply {
            setWakeMode(this@MusicService, PowerManager.PARTIAL_WAKE_LOCK)
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .build()
            )
            mediaPlayer = this
        }
    }

    private fun releaseMediaPlayer() {
        isPrepared = false
        try {
            mediaPlayer?.release()
        } catch (_: Exception) {
        }
        mediaPlayer = null
    }

    private fun applyVolume(scale: Float) {
        val v = scale.coerceIn(0f, 1f)
        try {
            mediaPlayer?.setVolume(v, v)
        } catch (_: IllegalStateException) {
        }
    }

    private fun requestAudioFocus(): Boolean {
        if (hasAudioFocus) return true
        val res = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setOnAudioFocusChangeListener(focusChangeListener)
                .build()
                .also { focusRequest = it }
            audioManager.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                focusChangeListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN
            )
        }
        hasAudioFocus = (res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        return hasAudioFocus
    }

    private fun abandonAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        } else {
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(focusChangeListener)
        }
        hasAudioFocus = false
    }

    private fun isCurrentlyPlaying(): Boolean {
        val mp = mediaPlayer ?: return false
        return isPrepared && safeIsPlaying(mp)
    }

    private fun safeIsPlaying(mp: MediaPlayer): Boolean = try {
        mp.isPlaying
    } catch (_: IllegalStateException) {
        false
    }

    private fun safeGetPosition(mp: MediaPlayer): Int = try {
        mp.currentPosition
    } catch (_: IllegalStateException) {
        pendingSeekMs
    }

    private fun saveCurrentPosition() {
        val song = currentSong ?: return
        app.prefs.lastSongId = song.id
        val mp = mediaPlayer
        if (mp != null && isPrepared) {
            app.prefs.lastPositionMs = safeGetPosition(mp)
        }
    }

    private fun updateMediaMetadataAndState(isPlaying: Boolean) {
        val song = currentSong ?: return
        val pos = mediaPlayer?.takeIf { isPrepared }?.let { safeGetPosition(it).toLong() }
            ?: pendingSeekMs.toLong()

        val stateCode = if (isPlaying) {
            PlaybackStateCompat.STATE_PLAYING
        } else {
            PlaybackStateCompat.STATE_PAUSED
        }

        val stateBuilder = PlaybackStateCompat.Builder()
            .setActions(
                PlaybackStateCompat.ACTION_PLAY or
                    PlaybackStateCompat.ACTION_PAUSE or
                    PlaybackStateCompat.ACTION_PLAY_PAUSE or
                    PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                    PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
                    PlaybackStateCompat.ACTION_SEEK_TO or
                    PlaybackStateCompat.ACTION_STOP
            )
            .setState(stateCode, pos, if (isPlaying) 1f else 0f)
        mediaSession.setPlaybackState(stateBuilder.build())

        // Fast metadata immediately; album art bitmap loaded asynchronously below
        val baseMeta = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_MEDIA_ID, song.id.toString())
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, song.title)
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, song.artist)
            .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, song.album)
            .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, song.durationMs)
        mediaSession.setMetadata(baseMeta.build())

        val songId = song.id
        if (currentArtSongId != songId) {
            currentArtSongId = songId
            currentArtBitmap = null
        }
        artExecutor.execute {
            val art = app.artLoader.loadSyncForNotification(song, 320)
            mainHandler.post {
                if (currentSong?.id == songId) {
                    currentArtBitmap = art
                    val withArt = baseMeta
                    if (art != null && !art.isRecycled) {
                        withArt.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, art)
                    }
                    mediaSession.setMetadata(withArt.build())
                    updateNotification()
                }
            }
        }
    }

    private fun syncActiveQueue() {
        PlaybackState.activeQueue = queue.toList()
        PlaybackState.bumpQueueVersion()
    }

    private fun insertPlayNext(song: Song) {
        if (queue.isEmpty() || currentSong == null) {
            queue = mutableListOf(song)
            syncActiveQueue()
            ensureForegroundPlaceholder()
            playSongAt(0, startPosMs = 0, autoPlay = true)
            return
        }
        val existingIdx = queue.indexOfFirst { it.id == song.id }
        if (existingIdx == currentIndex) return
        if (existingIdx >= 0) {
            queue.removeAt(existingIdx)
            if (existingIdx < currentIndex) currentIndex--
        }
        val insertAt = (currentIndex + 1).coerceIn(0, queue.size)
        queue.add(insertAt, song)
        syncActiveQueue()
        publishSnapshot()
    }

    private fun appendToQueue(song: Song) {
        if (queue.isEmpty() || currentSong == null) {
            queue = mutableListOf(song)
            syncActiveQueue()
            ensureForegroundPlaceholder()
            playSongAt(0, startPosMs = 0, autoPlay = true)
            return
        }
        queue.add(song)
        syncActiveQueue()
        publishSnapshot()
    }

    private fun removeFromQueueAt(index: Int) {
        if (index !in queue.indices) return
        if (index == currentIndex) {
            if (queue.size == 1) {
                queue.clear()
                currentIndex = -1
                currentSong = null
                pausePlayback()
                syncActiveQueue()
                PlaybackState.update(
                    PlaybackSnapshot(
                        shuffleEnabled = shuffleEnabled,
                        repeatMode = repeatMode,
                        statsVersion = PlaybackState.currentStatsVersion(),
                        queueVersion = PlaybackState.currentQueueVersion()
                    )
                )
                stopForegroundCompat(removeNotification = true)
                return
            }
            val wasPlaying = isCurrentlyPlaying()
            queue.removeAt(index)
            val nextIdx = index.coerceIn(0, queue.lastIndex)
            syncActiveQueue()
            playSongAt(nextIdx, startPosMs = 0, autoPlay = wasPlaying)
            return
        }
        queue.removeAt(index)
        if (index < currentIndex) currentIndex--
        syncActiveQueue()
        publishSnapshot()
    }

    private fun clearUpcomingQueue() {
        if (queue.isEmpty() || currentIndex !in queue.indices) return
        val keep = queue[currentIndex]
        queue = mutableListOf(keep)
        currentIndex = 0
        syncActiveQueue()
        publishSnapshot()
    }

    private fun publishSnapshot(
        isPlaying: Boolean = isCurrentlyPlaying(),
        posMs: Long? = null
    ) {
        val song = currentSong
        val currentPos = posMs ?: mediaPlayer?.takeIf { isPrepared }?.let { safeGetPosition(it).toLong() }
            ?: pendingSeekMs.toLong()
        val fav = if (song != null) app.db.isFavorite(song.id) else false
        PlaybackState.update(
            PlaybackSnapshot(
                currentSong = song,
                isPlaying = isPlaying,
                isPrepared = isPrepared,
                positionMs = currentPos,
                durationMs = song?.durationMs ?: 0L,
                shuffleEnabled = shuffleEnabled,
                repeatMode = repeatMode,
                isFavorite = fav,
                sleepRemainingMs = sleepTimer.remainingMs,
                sleepEndOfTrack = sleepTimer.isEndOfTrackMode,
                statsVersion = PlaybackState.currentStatsVersion(),
                queueIndex = currentIndex,
                queueSize = queue.size,
                queueVersion = PlaybackState.currentQueueVersion()
            )
        )
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.channel_playback_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.channel_playback_desc)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun ensureForegroundPlaceholder() {
        if (isForeground) return
        val notif = buildNotification(isCurrentlyPlaying())
        startForeground(NOTIFICATION_ID, notif)
        isForeground = true
    }

    private fun updateNotification(keepForeground: Boolean = isCurrentlyPlaying()) {
        val notif = buildNotification(keepForeground)
        if (keepForeground) {
            startForeground(NOTIFICATION_ID, notif)
            isForeground = true
        } else {
            stopForegroundCompat(removeNotification = false)
            isForeground = false
            notificationManager.notify(NOTIFICATION_ID, notif)
        }
    }

    private fun stopForegroundCompat(removeNotification: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(if (removeNotification) STOP_FOREGROUND_REMOVE else STOP_FOREGROUND_DETACH)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(removeNotification)
        }
        isForeground = false
    }

    private fun buildNotification(isPlaying: Boolean): Notification {
        val song = currentSong
        val openTarget = if (song != null) PlayerActivity::class.java else MainActivity::class.java
        val contentIntent = PendingIntent.getActivity(
            this,
            10,
            Intent(this, openTarget),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val fav = if (song != null) app.db.isFavorite(song.id) else false
        val art = if (song != null && currentArtSongId == song.id) currentArtBitmap else null

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_music_note)
            .setContentTitle(song?.title ?: getString(R.string.app_name))
            .setContentText(song?.artist ?: "")
            .setSubText(song?.album?.takeIf { it != "Unknown album" })
            .setContentIntent(contentIntent)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOnlyAlertOnce(true)
            .setOngoing(isPlaying)
            .setShowWhen(false)
            .setDeleteIntent(servicePendingIntent(ACTION_STOP, 19))
            .addAction(
                R.drawable.ic_prev,
                getString(R.string.action_previous),
                servicePendingIntent(ACTION_PREV, 11)
            )
            .addAction(
                if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play,
                getString(R.string.action_play_pause),
                servicePendingIntent(ACTION_TOGGLE_PLAY, 12)
            )
            .addAction(
                R.drawable.ic_next,
                getString(R.string.action_next),
                servicePendingIntent(ACTION_NEXT, 13)
            )
            .addAction(
                if (fav) R.drawable.ic_heart_filled else R.drawable.ic_heart_outline,
                getString(R.string.action_favorite),
                servicePendingIntent(ACTION_TOGGLE_FAVORITE, 14)
            )
            .setStyle(
                MediaStyle()
                    .setMediaSession(mediaSession.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )

        if (art != null && !art.isRecycled) {
            builder.setLargeIcon(art)
        }
        return builder.build()
    }

    private fun servicePendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, MusicService::class.java).setAction(action)
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    companion object {
        private const val CHANNEL_ID = "litebeat_playback"
        private const val NOTIFICATION_ID = 1001

        const val ACTION_PLAY_QUEUE = "com.mohan.litebeat.PLAY_QUEUE"
        const val ACTION_PLAY_NEXT = "com.mohan.litebeat.PLAY_NEXT"
        const val ACTION_ADD_TO_QUEUE = "com.mohan.litebeat.ADD_TO_QUEUE"
        const val ACTION_JUMP_QUEUE = "com.mohan.litebeat.JUMP_QUEUE"
        const val ACTION_REMOVE_QUEUE_INDEX = "com.mohan.litebeat.REMOVE_QUEUE_INDEX"
        const val ACTION_CLEAR_UPCOMING = "com.mohan.litebeat.CLEAR_UPCOMING"
        const val ACTION_TOGGLE_PLAY = "com.mohan.litebeat.TOGGLE_PLAY"
        const val ACTION_PLAY = "com.mohan.litebeat.PLAY"
        const val ACTION_PAUSE = "com.mohan.litebeat.PAUSE"
        const val ACTION_NEXT = "com.mohan.litebeat.NEXT"
        const val ACTION_PREV = "com.mohan.litebeat.PREV"
        const val ACTION_SEEK_TO = "com.mohan.litebeat.SEEK_TO"
        const val ACTION_TOGGLE_SHUFFLE = "com.mohan.litebeat.TOGGLE_SHUFFLE"
        const val ACTION_CYCLE_REPEAT = "com.mohan.litebeat.CYCLE_REPEAT"
        const val ACTION_TOGGLE_FAVORITE = "com.mohan.litebeat.TOGGLE_FAVORITE"
        const val ACTION_TIMER_MINUTES = "com.mohan.litebeat.TIMER_MINUTES"
        const val ACTION_TIMER_END_TRACK = "com.mohan.litebeat.TIMER_END_TRACK"
        const val ACTION_TIMER_CANCEL = "com.mohan.litebeat.TIMER_CANCEL"
        const val ACTION_STOP = "com.mohan.litebeat.STOP"

        const val EXTRA_POSITION_MS = "position_ms"
        const val EXTRA_MINUTES = "minutes"
        const val EXTRA_QUEUE_INDEX = "queue_index"

        fun playQueue(context: Context, songs: List<Song>, startIndex: Int, shuffle: Boolean? = null) {
            if (songs.isEmpty()) return
            PlaybackState.pendingQueue = songs
            PlaybackState.pendingStartIndex = startIndex.coerceIn(0, songs.lastIndex)
            PlaybackState.pendingShuffle = shuffle
            val intent = Intent(context, MusicService::class.java).setAction(ACTION_PLAY_QUEUE)
            ContextCompat.startForegroundService(context, intent)
        }

        fun playNext(context: Context, song: Song) {
            PlaybackState.pendingQueueSong = song
            val intent = Intent(context, MusicService::class.java).setAction(ACTION_PLAY_NEXT)
            if (PlaybackState.snapshot.currentSong == null) {
                ContextCompat.startForegroundService(context, intent)
            } else {
                context.startService(intent)
            }
        }

        fun addToQueue(context: Context, song: Song) {
            PlaybackState.pendingQueueSong = song
            val intent = Intent(context, MusicService::class.java).setAction(ACTION_ADD_TO_QUEUE)
            if (PlaybackState.snapshot.currentSong == null) {
                ContextCompat.startForegroundService(context, intent)
            } else {
                context.startService(intent)
            }
        }

        fun jumpToQueueIndex(context: Context, index: Int) {
            val intent = Intent(context, MusicService::class.java)
                .setAction(ACTION_JUMP_QUEUE)
                .putExtra(EXTRA_QUEUE_INDEX, index)
            ContextCompat.startForegroundService(context, intent)
        }

        fun removeFromQueue(context: Context, index: Int) {
            sendAction(context, ACTION_REMOVE_QUEUE_INDEX) {
                putExtra(EXTRA_QUEUE_INDEX, index)
            }
        }

        fun clearUpcoming(context: Context) {
            sendAction(context, ACTION_CLEAR_UPCOMING)
        }

        fun sendAction(context: Context, action: String, block: (Intent.() -> Unit)? = null) {
            val intent = Intent(context, MusicService::class.java).setAction(action)
            if (block != null) intent.block()
            if (action == ACTION_TOGGLE_PLAY || action == ACTION_PLAY || action == ACTION_NEXT || action == ACTION_PREV) {
                ContextCompat.startForegroundService(context, intent)
            } else {
                context.startService(intent)
            }
        }
    }
}

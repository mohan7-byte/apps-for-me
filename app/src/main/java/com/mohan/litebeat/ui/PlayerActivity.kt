package com.mohan.litebeat.ui

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.widget.PopupMenu
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.ImageViewCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.LinearSmoothScroller
import androidx.recyclerview.widget.RecyclerView
import com.mohan.litebeat.LiteBeatApp
import com.mohan.litebeat.R
import com.mohan.litebeat.data.LyricTransition
import com.mohan.litebeat.data.LyricsData
import com.mohan.litebeat.data.LyricsType
import com.mohan.litebeat.data.RepeatMode
import com.mohan.litebeat.data.Song
import com.mohan.litebeat.data.formatDuration
import com.mohan.litebeat.databinding.ActivityPlayerBinding
import com.mohan.litebeat.lyrics.LrcParser
import com.mohan.litebeat.playback.MusicService
import com.mohan.litebeat.playback.PlaybackSnapshot
import com.mohan.litebeat.playback.PlaybackState
import com.mohan.litebeat.ui.adapters.LyricsAdapter
import com.mohan.litebeat.ui.adapters.SongListAdapter
import kotlin.math.abs

class PlayerActivity : AppCompatActivity(), PlaybackState.Listener {

    private lateinit var b: ActivityPlayerBinding
    private lateinit var app: LiteBeatApp
    private lateinit var lyricsAdapter: LyricsAdapter
    private lateinit var lyricsLayoutManager: LinearLayoutManager

    private var showingLyrics = false
    private var currentSongId: Long = -1L
    private var currentLyrics: LyricsData = LyricsData(LyricsType.NONE)
    private var currentTransition: LyricTransition = LyricTransition.GLIDE
    private var userOffsetMs: Int = 0
    private var isUserSeeking = false
    private var manualScrollPausedUntilMs: Long = 0L
    private var dismissedViaDrag = false

    private val handler = Handler(Looper.getMainLooper())
    private val artSizePx by lazy { (resources.displayMetrics.density * 320).toInt().coerceAtMost(720) }

    // Tracks interpolated elapsed position between MusicService 1s updates for smooth 60fps lyrics
    private var anchorPosMs = 0L
    private var anchorWallMs = 0L
    private var lastIsPlaying = false

    private val lyricsTicker = object : Runnable {
        override fun run() {
            val snap = PlaybackState.snapshot
            if (snap.currentSong != null && snap.isPlaying && !isUserSeeking) {
                val elapsed = estimatePositionMs(snap)
                updateSeekAndTime(elapsed, snap.durationMs)
                if (showingLyrics && currentLyrics.type == LyricsType.SYNCED) {
                    syncActiveLyricLine(elapsed)
                }
                handler.postDelayed(this, 160L)
            }
        }
    }

    private val importLyricsLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        val song = PlaybackState.snapshot.currentSong ?: return@registerForActivityResult
        if (uri == null) return@registerForActivityResult
        app.lyricsRepo.saveCustomLyricsFromUri(song.id, uri) { ok ->
            if (ok) {
                Toast.makeText(this, "Lyrics imported!", Toast.LENGTH_SHORT).show()
                loadLyricsFor(song)
                if (!showingLyrics) setLyricsMode(true, animate = true)
            } else {
                Toast.makeText(this, "Could not read lyrics file", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        app = LiteBeatApp.instance
        Dialogs.applyPlayerThemeAndSystemBars(this)
        super.onCreate(savedInstanceState)

        b = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(b.root)

        currentTransition = app.prefs.lyricTransition

        setupSwipeToDismiss()
        setupLyricsList()
        setupControls()
        setupArtSwipeGesture()

        showingLyrics = app.prefs.showLyricsOnOpen
        setLyricsMode(showingLyrics, animate = false)
        updateLyricStylePill()
    }

    override fun onStart() {
        super.onStart()
        PlaybackState.addListener(this)
        startTickerIfPlaying()
    }

    override fun onStop() {
        handler.removeCallbacks(lyricsTicker)
        PlaybackState.removeListener(this)
        super.onStop()
    }

    override fun finish() {
        super.finish()
        @Suppress("DEPRECATION")
        if (dismissedViaDrag) {
            overridePendingTransition(0, 0)
        } else {
            overridePendingTransition(R.anim.stay_still, R.anim.slide_down_out)
        }
    }

    private fun setupSwipeToDismiss() {
        b.swipeDismissRoot.onDragProgress = { progress ->
            b.playerDimBackdrop.alpha = (1f - progress).coerceIn(0f, 1f)
        }
        b.swipeDismissRoot.onDismissed = {
            dismissedViaDrag = true
            finish()
        }
        b.swipeDismissRoot.scrollableViewProvider = {
            if (!showingLyrics) null
            else when (currentLyrics.type) {
                LyricsType.SYNCED -> b.recyclerLyrics
                LyricsType.STATIC -> b.scrollStaticLyrics
                LyricsType.NONE -> null
            }
        }
        b.swipeDismissRoot.excludedTouchViewProvider = { b.seekBar }
    }

    private fun setupLyricsList() {
        lyricsLayoutManager = LinearLayoutManager(this)
        lyricsAdapter = LyricsAdapter(this) { line ->
            // Tap any lyric line to jump straight to that timestamp & resume smooth auto-scroll
            manualScrollPausedUntilMs = 0L
            MusicService.sendAction(this, MusicService.ACTION_SEEK_TO) {
                putExtra(MusicService.EXTRA_POSITION_MS, line.timeMs)
            }
            anchorPosMs = line.timeMs
            anchorWallMs = System.currentTimeMillis()
            syncActiveLyricLine(line.timeMs)
        }
        lyricsAdapter.setTransitionStyle(currentTransition)

        b.recyclerLyrics.layoutManager = lyricsLayoutManager
        b.recyclerLyrics.adapter = lyricsAdapter
        b.recyclerLyrics.itemAnimator = null

        // Pause auto-scroll for ~3s when the user manually scrolls through lyrics
        b.recyclerLyrics.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                    manualScrollPausedUntilMs = System.currentTimeMillis() + 3_000L
                }
            }
        })
    }

    private fun setupControls() {
        b.btnBack.setOnClickListener {
            b.swipeDismissRoot.animateCloseProgrammatic()
        }

        b.btnLyricsToggle.setOnClickListener {
            setLyricsMode(!showingLyrics, animate = true)
        }

        b.btnQueue.setOnClickListener {
            Dialogs.showQueueSheet(this)
        }

        b.btnSleepTimer.setOnClickListener {
            Dialogs.showSleepTimer(this)
        }

        b.btnPlayerMenu.setOnClickListener { anchor -> showPlayerMenu(anchor) }

        b.btnLyricStyle.setOnClickListener {
            currentTransition = currentTransition.next()
            app.prefs.lyricTransition = currentTransition
            lyricsAdapter.setTransitionStyle(currentTransition)
            updateLyricStylePill()
            Toast.makeText(this, "Lyrics style: ${currentTransition.label}", Toast.LENGTH_SHORT).show()
        }

        b.btnImportLyrics.setOnClickListener { launchLyricsPicker() }
        b.btnImportLyricsEmpty.setOnClickListener { launchLyricsPicker() }

        b.btnLyricsOffsetMinus.setOnClickListener { nudgeLyricOffset(-500) }
        b.btnLyricsOffsetPlus.setOnClickListener { nudgeLyricOffset(500) }

        b.btnFavorite.setOnClickListener {
            val song = PlaybackState.snapshot.currentSong ?: return@setOnClickListener
            val newFav = app.db.toggleFavorite(song.id)
            PlaybackState.update(PlaybackState.snapshot.copy(isFavorite = newFav))
        }

        b.btnPlayPause.setOnClickListener {
            MusicService.sendAction(this, MusicService.ACTION_TOGGLE_PLAY)
        }
        b.btnNext.setOnClickListener {
            MusicService.sendAction(this, MusicService.ACTION_NEXT)
        }
        b.btnPrev.setOnClickListener {
            MusicService.sendAction(this, MusicService.ACTION_PREV)
        }
        b.btnShuffle.setOnClickListener {
            MusicService.sendAction(this, MusicService.ACTION_TOGGLE_SHUFFLE)
        }
        b.btnRepeat.setOnClickListener {
            MusicService.sendAction(this, MusicService.ACTION_CYCLE_REPEAT)
        }

        b.tvSongTitle.isSelected = true

        b.seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                isUserSeeking = true
            }

            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    val dur = PlaybackState.snapshot.durationMs
                    val target = (dur * progress) / 1000L
                    b.tvElapsed.text = formatDuration(target)
                }
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                isUserSeeking = false
                manualScrollPausedUntilMs = 0L
                val dur = PlaybackState.snapshot.durationMs
                val target = (dur * (seekBar?.progress ?: 0)) / 1000L
                anchorPosMs = target
                anchorWallMs = System.currentTimeMillis()
                MusicService.sendAction(this@PlayerActivity, MusicService.ACTION_SEEK_TO) {
                    putExtra(MusicService.EXTRA_POSITION_MS, target)
                }
                if (showingLyrics && currentLyrics.type == LyricsType.SYNCED) {
                    syncActiveLyricLine(target)
                }
            }
        })
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupArtSwipeGesture() {
        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float
            ): Boolean {
                val start = e1 ?: return false
                val dx = e2.x - start.x
                val dy = e2.y - start.y
                if (abs(dx) > abs(dy) && abs(dx) > 100 && abs(velocityX) > 300) {
                    if (dx < 0) {
                        MusicService.sendAction(this@PlayerActivity, MusicService.ACTION_NEXT)
                    } else {
                        MusicService.sendAction(this@PlayerActivity, MusicService.ACTION_PREV)
                    }
                    return true
                }
                return false
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                setLyricsMode(true, animate = true)
                return true
            }
        })
        b.artContainer.setOnTouchListener { _, event ->
            detector.onTouchEvent(event)
            true
        }
    }

    private fun setLyricsMode(showLyrics: Boolean, animate: Boolean) {
        showingLyrics = showLyrics
        app.prefs.showLyricsOnOpen = showLyrics

        val showView = if (showLyrics) b.lyricsContainer else b.artContainer
        val hideView = if (showLyrics) b.artContainer else b.lyricsContainer

        showView.animate().cancel()
        hideView.animate().cancel()

        if (!animate) {
            showView.alpha = 1f
            showView.visibility = View.VISIBLE
            hideView.alpha = 1f
            hideView.visibility = View.GONE
        } else {
            showView.alpha = 0f
            showView.visibility = View.VISIBLE
            showView.animate()
                .alpha(1f)
                .setDuration(220L)
                .start()
            hideView.animate()
                .alpha(0f)
                .setDuration(170L)
                .withEndAction {
                    hideView.visibility = View.GONE
                    hideView.alpha = 1f
                }
                .start()
        }

        val tintAttr = if (showLyrics) R.attr.lbPrimary else R.attr.lbTextSecondary
        ImageViewCompat.setImageTintList(
            b.btnLyricsToggle,
            ColorStateList.valueOf(SongListAdapter.resolveAttrColor(this, tintAttr))
        )

        if (showLyrics && currentLyrics.type == LyricsType.SYNCED) {
            manualScrollPausedUntilMs = 0L
            syncActiveLyricLine(estimatePositionMs(PlaybackState.snapshot))
        }
    }

    private fun updateLyricStylePill() {
        b.btnLyricStyle.text = currentTransition.label
    }

    private fun launchLyricsPicker() {
        importLyricsLauncher.launch(arrayOf("*/*"))
    }

    private fun nudgeLyricOffset(deltaMs: Int) {
        val song = PlaybackState.snapshot.currentSong ?: return
        userOffsetMs = (userOffsetMs + deltaMs).coerceIn(-30_000, 30_000)
        app.db.setLyricOffsetMs(song.id, userOffsetMs)
        updateOffsetLabel()
        manualScrollPausedUntilMs = 0L
        syncActiveLyricLine(estimatePositionMs(PlaybackState.snapshot))
    }

    private fun updateOffsetLabel() {
        val sec = userOffsetMs / 1000f
        b.tvLyricsOffset.text = String.format(java.util.Locale.US, "%+.1fs", sec)
    }

    private fun showPlayerMenu(anchor: View) {
        val song = PlaybackState.snapshot.currentSong ?: return
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 5, 0, "View Up Next queue")
        popup.menu.add(0, 1, 1, "Add to playlist")
        popup.menu.add(0, 2, 2, "Import .lrc / .txt lyrics")
        if (app.lyricsRepo.hasCustomLyrics(song.id)) {
            popup.menu.add(0, 3, 3, getString(R.string.action_reset_lyrics))
        }
        popup.menu.add(0, 4, 4, "Switch theme")
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                5 -> Dialogs.showQueueSheet(this)
                1 -> Dialogs.showAddToPlaylist(this, song)
                2 -> launchLyricsPicker()
                3 -> {
                    app.lyricsRepo.deleteCustomLyrics(song.id)
                    loadLyricsFor(song)
                    Toast.makeText(this, "Custom lyrics cleared", Toast.LENGTH_SHORT).show()
                }
                4 -> Dialogs.showThemePicker(this) { recreate() }
            }
            true
        }
        popup.show()
    }

    override fun onPlaybackChanged(snapshot: PlaybackSnapshot) {
        val song = snapshot.currentSong
        if (song == null) {
            dismissedViaDrag = true
            finish()
            return
        }

        anchorPosMs = snapshot.positionMs
        anchorWallMs = System.currentTimeMillis()
        lastIsPlaying = snapshot.isPlaying

        if (currentSongId != song.id) {
            currentSongId = song.id
            manualScrollPausedUntilMs = 0L
            b.tvSongTitle.text = song.title
            b.tvSongArtist.text = "${song.artist} · ${song.album}"
            app.artLoader.load(song, b.ivAlbumArt, artSizePx)
            loadLyricsFor(song)
        }

        b.btnPlayPause.setImageResource(
            if (snapshot.isPlaying) R.drawable.ic_pause else R.drawable.ic_play
        )

        val favColor = SongListAdapter.resolveAttrColor(
            this,
            if (snapshot.isFavorite) R.attr.lbFavorite else R.attr.lbTextSecondary
        )
        b.btnFavorite.setImageResource(
            if (snapshot.isFavorite) R.drawable.ic_heart_filled else R.drawable.ic_heart_outline
        )
        ImageViewCompat.setImageTintList(b.btnFavorite, ColorStateList.valueOf(favColor))

        val shuffleColor = SongListAdapter.resolveAttrColor(
            this,
            if (snapshot.shuffleEnabled) R.attr.lbPrimary else R.attr.lbTextTertiary
        )
        ImageViewCompat.setImageTintList(b.btnShuffle, ColorStateList.valueOf(shuffleColor))

        b.btnRepeat.setImageResource(
            if (snapshot.repeatMode == RepeatMode.ONE) R.drawable.ic_repeat_one else R.drawable.ic_repeat
        )
        val repeatColor = SongListAdapter.resolveAttrColor(
            this,
            if (snapshot.repeatMode == RepeatMode.OFF) R.attr.lbTextTertiary else R.attr.lbPrimary
        )
        ImageViewCompat.setImageTintList(b.btnRepeat, ColorStateList.valueOf(repeatColor))

        // Sleep timer header badge
        when {
            snapshot.sleepEndOfTrack -> {
                b.tvTimerBadge.visibility = View.VISIBLE
                b.tvTimerBadge.text = "Timer: end of song"
                ImageViewCompat.setImageTintList(
                    b.btnSleepTimer,
                    ColorStateList.valueOf(SongListAdapter.resolveAttrColor(this, R.attr.lbPrimary))
                )
            }
            snapshot.sleepRemainingMs > 0L -> {
                b.tvTimerBadge.visibility = View.VISIBLE
                b.tvTimerBadge.text = "Sleep in ${Dialogs.formatRemainingMs(snapshot.sleepRemainingMs)}"
                ImageViewCompat.setImageTintList(
                    b.btnSleepTimer,
                    ColorStateList.valueOf(SongListAdapter.resolveAttrColor(this, R.attr.lbPrimary))
                )
            }
            else -> {
                b.tvTimerBadge.visibility = View.GONE
                ImageViewCompat.setImageTintList(
                    b.btnSleepTimer,
                    ColorStateList.valueOf(SongListAdapter.resolveAttrColor(this, R.attr.lbTextSecondary))
                )
            }
        }

        if (!isUserSeeking) {
            updateSeekAndTime(snapshot.positionMs, snapshot.durationMs)
        }
        startTickerIfPlaying()
    }

    private fun loadLyricsFor(song: Song) {
        val requestedId = song.id
        app.lyricsRepo.loadAsync(song) { data, savedOffset ->
            if (currentSongId != requestedId) return@loadAsync
            currentLyrics = data
            userOffsetMs = savedOffset
            updateOffsetLabel()

            val showSyncedControls = data.type == LyricsType.SYNCED
            b.btnLyricStyle.visibility = if (showSyncedControls) View.VISIBLE else View.GONE
            b.btnLyricsOffsetMinus.visibility = if (showSyncedControls) View.VISIBLE else View.GONE
            b.tvLyricsOffset.visibility = if (showSyncedControls) View.VISIBLE else View.GONE
            b.btnLyricsOffsetPlus.visibility = if (showSyncedControls) View.VISIBLE else View.GONE

            when (data.type) {
                LyricsType.SYNCED -> {
                    b.tvLyricsBadge.text = if (data.isCustom) "CUSTOM" else "SYNCED"
                    b.recyclerLyrics.visibility = View.VISIBLE
                    b.scrollStaticLyrics.visibility = View.GONE
                    b.lyricsEmptyState.visibility = View.GONE
                    lyricsAdapter.submit(data.lines)
                    b.recyclerLyrics.post {
                        syncActiveLyricLine(estimatePositionMs(PlaybackState.snapshot))
                    }
                }
                LyricsType.STATIC -> {
                    b.tvLyricsBadge.text = if (data.isCustom) "CUSTOM" else "STATIC"
                    b.recyclerLyrics.visibility = View.GONE
                    b.scrollStaticLyrics.visibility = View.VISIBLE
                    b.lyricsEmptyState.visibility = View.GONE
                    b.tvStaticLyrics.text = data.staticText
                }
                LyricsType.NONE -> {
                    b.tvLyricsBadge.text = getString(R.string.action_lyrics).uppercase()
                    b.recyclerLyrics.visibility = View.GONE
                    b.scrollStaticLyrics.visibility = View.GONE
                    b.lyricsEmptyState.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun syncActiveLyricLine(posMs: Long) {
        val lines = currentLyrics.lines
        if (lines.isEmpty()) return
        val totalOffset = currentLyrics.baseOffsetMs + userOffsetMs
        val idx = LrcParser.findActiveLineIndex(lines, posMs, totalOffset)
        if (lyricsAdapter.setActiveIndex(idx) && idx in lines.indices) {
            if (System.currentTimeMillis() >= manualScrollPausedUntilMs) {
                smoothCenterScroll(idx)
            }
        }
    }

    private fun smoothCenterScroll(position: Int) {
        val msPerPx = when (currentTransition) {
            LyricTransition.GLIDE -> 115f
            LyricTransition.LIFT -> 100f
            LyricTransition.FOCUS -> 140f
        }
        val scroller = object : LinearSmoothScroller(this) {
            override fun calculateDtToFit(
                viewStart: Int,
                viewEnd: Int,
                boxStart: Int,
                boxEnd: Int,
                snapPreference: Int
            ): Int = (boxStart + (boxEnd - boxStart) / 2) - (viewStart + (viewEnd - viewStart) / 2)

            override fun calculateSpeedPerPixel(displayMetrics: DisplayMetrics): Float =
                msPerPx / displayMetrics.densityDpi
        }
        scroller.targetPosition = position
        lyricsLayoutManager.startSmoothScroll(scroller)
    }

    private fun updateSeekAndTime(posMs: Long, durMs: Long) {
        val safeDur = durMs.coerceAtLeast(1L)
        val clamped = posMs.coerceIn(0L, safeDur)
        b.tvElapsed.text = formatDuration(clamped)
        b.tvDuration.text = formatDuration(durMs)
        b.seekBar.progress = ((clamped * 1000L) / safeDur).toInt().coerceIn(0, 1000)
    }

    private fun estimatePositionMs(snap: PlaybackSnapshot): Long {
        if (!lastIsPlaying) return snap.positionMs
        val delta = (System.currentTimeMillis() - anchorWallMs).coerceIn(0L, 1_500L)
        return (anchorPosMs + delta).coerceIn(0L, snap.durationMs.coerceAtLeast(0L))
    }

    private fun startTickerIfPlaying() {
        handler.removeCallbacks(lyricsTicker)
        if (PlaybackState.snapshot.isPlaying) {
            handler.postDelayed(lyricsTicker, 160L)
        }
    }
}

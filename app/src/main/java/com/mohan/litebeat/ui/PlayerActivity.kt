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
import com.mohan.litebeat.LiteBeatApp
import com.mohan.litebeat.R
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
    private var userOffsetMs: Int = 0
    private var isUserSeeking = false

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
                handler.postDelayed(this, 180L)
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
                if (!showingLyrics) setLyricsMode(true)
            } else {
                Toast.makeText(this, "Could not read lyrics file", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        app = LiteBeatApp.instance
        Dialogs.applyThemeAndSystemBars(this)
        super.onCreate(savedInstanceState)

        b = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(b.root)

        setupLyricsList()
        setupControls()
        setupArtSwipeGesture()

        showingLyrics = app.prefs.showLyricsOnOpen
        setLyricsMode(showingLyrics)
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
        overridePendingTransition(R.anim.stay_still, R.anim.slide_down_out)
    }

    private fun setupLyricsList() {
        lyricsLayoutManager = LinearLayoutManager(this)
        lyricsAdapter = LyricsAdapter(this) { line ->
            // Tap any lyric line to jump straight to that timestamp
            MusicService.sendAction(this, MusicService.ACTION_SEEK_TO) {
                putExtra(MusicService.EXTRA_POSITION_MS, line.timeMs)
            }
            anchorPosMs = line.timeMs
            anchorWallMs = System.currentTimeMillis()
        }
        b.recyclerLyrics.layoutManager = lyricsLayoutManager
        b.recyclerLyrics.adapter = lyricsAdapter
        b.recyclerLyrics.itemAnimator = null
    }

    private fun setupControls() {
        b.btnBack.setOnClickListener { finish() }

        b.btnLyricsToggle.setOnClickListener {
            setLyricsMode(!showingLyrics)
        }

        b.btnSleepTimer.setOnClickListener {
            Dialogs.showSleepTimer(this)
        }

        b.btnPlayerMenu.setOnClickListener { anchor -> showPlayerMenu(anchor) }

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
                setLyricsMode(true)
                return true
            }
        })
        b.artContainer.setOnTouchListener { _, event ->
            detector.onTouchEvent(event)
            true
        }
    }

    private fun setLyricsMode(showLyrics: Boolean) {
        showingLyrics = showLyrics
        app.prefs.showLyricsOnOpen = showLyrics

        b.artContainer.visibility = if (showLyrics) View.GONE else View.VISIBLE
        b.lyricsContainer.visibility = if (showLyrics) View.VISIBLE else View.GONE

        val tintAttr = if (showLyrics) R.attr.lbPrimary else R.attr.lbTextSecondary
        ImageViewCompat.setImageTintList(
            b.btnLyricsToggle,
            ColorStateList.valueOf(SongListAdapter.resolveAttrColor(this, tintAttr))
        )

        if (showLyrics && currentLyrics.type == LyricsType.SYNCED) {
            syncActiveLyricLine(estimatePositionMs(PlaybackState.snapshot))
        }
    }

    private fun launchLyricsPicker() {
        importLyricsLauncher.launch(arrayOf("*/*"))
    }

    private fun nudgeLyricOffset(deltaMs: Int) {
        val song = PlaybackState.snapshot.currentSong ?: return
        userOffsetMs = (userOffsetMs + deltaMs).coerceIn(-30_000, 30_000)
        app.db.setLyricOffsetMs(song.id, userOffsetMs)
        updateOffsetLabel()
        syncActiveLyricLine(estimatePositionMs(PlaybackState.snapshot))
    }

    private fun updateOffsetLabel() {
        val sec = userOffsetMs / 1000f
        b.tvLyricsOffset.text = String.format(java.util.Locale.US, "%+.1fs", sec)
    }

    private fun showPlayerMenu(anchor: View) {
        val song = PlaybackState.snapshot.currentSong ?: return
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, "Add to playlist")
        popup.menu.add(0, 2, 1, "Import .lrc / .txt lyrics")
        if (app.lyricsRepo.hasCustomLyrics(song.id)) {
            popup.menu.add(0, 3, 2, getString(R.string.action_reset_lyrics))
        }
        popup.menu.add(0, 4, 3, "Switch theme")
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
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
        val song = snapshot.currentSong ?: return

        anchorPosMs = snapshot.positionMs
        anchorWallMs = System.currentTimeMillis()
        lastIsPlaying = snapshot.isPlaying

        if (currentSongId != song.id) {
            currentSongId = song.id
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

            val showOffset = data.type == LyricsType.SYNCED
            b.btnLyricsOffsetMinus.visibility = if (showOffset) View.VISIBLE else View.GONE
            b.tvLyricsOffset.visibility = if (showOffset) View.VISIBLE else View.GONE
            b.btnLyricsOffsetPlus.visibility = if (showOffset) View.VISIBLE else View.GONE

            when (data.type) {
                LyricsType.SYNCED -> {
                    b.tvLyricsBadge.text = if (data.isCustom) "CUSTOM · SYNCED" else getString(R.string.lyrics_synced_badge)
                    b.recyclerLyrics.visibility = View.VISIBLE
                    b.scrollStaticLyrics.visibility = View.GONE
                    b.lyricsEmptyState.visibility = View.GONE
                    lyricsAdapter.submit(data.lines)
                    syncActiveLyricLine(estimatePositionMs(PlaybackState.snapshot))
                }
                LyricsType.STATIC -> {
                    b.tvLyricsBadge.text = if (data.isCustom) "CUSTOM · STATIC" else getString(R.string.lyrics_static_badge)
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
            smoothCenterScroll(idx)
        }
    }

    private fun smoothCenterScroll(position: Int) {
        val scroller = object : LinearSmoothScroller(this) {
            override fun calculateDtToFit(
                viewStart: Int,
                viewEnd: Int,
                boxStart: Int,
                boxEnd: Int,
                snapPreference: Int
            ): Int = (boxStart + (boxEnd - boxStart) / 2) - (viewStart + (viewEnd - viewStart) / 2)

            override fun calculateSpeedPerPixel(displayMetrics: DisplayMetrics): Float =
                90f / displayMetrics.densityDpi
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
            handler.postDelayed(lyricsTicker, 180L)
        }
    }
}

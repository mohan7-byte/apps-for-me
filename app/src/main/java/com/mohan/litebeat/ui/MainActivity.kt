package com.mohan.litebeat.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.PopupMenu
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.mohan.litebeat.LiteBeatApp
import com.mohan.litebeat.R
import com.mohan.litebeat.data.Playlist
import com.mohan.litebeat.data.Song
import com.mohan.litebeat.databinding.ActivityMainBinding
import com.mohan.litebeat.playback.MusicService
import com.mohan.litebeat.playback.PlaybackSnapshot
import com.mohan.litebeat.playback.PlaybackState
import com.mohan.litebeat.ui.adapters.LibraryRow
import com.mohan.litebeat.ui.adapters.PlaylistAdapter
import com.mohan.litebeat.ui.adapters.SongListAdapter

class MainActivity : AppCompatActivity(), PlaybackState.Listener {

    private lateinit var b: ActivityMainBinding
    private lateinit var app: LiteBeatApp
    private lateinit var songAdapter: SongListAdapter
    private lateinit var playlistAdapter: PlaylistAdapter

    private var currentTab = Tab.SONGS
    private var searchQuery = ""
    private var allSongs: List<Song> = emptyList()
    private var activeDisplayedSongs: List<Song> = emptyList()
    private var miniArtSongId: Long = -1L
    private var lastAppliedThemeValue: Int = -1
    private var lastStatsVersion: Int = 0
    private val miniThumbPx by lazy { (resources.displayMetrics.density * 48).toInt() }

    private enum class Tab { SONGS, TOP, FAVORITES, PLAYLISTS }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (hasAudioPermission()) {
            loadLibrary()
        } else {
            showPermissionState()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        app = LiteBeatApp.instance
        lastAppliedThemeValue = app.prefs.theme.value
        Dialogs.applyThemeAndSystemBars(this)
        super.onCreate(savedInstanceState)

        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        setupAdapters()
        setupTopBar()
        setupQuickActions()
        setupMiniPlayer()
        setupBottomNav()

        if (hasAudioPermission()) {
            loadLibrary()
        } else {
            requestAudioPermission()
            showPermissionState()
        }
    }

    override fun onStart() {
        super.onStart()
        PlaybackState.addListener(this)
    }

    override fun onResume() {
        super.onResume()
        if (lastAppliedThemeValue != app.prefs.theme.value) {
            recreate()
            return
        }
        if (hasAudioPermission() && allSongs.isNotEmpty()) {
            renderCurrentTab()
        }
    }

    override fun onStop() {
        PlaybackState.removeListener(this)
        super.onStop()
    }

    private fun hasAudioPermission(): Boolean {
        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            applicationInfo.targetSdkVersion >= Build.VERSION_CODES.TIRAMISU
        ) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestAudioPermission() {
        val perms = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            applicationInfo.targetSdkVersion >= Build.VERSION_CODES.TIRAMISU
        ) {
            perms.add(Manifest.permission.READ_MEDIA_AUDIO)
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            perms.add(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        permissionLauncher.launch(perms.toTypedArray())
    }

    private fun setupAdapters() {
        songAdapter = SongListAdapter(
            context = this,
            onSongClick = { song, backingQueue ->
                val idx = backingQueue.indexOfFirst { it.id == song.id }.coerceAtLeast(0)
                MusicService.playQueue(this, backingQueue, idx)
            },
            onMoreClick = { song, anchor -> showSongMenu(song, anchor) }
        )

        playlistAdapter = PlaylistAdapter(
            onClick = { playlist ->
                startActivity(
                    Intent(this, PlaylistDetailActivity::class.java)
                        .putExtra(PlaylistDetailActivity.EXTRA_PLAYLIST_ID, playlist.id)
                )
            },
            onMoreClick = { playlist, anchor -> showPlaylistMenu(playlist, anchor) }
        )

        b.recyclerMain.layoutManager = LinearLayoutManager(this)
        b.recyclerMain.itemAnimator = null // Keeps scrolling silky-smooth at 60fps on low-RAM phones
        b.recyclerMain.adapter = songAdapter
    }

    private fun setupTopBar() {
        b.btnSearchToggle.setOnClickListener {
            val showing = b.searchContainer.visibility == View.VISIBLE
            if (showing) {
                b.etSearch.setText("")
                searchQuery = ""
                b.searchContainer.visibility = View.GONE
                renderCurrentTab()
            } else {
                b.searchContainer.visibility = View.VISIBLE
                b.etSearch.requestFocus()
            }
        }

        b.btnClearSearch.setOnClickListener {
            b.etSearch.setText("")
            searchQuery = ""
            b.searchContainer.visibility = View.GONE
            renderCurrentTab()
        }

        b.etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                searchQuery = s?.toString()?.trim().orEmpty()
                if (currentTab == Tab.PLAYLISTS) {
                    currentTab = Tab.SONGS
                    b.bottomNav.selectedItemId = R.id.nav_songs
                }
                renderCurrentTab()
            }
        })

        b.btnSort.setOnClickListener {
            Dialogs.showSortDialog(this) { order ->
                allSongs = app.mediaRepo.sortCached(order)
                renderCurrentTab()
            }
        }

        b.btnTheme.setOnClickListener {
            Dialogs.showThemePicker(this) { recreate() }
        }

        b.btnSettings.setOnClickListener {
            Dialogs.showSettingsDialog(this) { loadLibrary() }
        }

        b.btnNewPlaylist.setOnClickListener {
            Dialogs.showTextInput(this, R.string.playlist_create_title, positiveText = "Create") { name ->
                app.db.createPlaylist(name)
                renderCurrentTab()
            }
        }
    }

    private fun setupQuickActions() {
        b.btnPlayAll.setOnClickListener {
            if (activeDisplayedSongs.isNotEmpty()) {
                MusicService.playQueue(this, activeDisplayedSongs, 0, shuffle = false)
            }
        }
        b.btnShuffleAll.setOnClickListener {
            if (activeDisplayedSongs.isNotEmpty()) {
                val startIdx = (0 until activeDisplayedSongs.size).random()
                MusicService.playQueue(this, activeDisplayedSongs, startIdx, shuffle = true)
            }
        }
    }

    private fun setupMiniPlayer() {
        b.miniPlayer.onSwipeDismiss = {
            b.miniPlayer.visibility = View.GONE
            miniArtSongId = -1L
            app.prefs.lastSongId = -1L
            app.prefs.lastPositionMs = 0
            MusicService.sendAction(this, MusicService.ACTION_STOP)
            PlaybackState.update(
                PlaybackSnapshot(
                    shuffleEnabled = app.prefs.shuffleEnabled,
                    repeatMode = app.prefs.repeatMode,
                    statsVersion = PlaybackState.currentStatsVersion(),
                    queueVersion = PlaybackState.currentQueueVersion()
                )
            )
        }
        b.miniPlayer.setOnClickListener {
            startActivity(Intent(this, PlayerActivity::class.java))
            @Suppress("DEPRECATION")
            overridePendingTransition(R.anim.slide_up_in, R.anim.stay_still)
        }
        b.btnMiniPlayPause.setOnClickListener {
            MusicService.sendAction(this, MusicService.ACTION_TOGGLE_PLAY)
        }
        b.btnMiniNext.setOnClickListener {
            MusicService.sendAction(this, MusicService.ACTION_NEXT)
        }
        b.btnMiniFav.setOnClickListener {
            val song = PlaybackState.snapshot.currentSong ?: return@setOnClickListener
            val fav = app.db.toggleFavorite(song.id)
            updateFavIcon(fav)
            PlaybackState.update(PlaybackState.snapshot.copy(isFavorite = fav))
            if (currentTab == Tab.FAVORITES || currentTab == Tab.SONGS) {
                renderCurrentTab()
            }
        }
    }

    private fun setupBottomNav() {
        b.bottomNav.setOnItemSelectedListener { item ->
            currentTab = when (item.itemId) {
                R.id.nav_songs -> Tab.SONGS
                R.id.nav_top -> Tab.TOP
                R.id.nav_favorites -> Tab.FAVORITES
                R.id.nav_playlists -> Tab.PLAYLISTS
                else -> Tab.SONGS
            }
            renderCurrentTab()
            true
        }
    }

    private fun loadLibrary() {
        app.mediaRepo.scanAsync { songs ->
            allSongs = songs
            renderCurrentTab()
            // Restore last played song info in mini player without auto-playing
            if (PlaybackState.snapshot.currentSong == null && app.prefs.lastSongId > 0L) {
                val saved = songs.firstOrNull { it.id == app.prefs.lastSongId }
                if (saved != null) {
                    val savedIdx = songs.indexOfFirst { it.id == saved.id }.coerceAtLeast(0)
                    PlaybackState.activeQueue = songs
                    val qv = PlaybackState.bumpQueueVersion()
                    PlaybackState.update(
                        PlaybackState.snapshot.copy(
                            currentSong = saved,
                            positionMs = app.prefs.lastPositionMs.toLong(),
                            durationMs = saved.durationMs,
                            isFavorite = app.db.isFavorite(saved.id),
                            shuffleEnabled = app.prefs.shuffleEnabled,
                            repeatMode = app.prefs.repeatMode,
                            queueIndex = savedIdx,
                            queueSize = songs.size,
                            queueVersion = qv
                        )
                    )
                }
            }
        }
    }

    private fun renderCurrentTab() {
        if (!hasAudioPermission()) {
            showPermissionState()
            return
        }

        b.btnSort.visibility = if (currentTab == Tab.SONGS) View.VISIBLE else View.GONE
        b.playlistHeaderRow.visibility = if (currentTab == Tab.PLAYLISTS) View.VISIBLE else View.GONE

        when (currentTab) {
            Tab.SONGS -> {
                b.tvAppTitle.text = getString(R.string.app_name)
                b.recyclerMain.adapter = songAdapter
                val filtered = filterByQuery(allSongs)
                activeDisplayedSongs = filtered
                val favIds = app.db.getFavoriteIds()
                b.quickActionsRow.visibility = if (filtered.isNotEmpty()) View.VISIBLE else View.GONE
                b.tvTrackCount.text = if (filtered.size == 1) "1 song" else "${filtered.size} songs"

                if (filtered.isEmpty()) {
                    showEmpty(
                        R.drawable.ic_music_note,
                        getString(if (searchQuery.isNotEmpty()) R.string.empty_search else R.string.empty_songs)
                    )
                } else {
                    hideEmpty()
                    songAdapter.submitSongs(filtered, favIds)
                }
            }

            Tab.TOP -> {
                b.tvAppTitle.text = "Top Tracks"
                b.recyclerMain.adapter = songAdapter
                val songMap = allSongs.associateBy { it.id }
                val favIds = app.db.getFavoriteIds()
                val mostPlayed = app.db.getMostPlayed(40).mapNotNull { (id, count) ->
                    songMap[id]?.let { it to count }
                }.filter { matchesQuery(it.first) }

                val recentlyPlayed = app.db.getRecentlyPlayed(25).mapNotNull { (id, _) ->
                    songMap[id]
                }.filter { matchesQuery(it) }

                val rows = ArrayList<LibraryRow>()
                val backingQueue = ArrayList<Song>()
                val seenIds = HashSet<Long>()

                if (mostPlayed.isNotEmpty()) {
                    rows.add(LibraryRow.Header(getString(R.string.section_most_played), "${mostPlayed.size} tracks"))
                    mostPlayed.forEach { (song, count) ->
                        val label = if (count == 1) "1 play" else "$count plays"
                        rows.add(LibraryRow.SongItem(song, badgeText = label, isFavorite = favIds.contains(song.id)))
                        if (seenIds.add(song.id)) backingQueue.add(song)
                    }
                }

                if (recentlyPlayed.isNotEmpty()) {
                    rows.add(LibraryRow.Header(getString(R.string.section_recently_played), "History"))
                    recentlyPlayed.forEach { song ->
                        rows.add(LibraryRow.SongItem(song, isFavorite = favIds.contains(song.id)))
                        if (seenIds.add(song.id)) backingQueue.add(song)
                    }
                }

                activeDisplayedSongs = backingQueue
                b.quickActionsRow.visibility = if (backingQueue.isNotEmpty()) View.VISIBLE else View.GONE
                b.tvTrackCount.text = if (mostPlayed.isNotEmpty()) "${mostPlayed.size} ranked" else ""

                if (rows.isEmpty()) {
                    showEmpty(R.drawable.ic_trending, getString(R.string.empty_top))
                } else {
                    hideEmpty()
                    songAdapter.submitRows(rows, backingQueue)
                }
            }

            Tab.FAVORITES -> {
                b.tvAppTitle.text = getString(R.string.nav_favorites)
                b.recyclerMain.adapter = songAdapter
                val favIds = app.db.getFavoriteIds()
                val favSongs = filterByQuery(allSongs.filter { favIds.contains(it.id) })
                activeDisplayedSongs = favSongs
                b.quickActionsRow.visibility = if (favSongs.isNotEmpty()) View.VISIBLE else View.GONE
                b.tvTrackCount.text = if (favSongs.size == 1) "1 song" else "${favSongs.size} songs"

                if (favSongs.isEmpty()) {
                    showEmpty(R.drawable.ic_heart_outline, getString(R.string.empty_favorites))
                } else {
                    hideEmpty()
                    songAdapter.submitSongs(favSongs, favIds)
                }
            }

            Tab.PLAYLISTS -> {
                b.tvAppTitle.text = getString(R.string.nav_playlists)
                b.quickActionsRow.visibility = View.GONE
                b.recyclerMain.adapter = playlistAdapter
                val playlists = app.db.getPlaylists()
                if (playlists.isEmpty()) {
                    showEmpty(R.drawable.ic_playlist, getString(R.string.empty_playlists))
                } else {
                    hideEmpty()
                    playlistAdapter.submit(playlists)
                }
            }
        }

        PlaybackState.snapshot.currentSong?.id?.let { songAdapter.setActiveSongId(it) }
    }

    private fun filterByQuery(list: List<Song>): List<Song> {
        if (searchQuery.isEmpty()) return list
        return list.filter { matchesQuery(it) }
    }

    private fun matchesQuery(song: Song): Boolean {
        if (searchQuery.isEmpty()) return true
        val q = searchQuery.lowercase()
        return song.title.lowercase().contains(q) ||
            song.artist.lowercase().contains(q) ||
            song.album.lowercase().contains(q)
    }

    private fun showPermissionState() {
        b.quickActionsRow.visibility = View.GONE
        b.playlistHeaderRow.visibility = View.GONE
        b.recyclerMain.visibility = View.GONE
        b.emptyState.visibility = View.VISIBLE
        b.ivEmptyIcon.setImageResource(R.drawable.ic_music_note)
        b.tvEmptyTitle.visibility = View.VISIBLE
        b.tvEmptyTitle.text = getString(R.string.permission_title)
        b.tvEmptyMessage.text = getString(R.string.permission_body)
        b.btnEmptyAction.visibility = View.VISIBLE
        b.btnEmptyAction.setOnClickListener { requestAudioPermission() }
    }

    private fun showEmpty(iconRes: Int, message: String) {
        b.recyclerMain.visibility = View.GONE
        b.emptyState.visibility = View.VISIBLE
        b.ivEmptyIcon.setImageResource(iconRes)
        b.tvEmptyTitle.visibility = View.GONE
        b.btnEmptyAction.visibility = View.GONE
        b.tvEmptyMessage.text = message
    }

    private fun hideEmpty() {
        b.emptyState.visibility = View.GONE
        b.recyclerMain.visibility = View.VISIBLE
    }

    private fun showSongMenu(song: Song, anchor: View) {
        val isFav = app.db.isFavorite(song.id)
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, "Play now")
        popup.menu.add(0, 4, 1, "Play next")
        popup.menu.add(0, 5, 2, "Add to queue")
        popup.menu.add(0, 2, 3, if (isFav) "Remove from Favorites" else "Add to Favorites")
        popup.menu.add(0, 3, 4, "Add to playlist")
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> {
                    val idx = activeDisplayedSongs.indexOfFirst { it.id == song.id }
                    if (idx >= 0) {
                        MusicService.playQueue(this, activeDisplayedSongs, idx)
                    } else {
                        MusicService.playQueue(this, listOf(song), 0)
                    }
                }
                2 -> {
                    val newFav = app.db.toggleFavorite(song.id)
                    if (PlaybackState.snapshot.currentSong?.id == song.id) {
                        PlaybackState.update(PlaybackState.snapshot.copy(isFavorite = newFav))
                    }
                    renderCurrentTab()
                    Toast.makeText(
                        this,
                        if (newFav) "Added to Favorites" else "Removed from Favorites",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                3 -> Dialogs.showAddToPlaylist(this, song) {
                    if (currentTab == Tab.PLAYLISTS) renderCurrentTab()
                }
                4 -> {
                    MusicService.playNext(this, song)
                    Toast.makeText(this, "Playing next", Toast.LENGTH_SHORT).show()
                }
                5 -> {
                    MusicService.addToQueue(this, song)
                    Toast.makeText(this, "Added to queue", Toast.LENGTH_SHORT).show()
                }
            }
            true
        }
        popup.show()
    }

    private fun showPlaylistMenu(playlist: Playlist, anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, "Open")
        popup.menu.add(0, 2, 1, "Rename")
        popup.menu.add(0, 3, 2, "Delete")
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> startActivity(
                    Intent(this, PlaylistDetailActivity::class.java)
                        .putExtra(PlaylistDetailActivity.EXTRA_PLAYLIST_ID, playlist.id)
                )
                2 -> Dialogs.showTextInput(
                    this,
                    R.string.playlist_rename_title,
                    initialText = playlist.name
                ) { newName ->
                    app.db.renamePlaylist(playlist.id, newName)
                    renderCurrentTab()
                }
                3 -> MaterialAlertDialogBuilder(this)
                    .setTitle("Delete Playlist")
                    .setMessage(getString(R.string.playlist_delete_confirm, playlist.name))
                    .setPositiveButton("Delete") { _, _ ->
                        app.db.deletePlaylist(playlist.id)
                        renderCurrentTab()
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            true
        }
        popup.show()
    }

    override fun onPlaybackChanged(snapshot: PlaybackSnapshot) {
        val song = snapshot.currentSong
        if (song == null) {
            b.miniPlayer.visibility = View.GONE
            return
        }
        b.miniPlayer.visibility = View.VISIBLE
        b.tvMiniTitle.text = song.title
        b.tvMiniArtist.text = song.artist
        b.btnMiniPlayPause.setImageResource(
            if (snapshot.isPlaying) R.drawable.ic_pause else R.drawable.ic_play
        )
        updateFavIcon(snapshot.isFavorite)
        songAdapter.setActiveSongId(song.id)

        if (miniArtSongId != song.id) {
            miniArtSongId = song.id
            app.artLoader.load(song, b.ivMiniArt, miniThumbPx)
        }

        val max = snapshot.durationMs.coerceAtLeast(1L)
        b.miniProgress.progress = ((snapshot.positionMs * 1000L) / max).toInt().coerceIn(0, 1000)

        // Refresh Top tab only when a play count or history entry actually changes
        if (lastStatsVersion != snapshot.statsVersion) {
            lastStatsVersion = snapshot.statsVersion
            if (currentTab == Tab.TOP) {
                renderCurrentTab()
            }
        }
    }

    private fun updateFavIcon(isFav: Boolean) {
        b.btnMiniFav.setImageResource(
            if (isFav) R.drawable.ic_heart_filled else R.drawable.ic_heart_outline
        )
        val tintAttr = if (isFav) R.attr.lbFavorite else R.attr.lbTextSecondary
        ImageViewCompat.setImageTintList(
            b.btnMiniFav,
            ColorStateList.valueOf(SongListAdapter.resolveAttrColor(this, tintAttr))
        )
    }
}

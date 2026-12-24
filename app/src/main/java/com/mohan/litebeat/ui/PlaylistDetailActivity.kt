package com.mohan.litebeat.ui

import android.os.Bundle
import android.view.View
import android.widget.PopupMenu
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.mohan.litebeat.LiteBeatApp
import com.mohan.litebeat.R
import com.mohan.litebeat.data.Song
import com.mohan.litebeat.databinding.ActivityPlaylistDetailBinding
import com.mohan.litebeat.playback.MusicService
import com.mohan.litebeat.playback.PlaybackSnapshot
import com.mohan.litebeat.playback.PlaybackState
import com.mohan.litebeat.ui.adapters.SongListAdapter

class PlaylistDetailActivity : AppCompatActivity(), PlaybackState.Listener {

    private lateinit var b: ActivityPlaylistDetailBinding
    private lateinit var app: LiteBeatApp
    private lateinit var adapter: SongListAdapter

    private var playlistId: Long = -1L
    private var songs: MutableList<Song> = ArrayList()

    override fun onCreate(savedInstanceState: Bundle?) {
        app = LiteBeatApp.instance
        Dialogs.applyThemeAndSystemBars(this)
        super.onCreate(savedInstanceState)

        playlistId = intent.getLongExtra(EXTRA_PLAYLIST_ID, -1L)
        if (playlistId <= 0L) {
            finish()
            return
        }

        b = ActivityPlaylistDetailBinding.inflate(layoutInflater)
        setContentView(b.root)

        adapter = SongListAdapter(
            context = this,
            onSongClick = { song, queue ->
                val idx = queue.indexOfFirst { it.id == song.id }.coerceAtLeast(0)
                MusicService.playQueue(this, queue, idx)
            },
            onMoreClick = { song, anchor -> showSongMenu(song, anchor) }
        )
        b.recyclerSongs.layoutManager = LinearLayoutManager(this)
        b.recyclerSongs.itemAnimator = null
        b.recyclerSongs.adapter = adapter

        b.btnBack.setOnClickListener { finish() }
        b.btnPlayAll.setOnClickListener {
            if (songs.isNotEmpty()) MusicService.playQueue(this, songs.toList(), 0, shuffle = false)
        }
        b.btnShuffleAll.setOnClickListener {
            if (songs.isNotEmpty()) {
                val start = (0 until songs.size).random()
                MusicService.playQueue(this, songs.toList(), start, shuffle = true)
            }
        }
        b.btnAddSongs.setOnClickListener { showAddSongsPicker() }
        b.btnPlaylistMore.setOnClickListener { showPlaylistMenu(it) }

        loadPlaylist()
    }

    override fun onStart() {
        super.onStart()
        PlaybackState.addListener(this)
    }

    override fun onStop() {
        PlaybackState.removeListener(this)
        super.onStop()
    }

    private fun loadPlaylist() {
        val pl = app.db.getPlaylistById(playlistId)
        if (pl == null) {
            finish()
            return
        }
        b.tvPlaylistName.text = pl.name

        val allMap = app.mediaRepo.getCachedSongs().associateBy { it.id }
        val ids = app.db.getPlaylistSongIds(playlistId)
        songs = ids.mapNotNull { allMap[it] }.toMutableList()
        val favIds = app.db.getFavoriteIds()

        b.tvPlaylistCount.text = if (songs.size == 1) "1 song" else "${songs.size} songs"
        if (songs.isEmpty()) {
            b.recyclerSongs.visibility = View.GONE
            b.tvEmptyPlaylist.visibility = View.VISIBLE
        } else {
            b.tvEmptyPlaylist.visibility = View.GONE
            b.recyclerSongs.visibility = View.VISIBLE
            adapter.submitSongs(songs, favIds)
        }
        PlaybackState.snapshot.currentSong?.id?.let { adapter.setActiveSongId(it) }
    }

    private fun showAddSongsPicker() {
        val all = app.mediaRepo.getCachedSongs()
        val existingIds = songs.map { it.id }.toSet()
        val candidates = all.filter { !existingIds.contains(it.id) }
        if (candidates.isEmpty()) {
            Toast.makeText(this, "All songs are already in this playlist", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = candidates.map { "${it.title} — ${it.artist}" }.toTypedArray()
        val checked = BooleanArray(candidates.size)

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.action_add_songs)
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton("Add") { _, _ ->
                val toAdd = candidates.filterIndexed { i, _ -> checked[i] }.map { it.id }
                if (toAdd.isNotEmpty()) {
                    app.db.addSongsToPlaylist(playlistId, toAdd)
                    loadPlaylist()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showSongMenu(song: Song, anchor: View) {
        val idx = songs.indexOfFirst { it.id == song.id }
        val isFav = app.db.isFavorite(song.id)
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, "Play now")
        popup.menu.add(0, 6, 1, "Play next")
        popup.menu.add(0, 7, 2, "Add to queue")
        popup.menu.add(0, 2, 3, if (isFav) "Remove from Favorites" else "Add to Favorites")
        if (idx > 0) popup.menu.add(0, 3, 4, "Move up")
        if (idx in 0 until songs.lastIndex) popup.menu.add(0, 4, 5, "Move down")
        popup.menu.add(0, 5, 6, "Remove from playlist")

        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> if (idx >= 0) MusicService.playQueue(this, songs.toList(), idx)
                6 -> {
                    MusicService.playNext(this, song)
                    Toast.makeText(this, "Playing next", Toast.LENGTH_SHORT).show()
                }
                7 -> {
                    MusicService.addToQueue(this, song)
                    Toast.makeText(this, "Added to queue", Toast.LENGTH_SHORT).show()
                }
                2 -> {
                    val newFav = app.db.toggleFavorite(song.id)
                    if (PlaybackState.snapshot.currentSong?.id == song.id) {
                        PlaybackState.update(PlaybackState.snapshot.copy(isFavorite = newFav))
                    }
                    loadPlaylist()
                }
                3 -> if (idx > 0) {
                    val tmp = songs[idx - 1]
                    songs[idx - 1] = songs[idx]
                    songs[idx] = tmp
                    app.db.savePlaylistOrder(playlistId, songs.map { it.id })
                    loadPlaylist()
                }
                4 -> if (idx in 0 until songs.lastIndex) {
                    val tmp = songs[idx + 1]
                    songs[idx + 1] = songs[idx]
                    songs[idx] = tmp
                    app.db.savePlaylistOrder(playlistId, songs.map { it.id })
                    loadPlaylist()
                }
                5 -> {
                    app.db.removeSongFromPlaylist(playlistId, song.id)
                    loadPlaylist()
                }
            }
            true
        }
        popup.show()
    }

    private fun showPlaylistMenu(anchor: View) {
        val pl = app.db.getPlaylistById(playlistId) ?: return
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, "Rename playlist")
        popup.menu.add(0, 2, 1, "Delete playlist")
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> Dialogs.showTextInput(
                    this,
                    R.string.playlist_rename_title,
                    initialText = pl.name
                ) { newName ->
                    app.db.renamePlaylist(playlistId, newName)
                    loadPlaylist()
                }
                2 -> MaterialAlertDialogBuilder(this)
                    .setTitle("Delete Playlist")
                    .setMessage(getString(R.string.playlist_delete_confirm, pl.name))
                    .setPositiveButton("Delete") { _, _ ->
                        app.db.deletePlaylist(playlistId)
                        finish()
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            true
        }
        popup.show()
    }

    override fun onPlaybackChanged(snapshot: PlaybackSnapshot) {
        snapshot.currentSong?.id?.let { adapter.setActiveSongId(it) }
    }

    companion object {
        const val EXTRA_PLAYLIST_ID = "playlist_id"
    }
}

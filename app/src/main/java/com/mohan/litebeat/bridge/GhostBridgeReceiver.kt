package com.mohan.litebeat.bridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.mohan.litebeat.LiteBeatApp
import com.mohan.litebeat.data.Song
import com.mohan.litebeat.playback.MusicService
import com.mohan.litebeat.playback.PlaybackState
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * Lightweight broadcast bridge allowing GhostBridge (com.ghostbridge.app) on the same
 * device to browse songs/playlists and start exact tracks over Bluetooth even while the
 * screen is completely off & locked.
 */
class GhostBridgeReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_BRIDGE_COMMAND) return
        val cmd = intent.getStringExtra(EXTRA_CMD) ?: return
        val reqId = intent.getStringExtra(EXTRA_REQ_ID).orEmpty()
        val pending = goAsync()

        executor.execute {
            try {
                val app = LiteBeatApp.instance
                when (cmd) {
                    "LIST_SONGS" -> {
                        val query = intent.getStringExtra("query")?.trim().orEmpty()
                        val offset = intent.getIntExtra("offset", 0).coerceAtLeast(0)
                        val limit = intent.getIntExtra("limit", 60).coerceIn(1, 150)
                        val all = getOrScanSongs(app)
                        val filtered = if (query.isEmpty()) {
                            all
                        } else {
                            all.filter {
                                it.title.contains(query, ignoreCase = true) ||
                                    it.artist.contains(query, ignoreCase = true) ||
                                    it.album.contains(query, ignoreCase = true)
                            }
                        }
                        val slice = filtered.drop(offset).take(limit)
                        val arr = JSONArray()
                        for (s in slice) arr.put(songToJson(s))
                        val resp = JSONObject()
                            .put("type", "SONGS")
                            .put("query", query)
                            .put("total", filtered.size)
                            .put("songs", arr)
                        sendResponse(context, reqId, resp)
                    }

                    "LIST_PLAYLISTS" -> {
                        val all = getOrScanSongs(app)
                        val favCount = app.db.getFavoriteIds().size
                        val mostPlayedCount = app.db.getMostPlayed(50).size
                        val arr = JSONArray()
                        arr.put(playlistJson(ID_ALL_SONGS, "All Songs", all.size))
                        arr.put(playlistJson(ID_FAVORITES, "Favorites", favCount))
                        arr.put(playlistJson(ID_MOST_PLAYED, "Most Played", mostPlayedCount))
                        for (p in app.db.getPlaylists()) {
                            arr.put(playlistJson(p.id, p.name, p.songCount))
                        }
                        val resp = JSONObject()
                            .put("type", "PLAYLISTS")
                            .put("playlists", arr)
                        sendResponse(context, reqId, resp)
                    }

                    "LIST_PLAYLIST_SONGS" -> {
                        val playlistId = intent.getLongExtra("playlistId", ID_ALL_SONGS)
                        val songs = resolvePlaylistSongs(app, playlistId).take(150)
                        val arr = JSONArray()
                        for (s in songs) arr.put(songToJson(s))
                        val resp = JSONObject()
                            .put("type", "PLAYLIST_SONGS")
                            .put("playlistId", playlistId)
                            .put("songs", arr)
                        sendResponse(context, reqId, resp)
                    }

                    "PLAY_SONG" -> {
                        val songId = intent.getLongExtra("songId", -1L)
                        val playlistId = intent.getLongExtra("playlistId", ID_ALL_SONGS)
                        val hasShuffle = intent.hasExtra("shuffle")
                        val shuffle = if (hasShuffle) intent.getBooleanExtra("shuffle", false) else null
                        val queue = resolvePlaylistSongs(app, playlistId)
                        val startIdx = queue.indexOfFirst { it.id == songId }
                        val ok = if (startIdx >= 0) {
                            MusicService.playQueue(context, queue, startIdx, shuffle)
                            true
                        } else {
                            val fallbackAll = getOrScanSongs(app)
                            val idxAll = fallbackAll.indexOfFirst { it.id == songId }
                            if (idxAll >= 0) {
                                MusicService.playQueue(context, fallbackAll, idxAll, shuffle)
                                true
                            } else false
                        }
                        val resp = JSONObject()
                            .put("type", "ACK")
                            .put("ok", ok)
                            .put("message", if (ok) "Playing" else "Song not found")
                        sendResponse(context, reqId, resp)
                    }

                    "PLAY_PLAYLIST" -> {
                        val playlistId = intent.getLongExtra("playlistId", ID_ALL_SONGS)
                        val shuffle = intent.getBooleanExtra("shuffle", false)
                        val queue = resolvePlaylistSongs(app, playlistId)
                        val ok = if (queue.isNotEmpty()) {
                            val startIdx = if (shuffle) (queue.indices).random() else 0
                            MusicService.playQueue(context, queue, startIdx, shuffle)
                            true
                        } else false
                        val resp = JSONObject()
                            .put("type", "ACK")
                            .put("ok", ok)
                            .put("message", if (ok) "Playing playlist" else "Playlist is empty")
                        sendResponse(context, reqId, resp)
                    }

                    "CONTROL" -> {
                        when (intent.getStringExtra("control")?.uppercase()) {
                            "PLAY" -> MusicService.sendAction(context, MusicService.ACTION_PLAY)
                            "PAUSE" -> MusicService.sendAction(context, MusicService.ACTION_PAUSE)
                            "TOGGLE_PLAY" -> MusicService.sendAction(context, MusicService.ACTION_TOGGLE_PLAY)
                            "NEXT" -> MusicService.sendAction(context, MusicService.ACTION_NEXT)
                            "PREV" -> MusicService.sendAction(context, MusicService.ACTION_PREV)
                            "TOGGLE_SHUFFLE" -> MusicService.sendAction(context, MusicService.ACTION_TOGGLE_SHUFFLE)
                            "CYCLE_REPEAT" -> MusicService.sendAction(context, MusicService.ACTION_CYCLE_REPEAT)
                            "TOGGLE_FAVORITE" -> MusicService.sendAction(context, MusicService.ACTION_TOGGLE_FAVORITE)
                            "SEEK" -> {
                                val pos = intent.getLongExtra("positionMs", 0L)
                                MusicService.sendAction(context, MusicService.ACTION_SEEK_TO) {
                                    putExtra(MusicService.EXTRA_POSITION_MS, pos)
                                }
                            }
                        }
                        sendStatus(context, reqId)
                    }

                    "GET_STATUS" -> sendStatus(context, reqId)
                }
            } catch (e: Throwable) {
                val resp = JSONObject()
                    .put("type", "ERROR")
                    .put("message", e.message ?: e.javaClass.simpleName)
                sendResponse(context, reqId, resp)
            } finally {
                pending.finish()
            }
        }
    }

    private fun getOrScanSongs(app: LiteBeatApp): List<Song> {
        val cached = app.mediaRepo.getCachedSongs()
        return if (cached.isNotEmpty()) cached else app.mediaRepo.scanSync()
    }

    private fun resolvePlaylistSongs(app: LiteBeatApp, playlistId: Long): List<Song> {
        val all = getOrScanSongs(app)
        val byId = all.associateBy { it.id }
        return when (playlistId) {
            ID_ALL_SONGS -> all
            ID_FAVORITES -> {
                val favs = app.db.getFavoriteIds()
                all.filter { it.id in favs }
            }
            ID_MOST_PLAYED -> {
                app.db.getMostPlayed(50).mapNotNull { (id, _) -> byId[id] }
            }
            else -> {
                app.db.getPlaylistSongIds(playlistId).mapNotNull { id -> byId[id] }
            }
        }
    }

    private fun sendStatus(context: Context, reqId: String) {
        val snap = PlaybackState.snapshot
        val resp = JSONObject()
            .put("type", "STATUS")
            .put("hasSong", snap.currentSong != null)
            .put("songId", snap.currentSong?.id ?: -1L)
            .put("title", snap.currentSong?.title.orEmpty())
            .put("artist", snap.currentSong?.artist.orEmpty())
            .put("isPlaying", snap.isPlaying)
            .put("shuffle", snap.shuffleEnabled)
            .put("repeatMode", snap.repeatMode.name)
            .put("isFavorite", snap.isFavorite)
            .put("positionMs", snap.positionMs)
            .put("durationMs", snap.durationMs)
        sendResponse(context, reqId, resp)
    }

    private fun songToJson(song: Song): JSONObject = JSONObject()
        .put("id", song.id)
        .put("title", song.title)
        .put("artist", song.artist)
        .put("album", song.album)
        .put("durationMs", song.durationMs)

    private fun playlistJson(id: Long, name: String, count: Int): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("songCount", count)

    private fun sendResponse(context: Context, reqId: String, payload: JSONObject) {
        val out = Intent(ACTION_GHOSTBRIDGE_RESPONSE).apply {
            setPackage(GHOSTBRIDGE_PKG)
            putExtra(EXTRA_REQ_ID, reqId)
            putExtra(EXTRA_JSON, payload.toString())
        }
        context.sendBroadcast(out)
    }

    companion object {
        const val ACTION_BRIDGE_COMMAND = "com.mohan.litebeat.action.BRIDGE_COMMAND"
        const val ACTION_GHOSTBRIDGE_RESPONSE = "com.ghostbridge.app.action.LITEBEAT_RESPONSE"
        const val GHOSTBRIDGE_PKG = "com.ghostbridge.app"
        const val EXTRA_CMD = "cmd"
        const val EXTRA_REQ_ID = "req_id"
        const val EXTRA_JSON = "json"

        const val ID_ALL_SONGS = 0L
        const val ID_FAVORITES = -1L
        const val ID_MOST_PLAYED = -2L

        private val executor = Executors.newSingleThreadExecutor()
    }
}

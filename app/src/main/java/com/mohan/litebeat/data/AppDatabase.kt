package com.mohan.litebeat.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

class AppDatabase(context: Context) :
    SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE $TABLE_STATS (
                song_id INTEGER PRIMARY KEY,
                play_count INTEGER NOT NULL DEFAULT 0,
                last_played_at INTEGER NOT NULL DEFAULT 0,
                is_favorite INTEGER NOT NULL DEFAULT 0,
                lyric_offset_ms INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_stats_plays ON $TABLE_STATS(play_count DESC, last_played_at DESC)")
        db.execSQL("CREATE INDEX idx_stats_recent ON $TABLE_STATS(last_played_at DESC)")

        db.execSQL(
            """
            CREATE TABLE $TABLE_PLAYLISTS (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE $TABLE_PLAYLIST_SONGS (
                playlist_id INTEGER NOT NULL,
                song_id INTEGER NOT NULL,
                position INTEGER NOT NULL,
                PRIMARY KEY (playlist_id, song_id)
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_pl_songs_order ON $TABLE_PLAYLIST_SONGS(playlist_id, position ASC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Schema v1 — future migrations go here cleanly without data loss.
    }

    // ---- Song Stats (Most Played, History, Favorites, Lyric Offset) ----

    fun getStat(songId: Long): SongStat {
        readableDatabase.rawQuery(
            "SELECT play_count, last_played_at, is_favorite, lyric_offset_ms FROM $TABLE_STATS WHERE song_id = ?",
            arrayOf(songId.toString())
        ).use { c ->
            if (c.moveToFirst()) {
                return SongStat(
                    songId = songId,
                    playCount = c.getInt(0),
                    lastPlayedAt = c.getLong(1),
                    isFavorite = c.getInt(2) == 1,
                    lyricOffsetMs = c.getInt(3)
                )
            }
        }
        return SongStat(songId, 0, 0L, false, 0)
    }

    fun getAllStatsMap(): Map<Long, SongStat> {
        val map = HashMap<Long, SongStat>()
        readableDatabase.rawQuery(
            "SELECT song_id, play_count, last_played_at, is_favorite, lyric_offset_ms FROM $TABLE_STATS",
            null
        ).use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                map[id] = SongStat(
                    songId = id,
                    playCount = c.getInt(1),
                    lastPlayedAt = c.getLong(2),
                    isFavorite = c.getInt(3) == 1,
                    lyricOffsetMs = c.getInt(4)
                )
            }
        }
        return map
    }

    fun markStartedPlaying(songId: Long) {
        val db = writableDatabase
        val now = System.currentTimeMillis()
        db.beginTransaction()
        try {
            ensureStatRow(db, songId)
            val cv = ContentValues().apply { put("last_played_at", now) }
            db.update(TABLE_STATS, cv, "song_id = ?", arrayOf(songId.toString()))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun incrementPlayCount(songId: Long) {
        val db = writableDatabase
        val now = System.currentTimeMillis()
        db.beginTransaction()
        try {
            ensureStatRow(db, songId)
            db.execSQL(
                "UPDATE $TABLE_STATS SET play_count = play_count + 1, last_played_at = ? WHERE song_id = ?",
                arrayOf(now, songId)
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun isFavorite(songId: Long): Boolean {
        readableDatabase.rawQuery(
            "SELECT is_favorite FROM $TABLE_STATS WHERE song_id = ?",
            arrayOf(songId.toString())
        ).use { c ->
            return c.moveToFirst() && c.getInt(0) == 1
        }
    }

    fun toggleFavorite(songId: Long): Boolean {
        val db = writableDatabase
        var newState = false
        db.beginTransaction()
        try {
            ensureStatRow(db, songId)
            val current = db.rawQuery(
                "SELECT is_favorite FROM $TABLE_STATS WHERE song_id = ?",
                arrayOf(songId.toString())
            ).use { if (it.moveToFirst()) it.getInt(0) == 1 else false }
            newState = !current
            val cv = ContentValues().apply { put("is_favorite", if (newState) 1 else 0) }
            db.update(TABLE_STATS, cv, "song_id = ?", arrayOf(songId.toString()))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return newState
    }

    fun getFavoriteIds(): Set<Long> {
        val ids = HashSet<Long>()
        readableDatabase.rawQuery(
            "SELECT song_id FROM $TABLE_STATS WHERE is_favorite = 1",
            null
        ).use { c ->
            while (c.moveToNext()) ids.add(c.getLong(0))
        }
        return ids
    }

    fun getMostPlayed(limit: Int = 50): List<Pair<Long, Int>> {
        val result = ArrayList<Pair<Long, Int>>()
        readableDatabase.rawQuery(
            "SELECT song_id, play_count FROM $TABLE_STATS WHERE play_count > 0 ORDER BY play_count DESC, last_played_at DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) result.add(c.getLong(0) to c.getInt(1))
        }
        return result
    }

    fun getRecentlyPlayed(limit: Int = 30): List<Pair<Long, Long>> {
        val result = ArrayList<Pair<Long, Long>>()
        readableDatabase.rawQuery(
            "SELECT song_id, last_played_at FROM $TABLE_STATS WHERE last_played_at > 0 ORDER BY last_played_at DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) result.add(c.getLong(0) to c.getLong(1))
        }
        return result
    }

    fun setLyricOffsetMs(songId: Long, offsetMs: Int) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            ensureStatRow(db, songId)
            val cv = ContentValues().apply { put("lyric_offset_ms", offsetMs.coerceIn(-30_000, 30_000)) }
            db.update(TABLE_STATS, cv, "song_id = ?", arrayOf(songId.toString()))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun getLyricOffsetMs(songId: Long): Int {
        readableDatabase.rawQuery(
            "SELECT lyric_offset_ms FROM $TABLE_STATS WHERE song_id = ?",
            arrayOf(songId.toString())
        ).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    private fun ensureStatRow(db: SQLiteDatabase, songId: Long) {
        db.execSQL(
            "INSERT OR IGNORE INTO $TABLE_STATS (song_id, play_count, last_played_at, is_favorite, lyric_offset_ms) VALUES (?, 0, 0, 0, 0)",
            arrayOf(songId)
        )
    }

    // ---- Playlists ----

    fun createPlaylist(name: String): Long {
        val cv = ContentValues().apply {
            put("name", name.trim())
            put("created_at", System.currentTimeMillis())
        }
        return writableDatabase.insert(TABLE_PLAYLISTS, null, cv)
    }

    fun renamePlaylist(playlistId: Long, newName: String) {
        val cv = ContentValues().apply { put("name", newName.trim()) }
        writableDatabase.update(TABLE_PLAYLISTS, cv, "id = ?", arrayOf(playlistId.toString()))
    }

    fun deletePlaylist(playlistId: Long) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete(TABLE_PLAYLIST_SONGS, "playlist_id = ?", arrayOf(playlistId.toString()))
            db.delete(TABLE_PLAYLISTS, "id = ?", arrayOf(playlistId.toString()))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun getPlaylists(): List<Playlist> {
        val list = ArrayList<Playlist>()
        val sql = """
            SELECT p.id, p.name, p.created_at, COUNT(ps.song_id) AS song_count
            FROM $TABLE_PLAYLISTS p
            LEFT JOIN $TABLE_PLAYLIST_SONGS ps ON p.id = ps.playlist_id
            GROUP BY p.id
            ORDER BY p.created_at DESC
        """.trimIndent()
        readableDatabase.rawQuery(sql, null).use { c ->
            while (c.moveToNext()) {
                list.add(
                    Playlist(
                        id = c.getLong(0),
                        name = c.getString(1),
                        createdAt = c.getLong(2),
                        songCount = c.getInt(3)
                    )
                )
            }
        }
        return list
    }

    fun getPlaylistById(playlistId: Long): Playlist? {
        val sql = """
            SELECT p.id, p.name, p.created_at, COUNT(ps.song_id) AS song_count
            FROM $TABLE_PLAYLISTS p
            LEFT JOIN $TABLE_PLAYLIST_SONGS ps ON p.id = ps.playlist_id
            WHERE p.id = ?
            GROUP BY p.id
        """.trimIndent()
        readableDatabase.rawQuery(sql, arrayOf(playlistId.toString())).use { c ->
            if (c.moveToFirst()) {
                return Playlist(
                    id = c.getLong(0),
                    name = c.getString(1),
                    createdAt = c.getLong(2),
                    songCount = c.getInt(3)
                )
            }
        }
        return null
    }

    fun getPlaylistSongIds(playlistId: Long): List<Long> {
        val ids = ArrayList<Long>()
        readableDatabase.rawQuery(
            "SELECT song_id FROM $TABLE_PLAYLIST_SONGS WHERE playlist_id = ? ORDER BY position ASC",
            arrayOf(playlistId.toString())
        ).use { c ->
            while (c.moveToNext()) ids.add(c.getLong(0))
        }
        return ids
    }

    fun addSongToPlaylist(playlistId: Long, songId: Long): Boolean {
        val db = writableDatabase
        var inserted = false
        db.beginTransaction()
        try {
            val nextPos = db.rawQuery(
                "SELECT COALESCE(MAX(position), -1) + 1 FROM $TABLE_PLAYLIST_SONGS WHERE playlist_id = ?",
                arrayOf(playlistId.toString())
            ).use { if (it.moveToFirst()) it.getInt(0) else 0 }

            val cv = ContentValues().apply {
                put("playlist_id", playlistId)
                put("song_id", songId)
                put("position", nextPos)
            }
            val row = db.insertWithOnConflict(
                TABLE_PLAYLIST_SONGS,
                null,
                cv,
                SQLiteDatabase.CONFLICT_IGNORE
            )
            inserted = row != -1L
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return inserted
    }

    fun addSongsToPlaylist(playlistId: Long, songIds: List<Long>) {
        if (songIds.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            var nextPos = db.rawQuery(
                "SELECT COALESCE(MAX(position), -1) + 1 FROM $TABLE_PLAYLIST_SONGS WHERE playlist_id = ?",
                arrayOf(playlistId.toString())
            ).use { if (it.moveToFirst()) it.getInt(0) else 0 }

            for (songId in songIds) {
                val cv = ContentValues().apply {
                    put("playlist_id", playlistId)
                    put("song_id", songId)
                    put("position", nextPos)
                }
                val row = db.insertWithOnConflict(
                    TABLE_PLAYLIST_SONGS,
                    null,
                    cv,
                    SQLiteDatabase.CONFLICT_IGNORE
                )
                if (row != -1L) nextPos++
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun removeSongFromPlaylist(playlistId: Long, songId: Long) {
        writableDatabase.delete(
            TABLE_PLAYLIST_SONGS,
            "playlist_id = ? AND song_id = ?",
            arrayOf(playlistId.toString(), songId.toString())
        )
    }

    fun savePlaylistOrder(playlistId: Long, orderedSongIds: List<Long>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            orderedSongIds.forEachIndexed { index, songId ->
                val cv = ContentValues().apply { put("position", index) }
                db.update(
                    TABLE_PLAYLIST_SONGS,
                    cv,
                    "playlist_id = ? AND song_id = ?",
                    arrayOf(playlistId.toString(), songId.toString())
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    companion object {
        private const val DB_NAME = "litebeat.db"
        private const val DB_VERSION = 1
        private const val TABLE_STATS = "song_stats"
        private const val TABLE_PLAYLISTS = "playlists"
        private const val TABLE_PLAYLIST_SONGS = "playlist_songs"
    }
}

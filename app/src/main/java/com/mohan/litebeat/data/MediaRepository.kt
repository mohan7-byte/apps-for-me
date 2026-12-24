package com.mohan.litebeat.data

import android.content.Context
import android.provider.MediaStore
import java.io.File
import java.util.concurrent.Executors

class MediaRepository(
    private val context: Context,
    private val prefs: Prefs
) {
    private val executor = Executors.newSingleThreadExecutor()

    @Volatile
    private var cachedSongs: List<Song> = emptyList()

    @Volatile
    private var cachedAllFolders: List<Pair<String, Int>> = emptyList()

    @Volatile
    private var songById: Map<Long, Song> = emptyMap()

    fun getCachedSongs(): List<Song> = cachedSongs

    fun getSongById(id: Long): Song? = songById[id]

    fun getAllFolders(): List<Pair<String, Int>> = cachedAllFolders

    fun scanSync(): List<Song> {
        val minDurationMs = prefs.minDurationSec * 1000L
        val hidden = prefs.hiddenFolders
        val songs = ArrayList<Song>()
        val folderCounts = LinkedHashMap<String, Int>()

        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.DATA
        )

        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0"
        val sortOrder = "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC"

        try {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                null,
                sortOrder
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val albumIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val albumIdIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
                val durIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val dateIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
                val dataIdx = cursor.getColumnIndex(MediaStore.Audio.Media.DATA)

                while (cursor.moveToNext()) {
                    val duration = cursor.getLong(durIdx)
                    val path = if (dataIdx >= 0) cursor.getString(dataIdx) ?: "" else ""
                    val parentFile = if (path.isNotEmpty()) File(path).parentFile else null
                    val folderPath = parentFile?.absolutePath ?: ""
                    val folderName = parentFile?.name ?: "Internal"

                    if (folderPath.isNotEmpty()) {
                        folderCounts[folderPath] = (folderCounts[folderPath] ?: 0) + 1
                    }

                    if (duration < minDurationMs) continue
                    if (folderPath.isNotEmpty() && hidden.contains(folderPath)) continue

                    val rawTitle = cursor.getString(titleIdx)?.trim().orEmpty()
                    val fallbackTitle = if (path.isNotEmpty()) File(path).nameWithoutExtension else "Untitled track"
                    val title = if (rawTitle.isNotEmpty()) rawTitle else fallbackTitle

                    val rawArtist = cursor.getString(artistIdx)?.trim().orEmpty()
                    val artist = if (rawArtist.isEmpty() || rawArtist == "<unknown>") {
                        "Unknown artist"
                    } else rawArtist

                    val rawAlbum = cursor.getString(albumIdx)?.trim().orEmpty()
                    val album = if (rawAlbum.isEmpty() || rawAlbum == "<unknown>") {
                        "Unknown album"
                    } else rawAlbum

                    songs.add(
                        Song(
                            id = cursor.getLong(idIdx),
                            title = title,
                            artist = artist,
                            album = album,
                            albumId = cursor.getLong(albumIdIdx),
                            durationMs = duration,
                            dateAddedSec = cursor.getLong(dateIdx),
                            filePath = path,
                            folderPath = folderPath,
                            folderName = folderName
                        )
                    )
                }
            }
        } catch (_: SecurityException) {
            // Permission revoked or missing — return empty list safely.
        } catch (_: Exception) {
            // Guard against buggy vendor MediaStore cursors.
        }

        val sorted = applySort(songs, prefs.sortOrder)
        cachedSongs = sorted
        songById = sorted.associateBy { it.id }
        cachedAllFolders = folderCounts.entries
            .sortedByDescending { it.value }
            .map { it.key to it.value }
        return sorted
    }

    fun scanAsync(onDone: (List<Song>) -> Unit) {
        executor.execute {
            val songs = scanSync()
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                onDone(songs)
            }
        }
    }

    fun sortCached(order: SortOrder): List<Song> {
        val sorted = applySort(cachedSongs, order)
        cachedSongs = sorted
        return sorted
    }

    private fun applySort(list: List<Song>, order: SortOrder): List<Song> = when (order) {
        SortOrder.TITLE -> list.sortedBy { it.title.lowercase() }
        SortOrder.ARTIST -> list.sortedWith(compareBy({ it.artist.lowercase() }, { it.title.lowercase() }))
        SortOrder.DATE_ADDED -> list.sortedByDescending { it.dateAddedSec }
        SortOrder.DURATION -> list.sortedByDescending { it.durationMs }
    }
}

package com.mohan.litebeat.data

import android.content.ContentUris
import android.net.Uri
import android.provider.MediaStore
import com.mohan.litebeat.R

data class Song(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: Long,
    val durationMs: Long,
    val dateAddedSec: Long,
    val filePath: String,
    val folderPath: String,
    val folderName: String
) {
    val contentUri: Uri
        get() = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)

    val albumArtUri: Uri
        get() = ContentUris.withAppendedId(ALBUM_ART_BASE_URI, albumId)

    companion object {
        private val ALBUM_ART_BASE_URI: Uri = Uri.parse("content://media/external/audio/albumart")
    }
}

data class SongStat(
    val songId: Long,
    val playCount: Int,
    val lastPlayedAt: Long,
    val isFavorite: Boolean,
    val lyricOffsetMs: Int
)

data class Playlist(
    val id: Long,
    val name: String,
    val songCount: Int,
    val createdAt: Long
)

data class LyricLine(
    val timeMs: Long,
    val text: String
)

enum class LyricsType {
    SYNCED,
    STATIC,
    NONE
}

data class LyricsData(
    val type: LyricsType,
    val lines: List<LyricLine> = emptyList(),
    val staticText: String = "",
    val baseOffsetMs: Int = 0,
    val isCustom: Boolean = false
)

enum class RepeatMode(val value: Int) {
    OFF(0),
    ALL(1),
    ONE(2);

    fun next(): RepeatMode = when (this) {
        OFF -> ALL
        ALL -> ONE
        ONE -> OFF
    }

    companion object {
        fun from(value: Int): RepeatMode = entries.firstOrNull { it.value == value } ?: OFF
    }
}

enum class SortOrder(val value: Int, val label: String) {
    TITLE(0, "Title (A–Z)"),
    ARTIST(1, "Artist (A–Z)"),
    DATE_ADDED(2, "Recently Added"),
    DURATION(3, "Duration");

    companion object {
        fun from(value: Int): SortOrder = entries.firstOrNull { it.value == value } ?: TITLE
    }
}

enum class AppTheme(
    val value: Int,
    val styleRes: Int,
    val playerStyleRes: Int,
    val isLight: Boolean
) {
    LIGHT(0, R.style.Theme_LiteBeat_Light, R.style.Theme_LiteBeat_Light_Player, true),
    PITCH_BLACK(1, R.style.Theme_LiteBeat_PitchBlack, R.style.Theme_LiteBeat_PitchBlack_Player, false),
    MIDNIGHT_OCEAN(2, R.style.Theme_LiteBeat_MidnightOcean, R.style.Theme_LiteBeat_MidnightOcean_Player, false),
    WARM_SUNSET(3, R.style.Theme_LiteBeat_WarmSunset, R.style.Theme_LiteBeat_WarmSunset_Player, false);

    companion object {
        fun from(value: Int): AppTheme = entries.firstOrNull { it.value == value } ?: PITCH_BLACK
    }
}

enum class LyricTransition(val value: Int, val label: String) {
    GLIDE(0, "Glide"),
    LIFT(1, "Lift"),
    FOCUS(2, "Focus");

    fun next(): LyricTransition = when (this) {
        GLIDE -> LIFT
        LIFT -> FOCUS
        FOCUS -> GLIDE
    }

    companion object {
        fun from(value: Int): LyricTransition = entries.firstOrNull { it.value == value } ?: GLIDE
    }
}

fun formatDuration(ms: Long): String {
    if (ms <= 0L) return "0:00"
    val totalSec = ms / 1000L
    val hours = totalSec / 3600L
    val mins = (totalSec % 3600L) / 60L
    val secs = totalSec % 60L
    return if (hours > 0) {
        String.format(java.util.Locale.US, "%d:%02d:%02d", hours, mins, secs)
    } else {
        String.format(java.util.Locale.US, "%d:%02d", mins, secs)
    }
}

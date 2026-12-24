package com.mohan.litebeat.data

import android.content.Context
import android.content.SharedPreferences

class Prefs(context: Context) {

    private val sp: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var theme: AppTheme
        get() = AppTheme.from(sp.getInt(KEY_THEME, AppTheme.PITCH_BLACK.value))
        set(value) = sp.edit().putInt(KEY_THEME, value.value).apply()

    var shuffleEnabled: Boolean
        get() = sp.getBoolean(KEY_SHUFFLE, false)
        set(value) = sp.edit().putBoolean(KEY_SHUFFLE, value).apply()

    var repeatMode: RepeatMode
        get() = RepeatMode.from(sp.getInt(KEY_REPEAT, RepeatMode.OFF.value))
        set(value) = sp.edit().putInt(KEY_REPEAT, value.value).apply()

    var sortOrder: SortOrder
        get() = SortOrder.from(sp.getInt(KEY_SORT, SortOrder.TITLE.value))
        set(value) = sp.edit().putInt(KEY_SORT, value.value).apply()

    /** Hide voice notes / ringtones shorter than this threshold (seconds). */
    var minDurationSec: Int
        get() = sp.getInt(KEY_MIN_DURATION_SEC, 15)
        set(value) = sp.edit().putInt(KEY_MIN_DURATION_SEC, value.coerceIn(0, 120)).apply()

    var hiddenFolders: Set<String>
        get() = sp.getStringSet(KEY_HIDDEN_FOLDERS, emptySet())?.toSet() ?: emptySet()
        set(value) = sp.edit().putStringSet(KEY_HIDDEN_FOLDERS, value.toSet()).apply()

    var lastSongId: Long
        get() = sp.getLong(KEY_LAST_SONG_ID, -1L)
        set(value) = sp.edit().putLong(KEY_LAST_SONG_ID, value).apply()

    var lastPositionMs: Int
        get() = sp.getInt(KEY_LAST_POSITION_MS, 0)
        set(value) = sp.edit().putInt(KEY_LAST_POSITION_MS, value.coerceAtLeast(0)).apply()

    var showLyricsOnOpen: Boolean
        get() = sp.getBoolean(KEY_SHOW_LYRICS, false)
        set(value) = sp.edit().putBoolean(KEY_SHOW_LYRICS, value).apply()

    var lyricTransition: LyricTransition
        get() = LyricTransition.from(sp.getInt(KEY_LYRIC_TRANSITION, LyricTransition.GLIDE.value))
        set(value) = sp.edit().putInt(KEY_LYRIC_TRANSITION, value.value).apply()

    companion object {
        private const val PREFS_NAME = "litebeat_prefs"
        private const val KEY_THEME = "theme"
        private const val KEY_SHUFFLE = "shuffle"
        private const val KEY_REPEAT = "repeat"
        private const val KEY_SORT = "sort"
        private const val KEY_MIN_DURATION_SEC = "min_duration_sec"
        private const val KEY_HIDDEN_FOLDERS = "hidden_folders"
        private const val KEY_LAST_SONG_ID = "last_song_id"
        private const val KEY_LAST_POSITION_MS = "last_position_ms"
        private const val KEY_SHOW_LYRICS = "show_lyrics"
        private const val KEY_LYRIC_TRANSITION = "lyric_transition"
    }
}

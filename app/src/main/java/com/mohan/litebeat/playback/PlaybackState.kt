package com.mohan.litebeat.playback

import android.os.Handler
import android.os.Looper
import com.mohan.litebeat.data.RepeatMode
import com.mohan.litebeat.data.Song
import java.util.concurrent.CopyOnWriteArraySet

data class PlaybackSnapshot(
    val currentSong: Song? = null,
    val isPlaying: Boolean = false,
    val isPrepared: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val shuffleEnabled: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val isFavorite: Boolean = false,
    val sleepRemainingMs: Long = 0L,
    val sleepEndOfTrack: Boolean = false,
    val statsVersion: Int = 0,
    val queueIndex: Int = -1,
    val queueSize: Int = 0,
    val queueVersion: Int = 0
)

/**
 * Lightweight zero-dependency state hub shared between MusicService and UI activities.
 */
object PlaybackState {

    interface Listener {
        fun onPlaybackChanged(snapshot: PlaybackSnapshot)
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<Listener>()

    @Volatile
    var snapshot: PlaybackSnapshot = PlaybackSnapshot()
        private set

    // Queue handoff avoids Android's 1MB Binder Intent limit for large libraries
    @Volatile
    var pendingQueue: List<Song> = emptyList()

    @Volatile
    var pendingStartIndex: Int = 0

    @Volatile
    var pendingShuffle: Boolean? = null

    @Volatile
    var pendingQueueSong: Song? = null

    @Volatile
    var activeQueue: List<Song> = emptyList()

    @Volatile
    private var queueVersionCounter: Int = 0

    fun bumpQueueVersion(): Int = ++queueVersionCounter

    fun currentQueueVersion(): Int = queueVersionCounter

    fun addListener(listener: Listener) {
        listeners.add(listener)
        listener.onPlaybackChanged(snapshot)
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    fun update(newSnapshot: PlaybackSnapshot) {
        snapshot = newSnapshot
        mainHandler.post {
            for (listener in listeners) {
                listener.onPlaybackChanged(newSnapshot)
            }
        }
    }

    @Volatile
    private var statsVersionCounter: Int = 0

    fun notifyLibraryStatsChanged() {
        val newVersion = ++statsVersionCounter
        val updated = snapshot.copy(statsVersion = newVersion)
        snapshot = updated
        mainHandler.post {
            for (listener in listeners) {
                listener.onPlaybackChanged(updated)
            }
        }
    }

    fun currentStatsVersion(): Int = statsVersionCounter
}

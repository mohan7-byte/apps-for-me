package com.mohan.litebeat.playback

import android.os.Handler
import android.os.Looper

/**
 * Sleep timer with smooth 5-second volume fade-out and optional "End of current track" mode.
 */
class SleepTimer(
    private val onVolumeScale: (Float) -> Unit,
    private val onTick: (remainingMs: Long, endOfTrack: Boolean) -> Unit,
    private val onFinished: () -> Unit
) {
    private val handler = Handler(Looper.getMainLooper())
    private var endTimeMs: Long = 0L
    var isEndOfTrackMode: Boolean = false
        private set

    val isActive: Boolean
        get() = isEndOfTrackMode || endTimeMs > System.currentTimeMillis()

    val remainingMs: Long
        get() = if (endTimeMs > 0L) (endTimeMs - System.currentTimeMillis()).coerceAtLeast(0L) else 0L

    private val ticker = object : Runnable {
        override fun run() {
            if (isEndOfTrackMode) {
                onTick(0L, true)
                return
            }
            val rem = remainingMs
            if (rem <= 0L) {
                endTimeMs = 0L
                onVolumeScale(0f)
                onTick(0L, false)
                onFinished()
                return
            }
            if (rem <= FADE_DURATION_MS) {
                val scale = (rem.toFloat() / FADE_DURATION_MS.toFloat()).coerceIn(0.05f, 1f)
                onVolumeScale(scale)
                onTick(rem, false)
                handler.postDelayed(this, 250L)
            } else {
                onVolumeScale(1f)
                onTick(rem, false)
                handler.postDelayed(this, 1_000L)
            }
        }
    }

    fun startMinutes(minutes: Int) {
        cancel()
        if (minutes <= 0) return
        isEndOfTrackMode = false
        endTimeMs = System.currentTimeMillis() + minutes * 60_000L
        onVolumeScale(1f)
        handler.post(ticker)
    }

    fun startEndOfTrack() {
        cancel()
        isEndOfTrackMode = true
        endTimeMs = 0L
        onVolumeScale(1f)
        onTick(0L, true)
    }

    fun consumeEndOfTrack(): Boolean {
        if (!isEndOfTrackMode) return false
        isEndOfTrackMode = false
        onTick(0L, false)
        return true
    }

    fun cancel() {
        handler.removeCallbacks(ticker)
        endTimeMs = 0L
        isEndOfTrackMode = false
        onVolumeScale(1f)
        onTick(0L, false)
    }

    companion object {
        private const val FADE_DURATION_MS = 5_000L
    }
}

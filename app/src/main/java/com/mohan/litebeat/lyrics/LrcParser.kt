package com.mohan.litebeat.lyrics

import com.mohan.litebeat.data.LyricLine
import com.mohan.litebeat.data.LyricsData
import com.mohan.litebeat.data.LyricsType

/**
 * Lightweight, zero-dependency parser for time-synced .lrc lyrics and plain static lyrics.
 * Supports: [mm:ss], [mm:ss.xx], [mm:ss.xxx], multiple timestamps per line, and [offset:+/-ms].
 */
object LrcParser {

    private val TIME_TAG_REGEX = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
    private val OFFSET_TAG_REGEX = Regex("""\[offset:\s*([+-]?\d+)\s*]""", RegexOption.IGNORE_CASE)
    private val METADATA_TAG_REGEX = Regex("""^\[[a-zA-Z]{2,}:.*]$""")

    fun parse(rawText: String, isCustom: Boolean = false): LyricsData {
        val cleaned = rawText.removePrefix("\uFEFF").trim()
        if (cleaned.isEmpty()) return LyricsData(LyricsType.NONE)

        var offsetMs = 0
        val syncedLines = ArrayList<LyricLine>()
        val rawLines = cleaned.split(Regex("\\r?\\n"))

        for (rawLine in rawLines) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue

            val offsetMatch = OFFSET_TAG_REGEX.find(line)
            if (offsetMatch != null) {
                offsetMs = offsetMatch.groupValues[1].toIntOrNull() ?: 0
                continue
            }

            val timeMatches = TIME_TAG_REGEX.findAll(line).toList()
            if (timeMatches.isNotEmpty()) {
                val lyricText = line.replace(TIME_TAG_REGEX, "").trim()
                if (lyricText.isEmpty()) continue
                for (m in timeMatches) {
                    val mins = m.groupValues[1].toLongOrNull() ?: continue
                    val secs = m.groupValues[2].toLongOrNull() ?: continue
                    val fracStr = m.groupValues[3]
                    val fracMs = when (fracStr.length) {
                        0 -> 0L
                        1 -> (fracStr.toLongOrNull() ?: 0L) * 100L
                        2 -> (fracStr.toLongOrNull() ?: 0L) * 10L
                        else -> fracStr.take(3).toLongOrNull() ?: 0L
                    }
                    val totalMs = mins * 60_000L + secs * 1_000L + fracMs
                    syncedLines.add(LyricLine(totalMs, lyricText))
                }
            }
        }

        if (syncedLines.isNotEmpty()) {
            syncedLines.sortBy { it.timeMs }
            return LyricsData(
                type = LyricsType.SYNCED,
                lines = syncedLines,
                baseOffsetMs = offsetMs,
                isCustom = isCustom
            )
        }

        // Static fallback: strip metadata-like headers if present
        val staticBody = rawLines
            .map { it.trim() }
            .filterNot { METADATA_TAG_REGEX.matches(it) }
            .joinToString("\n")
            .trim()

        return if (staticBody.isNotEmpty()) {
            LyricsData(
                type = LyricsType.STATIC,
                staticText = staticBody,
                isCustom = isCustom
            )
        } else {
            LyricsData(LyricsType.NONE)
        }
    }

    /**
     * Binary-searches the active lyric line index for the given playback position.
     * Returns -1 if playback is before the first timestamp.
     */
    fun findActiveLineIndex(lines: List<LyricLine>, positionMs: Long, totalOffsetMs: Int): Int {
        if (lines.isEmpty()) return -1
        val adjusted = positionMs + totalOffsetMs
        var lo = 0
        var hi = lines.size - 1
        var result = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (lines[mid].timeMs <= adjusted) {
                result = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return result
    }
}

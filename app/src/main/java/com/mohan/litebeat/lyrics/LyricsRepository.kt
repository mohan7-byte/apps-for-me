package com.mohan.litebeat.lyrics

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import com.mohan.litebeat.data.AppDatabase
import com.mohan.litebeat.data.LyricsData
import com.mohan.litebeat.data.LyricsType
import com.mohan.litebeat.data.Song
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.Charset
import java.util.concurrent.Executors

/**
 * Resolves lyrics for any song in this order:
 * 1. User-imported custom lyrics cached in internal app storage
 * 2. Matching .lrc file in the same folder as the audio file
 * 3. Matching .lrc in a sibling Lyrics/ or Music/Lyrics/ folder
 * 4. Matching .txt static lyrics in the same folder
 * 5. Embedded ID3v2 USLT (unsynchronized lyrics) frame inside MP3 files
 */
class LyricsRepository(
    private val context: Context,
    private val db: AppDatabase
) {
    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private val customDir: File
        get() = File(context.filesDir, "lyrics").apply { if (!exists()) mkdirs() }

    fun loadAsync(song: Song, onResult: (LyricsData, Int) -> Unit) {
        executor.execute {
            val data = loadSync(song)
            val savedOffset = db.getLyricOffsetMs(song.id)
            mainHandler.post { onResult(data, savedOffset) }
        }
    }

    fun loadSync(song: Song): LyricsData {
        // 1. Custom imported file
        val customFile = File(customDir, "${song.id}.lrc")
        if (customFile.exists() && customFile.length() > 0L) {
            safeReadText(customFile)?.let { text ->
                val parsed = LrcParser.parse(text, isCustom = true)
                if (parsed.type != LyricsType.NONE) return parsed
            }
        }

        // 2 & 3. Local .lrc / .txt file search
        if (song.filePath.isNotEmpty()) {
            val audioFile = File(song.filePath)
            val baseName = audioFile.nameWithoutExtension
            val parent = audioFile.parentFile

            val candidates = ArrayList<File>(8)
            if (parent != null) {
                candidates.add(File(parent, "$baseName.lrc"))
                candidates.add(File(parent, "$baseName.LRC"))
                candidates.add(File(parent, "Lyrics/$baseName.lrc"))
                candidates.add(File(parent, "lyrics/$baseName.lrc"))
            }

            @Suppress("DEPRECATION")
            val musicLyricsDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
                "Lyrics"
            )
            candidates.add(File(musicLyricsDir, "$baseName.lrc"))
            if (song.artist.isNotEmpty() && song.artist != "Unknown artist") {
                candidates.add(File(musicLyricsDir, "${song.artist} - ${song.title}.lrc"))
            }

            for (file in candidates) {
                if (file.exists() && file.canRead() && file.length() in 1L..512_000L) {
                    safeReadText(file)?.let { text ->
                        val parsed = LrcParser.parse(text)
                        if (parsed.type != LyricsType.NONE) return parsed
                    }
                }
            }

            // 4. Plain static .txt fallback
            if (parent != null) {
                for (name in listOf("$baseName.txt", "$baseName.TXT")) {
                    val txt = File(parent, name)
                    if (txt.exists() && txt.canRead() && txt.length() in 1L..256_000L) {
                        safeReadText(txt)?.let { text ->
                            val parsed = LrcParser.parse(text)
                            if (parsed.type != LyricsType.NONE) return parsed
                        }
                    }
                }
            }

            // 5. Embedded ID3v2 USLT lyrics tag (MP3)
            if (audioFile.exists() && audioFile.canRead() &&
                audioFile.extension.equals("mp3", ignoreCase = true)
            ) {
                readEmbeddedId3Lyrics(audioFile)?.let { embedded ->
                    val parsed = LrcParser.parse(embedded)
                    if (parsed.type != LyricsType.NONE) return parsed
                }
            }
        }

        return LyricsData(LyricsType.NONE)
    }

    fun saveCustomLyricsFromUri(songId: Long, uri: Uri, onDone: (Boolean) -> Unit) {
        executor.execute {
            val ok = try {
                val bytes = context.contentResolver.openInputStream(uri)?.use { stream ->
                    stream.readBytes()
                }
                if (bytes != null && bytes.isNotEmpty() && bytes.size <= 1_000_000) {
                    File(customDir, "$songId.lrc").writeBytes(bytes)
                    true
                } else {
                    false
                }
            } catch (_: Exception) {
                false
            }
            mainHandler.post { onDone(ok) }
        }
    }

    fun hasCustomLyrics(songId: Long): Boolean = File(customDir, "$songId.lrc").exists()

    fun deleteCustomLyrics(songId: Long) {
        val f = File(customDir, "$songId.lrc")
        if (f.exists()) f.delete()
    }

    private fun safeReadText(file: File): String? {
        return try {
            val bytes = file.readBytes()
            decodeSmart(bytes)
        } catch (_: Exception) {
            null
        }
    }

    private fun decodeSmart(bytes: ByteArray): String {
        return when {
            bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() ->
                String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
            bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() ->
                String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
            else -> String(bytes, Charsets.UTF_8)
        }
    }

    /**
     * Minimal zero-dependency ID3v2.3 / v2.4 USLT frame extractor for MP3 files.
     * Supports both embedded static lyrics and embedded LRC-formatted text.
     */
    private fun readEmbeddedId3Lyrics(file: File): String? {
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val header = ByteArray(10)
                if (raf.read(header) != 10) return null
                if (header[0] != 'I'.code.toByte() ||
                    header[1] != 'D'.code.toByte() ||
                    header[2] != '3'.code.toByte()
                ) return null

                val majorVersion = header[3].toInt() and 0xFF
                val tagSize = syncSafeInt(header, 6)
                val maxRead = tagSize.coerceAtMost(2 * 1024 * 1024)
                val tagBytes = ByteArray(maxRead)
                val readCount = raf.read(tagBytes)
                if (readCount <= 10) return null

                var pos = 0
                while (pos + 10 <= readCount) {
                    val frameId = String(tagBytes, pos, 4, Charsets.ISO_8859_1)
                    if (frameId[0] == '\u0000') break
                    val frameSize = if (majorVersion >= 4) {
                        syncSafeInt(tagBytes, pos + 4)
                    } else {
                        bigEndianInt(tagBytes, pos + 4)
                    }
                    if (frameSize <= 0 || pos + 10 + frameSize > readCount) break

                    if (frameId == "USLT" && frameSize > 5) {
                        return parseUsltFrame(tagBytes, pos + 10, frameSize)
                    }
                    pos += 10 + frameSize
                }
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun parseUsltFrame(data: ByteArray, offset: Int, length: Int): String? {
        val encodingByte = data[offset].toInt() and 0xFF
        val charset: Charset = when (encodingByte) {
            0 -> Charsets.ISO_8859_1
            1 -> Charsets.UTF_16
            2 -> Charsets.UTF_16BE
            3 -> Charsets.UTF_8
            else -> Charsets.UTF_8
        }
        // Skip encoding byte (1) + language (3)
        var idx = offset + 4
        val end = offset + length
        // Skip null-terminated content descriptor
        if (encodingByte == 1 || encodingByte == 2) {
            while (idx + 1 < end) {
                if (data[idx] == 0.toByte() && data[idx + 1] == 0.toByte()) {
                    idx += 2
                    break
                }
                idx += 2
            }
        } else {
            while (idx < end) {
                if (data[idx] == 0.toByte()) {
                    idx += 1
                    break
                }
                idx += 1
            }
        }
        if (idx >= end) return null
        return String(data, idx, end - idx, charset).trim()
    }

    private fun syncSafeInt(b: ByteArray, off: Int): Int {
        return ((b[off].toInt() and 0x7F) shl 21) or
            ((b[off + 1].toInt() and 0x7F) shl 14) or
            ((b[off + 2].toInt() and 0x7F) shl 7) or
            (b[off + 3].toInt() and 0x7F)
    }

    private fun bigEndianInt(b: ByteArray, off: Int): Int {
        return ((b[off].toInt() and 0xFF) shl 24) or
            ((b[off + 1].toInt() and 0xFF) shl 16) or
            ((b[off + 2].toInt() and 0xFF) shl 8) or
            (b[off + 3].toInt() and 0xFF)
    }
}

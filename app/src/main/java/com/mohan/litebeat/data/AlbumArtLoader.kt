package com.mohan.litebeat.data

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.util.Size
import android.util.TypedValue
import android.widget.ImageView
import com.mohan.litebeat.R
import java.util.concurrent.Executors

/**
 * Zero-dependency, low-RAM album art loader backed by a strictly capped LruCache.
 * Uses Android 10's native ContentResolver.loadThumbnail() for fast system-cached thumbs.
 */
class AlbumArtLoader(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newFixedThreadPool(2)

    private val cacheSizeBytes: Int = run {
        val maxKb = (Runtime.getRuntime().maxMemory() / 1024L).toInt()
        val targetBytes = (maxKb / 16) * 1024
        targetBytes.coerceIn(1024 * 1024, 4 * 1024 * 1024)
    }

    private val cache = object : LruCache<String, Bitmap>(cacheSizeBytes) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    private val missingKeys = java.util.Collections.synchronizedSet(HashSet<String>())

    fun load(song: Song, imageView: ImageView, sizePx: Int) {
        val key = "${song.albumId}_$sizePx"
        imageView.tag = key

        val cached = cache.get(key)
        if (cached != null && !cached.isRecycled) {
            imageView.imageTintList = null
            imageView.scaleType = ImageView.ScaleType.CENTER_CROP
            imageView.setImageBitmap(cached)
            return
        }

        val tv = TypedValue()
        val placeholderTint = if (imageView.context.theme.resolveAttribute(R.attr.lbTextTertiary, tv, true)) {
            tv.data
        } else {
            0xFF888888.toInt()
        }
        imageView.scaleType = ImageView.ScaleType.CENTER_INSIDE
        imageView.imageTintList = ColorStateList.valueOf(placeholderTint)
        imageView.setImageResource(R.drawable.ic_music_note)

        if (missingKeys.contains(key)) return

        executor.execute {
            val bitmap = decodeArt(song, sizePx)
            if (bitmap != null) {
                cache.put(key, bitmap)
                mainHandler.post {
                    if (imageView.tag == key) {
                        imageView.imageTintList = null
                        imageView.scaleType = ImageView.ScaleType.CENTER_CROP
                        imageView.setImageBitmap(bitmap)
                    }
                }
            } else {
                missingKeys.add(key)
            }
        }
    }

    fun loadSyncForNotification(song: Song, sizePx: Int = 256): Bitmap? {
        val key = "${song.albumId}_$sizePx"
        val cached = cache.get(key)
        if (cached != null && !cached.isRecycled) return cached
        if (missingKeys.contains(key)) return null
        val bitmap = decodeArt(song, sizePx)
        if (bitmap != null) {
            cache.put(key, bitmap)
        } else {
            missingKeys.add(key)
        }
        return bitmap
    }

    private fun decodeArt(song: Song, sizePx: Int): Bitmap? {
        // Android 10 (API 29)+ native fast thumbnail loader
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                return context.contentResolver.loadThumbnail(
                    song.contentUri,
                    Size(sizePx, sizePx),
                    null
                )
            } catch (_: Exception) {
                // Fall through to legacy album art URI
            }
        }

        // Legacy fallback with strict inSampleSize downsampling
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(song.albumArtUri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            var sample = 1
            while (bounds.outWidth / sample > sizePx * 2 || bounds.outHeight / sample > sizePx * 2) {
                sample *= 2
            }

            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565 // Half the RAM of ARGB_8888!
            }
            context.contentResolver.openInputStream(song.albumArtUri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, opts)
            }
        } catch (_: Exception) {
            null
        }
    }

    fun clearMissingCache() {
        missingKeys.clear()
    }

    fun trim(level: Int) {
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE -> cache.evictAll()
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> cache.trimToSize(cache.maxSize() / 2)
        }
    }
}

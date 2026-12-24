package com.mohan.litebeat

import android.app.Application
import com.mohan.litebeat.data.AlbumArtLoader
import com.mohan.litebeat.data.AppDatabase
import com.mohan.litebeat.data.MediaRepository
import com.mohan.litebeat.data.Prefs
import com.mohan.litebeat.lyrics.LyricsRepository

class LiteBeatApp : Application() {

    lateinit var prefs: Prefs
        private set
    lateinit var db: AppDatabase
        private set
    lateinit var artLoader: AlbumArtLoader
        private set
    lateinit var mediaRepo: MediaRepository
        private set
    lateinit var lyricsRepo: LyricsRepository
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = Prefs(this)
        db = AppDatabase(this)
        artLoader = AlbumArtLoader(this)
        mediaRepo = MediaRepository(this, prefs)
        lyricsRepo = LyricsRepository(this, db)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        artLoader.trim(level)
    }

    companion object {
        @Volatile
        lateinit var instance: LiteBeatApp
            private set
    }
}

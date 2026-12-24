# Keep LiteBeat media service and notification receiver safe under R8
-keep class com.mohan.litebeat.playback.MusicService { *; }
-keep class androidx.media.session.MediaButtonReceiver { *; }
-keepclassmembers class com.mohan.litebeat.data.** { *; }
-dontwarn kotlin.coroutines.**

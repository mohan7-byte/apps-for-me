# LiteBeat

Ultra-lightweight offline music player for Android, built and optimized for low-RAM devices (such as Samsung phones running **Android 10 / API 29**).

## Highlights
- **Tiny footprint & low RAM** — Pure Kotlin + XML Views (ViewBinding) + `RecyclerView` + native `MediaPlayer` + `SQLiteOpenHelper`. No Compose, ExoPlayer, Room, or heavy image loaders. Zero internet permissions.
- **Background & lock screen playback** — `ForegroundService` (`mediaPlayback`) + `MediaSessionCompat` + `MediaStyle` notification with album art, lock screen seek bar, Prev / Play-Pause / Next / Favorite actions, audio focus handling, and headphone-unplug pause.
- **Time-synced `.lrc` lyrics** — Auto-loads matching `.lrc` / `.txt` files from the same folder or `Lyrics/`, reads embedded MP3 `USLT` lyrics tags, supports manual `.lrc` / `.txt` import, tap-to-seek on any line, smooth center-scroll, and per-song `±0.5s` sync offset adjustment.
- **Smart Most Played & History** — Tracks play counts automatically (only after listening to ≥ min(30s, 50% of track)) and builds dynamic **Most Played** and **Recently Played** lists.
- **Player Essentials** — Sleep timer (10/15/30/45/60 min, custom minutes, or end of current song, with 5s fade-out), one-tap Favorites, local Playlists (create, rename, delete, multi-add, reorder), instant search, sort options, minimum duration filter (hide voice notes/ringtones), folder visibility filter, and swipe gestures on album art.
- **4 Built-in Themes**
  1. **Pure Light** — crisp light mode
  2. **Pitch Black (AMOLED)** — true `#000000` battery saver
  3. **Midnight Ocean** — deep navy & sky-cyan
  4. **Warm Sunset** — espresso sepia & warm amber

## Get the APK (Built by GitHub Actions)
1. Open the **Actions** tab in this repository.
2. Click the latest **Build LiteBeat APK** workflow run.
3. Under **Artifacts**, download **`LiteBeat-release-apk`**, unzip it, and install `LiteBeat-release.apk` on your phone.

*(The release APK is R8-shrunk and signed with a debug key so it can be sideloaded directly without configuring signing secrets.)*

## Samsung Android 10 Tip
One UI 2 aggressively puts background apps to sleep. For uninterrupted playback when the screen is off:
**Settings → Apps → LiteBeat → Battery → Allow background activity / Unrestricted** (and exclude it from Sleeping Apps).

## Tech Stack
- Kotlin `2.0.21` · AGP `8.7.0` · Gradle `8.9`
- `minSdk = 24` · `targetSdk = 29` (Android 10) · `compileSdk = 35`
- Dependencies: `core-ktx`, `appcompat`, `material`, `recyclerview`, `media`

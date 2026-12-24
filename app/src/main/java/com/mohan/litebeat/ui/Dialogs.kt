package com.mohan.litebeat.ui

import android.app.Activity
import android.view.LayoutInflater
import android.view.View
import android.widget.Toast
import androidx.core.view.WindowCompat
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.mohan.litebeat.LiteBeatApp
import com.mohan.litebeat.R
import com.mohan.litebeat.data.AppTheme
import com.mohan.litebeat.data.Song
import com.mohan.litebeat.data.SortOrder
import com.mohan.litebeat.databinding.DialogQueueSheetBinding
import com.mohan.litebeat.databinding.DialogSleepTimerBinding
import com.mohan.litebeat.databinding.DialogTextInputBinding
import com.mohan.litebeat.databinding.DialogThemePickerBinding
import com.mohan.litebeat.playback.MusicService
import com.mohan.litebeat.playback.PlaybackSnapshot
import com.mohan.litebeat.playback.PlaybackState
import com.mohan.litebeat.ui.adapters.QueueAdapter

object Dialogs {

    fun applyThemeAndSystemBars(activity: Activity) {
        val theme = LiteBeatApp.instance.prefs.theme
        activity.setTheme(theme.styleRes)
        val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        controller.isAppearanceLightStatusBars = theme.isLight
        controller.isAppearanceLightNavigationBars = theme.isLight
    }

    fun applyPlayerThemeAndSystemBars(activity: Activity) {
        val theme = LiteBeatApp.instance.prefs.theme
        activity.setTheme(theme.playerStyleRes)
        val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        controller.isAppearanceLightStatusBars = theme.isLight
        controller.isAppearanceLightNavigationBars = theme.isLight
    }

    fun showQueueSheet(activity: Activity) {
        val b = DialogQueueSheetBinding.inflate(LayoutInflater.from(activity))
        val dialog = BottomSheetDialog(activity)
        dialog.setContentView(b.root)

        val adapter = QueueAdapter(
            context = activity,
            onJumpClick = { idx ->
                MusicService.jumpToQueueIndex(activity, idx)
            },
            onRemoveClick = { idx ->
                MusicService.removeFromQueue(activity, idx)
            }
        )
        b.recyclerQueue.layoutManager = LinearLayoutManager(activity)
        b.recyclerQueue.adapter = adapter
        b.recyclerQueue.itemAnimator = null

        var lastVersion = -1
        var lastIndex = -2

        val listener = object : PlaybackState.Listener {
            override fun onPlaybackChanged(snapshot: PlaybackSnapshot) {
                val queue = PlaybackState.activeQueue
                val curIdx = snapshot.queueIndex
                if (queue.isEmpty()) {
                    b.recyclerQueue.visibility = View.GONE
                    b.tvEmptyQueue.visibility = View.VISIBLE
                    b.tvQueueCount.text = "0 songs"
                    b.btnClearUpcoming.visibility = View.GONE
                    return
                }
                b.tvEmptyQueue.visibility = View.GONE
                b.recyclerQueue.visibility = View.VISIBLE
                val upcoming = (queue.size - curIdx - 1).coerceAtLeast(0)
                b.tvQueueCount.text = "${queue.size} songs · $upcoming up next"
                b.btnClearUpcoming.visibility = if (upcoming > 0) View.VISIBLE else View.GONE

                if (lastVersion != snapshot.queueVersion || lastIndex != curIdx) {
                    val shouldScroll = (lastVersion == -1)
                    lastVersion = snapshot.queueVersion
                    lastIndex = curIdx
                    adapter.submit(queue, curIdx)
                    if (shouldScroll && curIdx in queue.indices) {
                        b.recyclerQueue.scrollToPosition((curIdx - 1).coerceAtLeast(0))
                    }
                }
            }
        }

        b.btnClearUpcoming.setOnClickListener {
            MusicService.clearUpcoming(activity)
            Toast.makeText(activity, "Upcoming queue cleared", Toast.LENGTH_SHORT).show()
        }

        dialog.setOnDismissListener { PlaybackState.removeListener(listener) }
        PlaybackState.addListener(listener)
        dialog.show()
    }

    fun showThemePicker(activity: Activity, onThemeChanged: () -> Unit) {
        val app = LiteBeatApp.instance
        val current = app.prefs.theme
        val b = DialogThemePickerBinding.inflate(LayoutInflater.from(activity))

        b.checkLight.visibility = if (current == AppTheme.LIGHT) View.VISIBLE else View.INVISIBLE
        b.checkAmoled.visibility = if (current == AppTheme.PITCH_BLACK) View.VISIBLE else View.INVISIBLE
        b.checkOcean.visibility = if (current == AppTheme.MIDNIGHT_OCEAN) View.VISIBLE else View.INVISIBLE
        b.checkSunset.visibility = if (current == AppTheme.WARM_SUNSET) View.VISIBLE else View.INVISIBLE

        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.theme_title)
            .setView(b.root)
            .setNegativeButton(android.R.string.cancel, null)
            .create()

        fun select(target: AppTheme) {
            dialog.dismiss()
            if (target != current) {
                app.prefs.theme = target
                onThemeChanged()
            }
        }

        b.themeLight.setOnClickListener { select(AppTheme.LIGHT) }
        b.themeAmoled.setOnClickListener { select(AppTheme.PITCH_BLACK) }
        b.themeOcean.setOnClickListener { select(AppTheme.MIDNIGHT_OCEAN) }
        b.themeSunset.setOnClickListener { select(AppTheme.WARM_SUNSET) }

        dialog.show()
    }

    fun showSleepTimer(activity: Activity) {
        val b = DialogSleepTimerBinding.inflate(LayoutInflater.from(activity))
        val snap = PlaybackState.snapshot

        when {
            snap.sleepEndOfTrack -> {
                b.tvTimerStatus.text = "Stops at end of current song"
                b.btnCancelTimer.visibility = View.VISIBLE
            }
            snap.sleepRemainingMs > 0L -> {
                b.tvTimerStatus.text = "Stops in ${formatRemainingMs(snap.sleepRemainingMs)}"
                b.btnCancelTimer.visibility = View.VISIBLE
            }
            else -> {
                b.tvTimerStatus.text = activity.getString(R.string.timer_off)
                b.btnCancelTimer.visibility = View.GONE
            }
        }

        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.timer_title)
            .setView(b.root)
            .setNegativeButton(android.R.string.cancel, null)
            .create()

        fun startMinutes(mins: Int) {
            MusicService.sendAction(activity, MusicService.ACTION_TIMER_MINUTES) {
                putExtra(MusicService.EXTRA_MINUTES, mins)
            }
            Toast.makeText(activity, "Sleep timer set for $mins min", Toast.LENGTH_SHORT).show()
            dialog.dismiss()
        }

        b.btnTimer10.setOnClickListener { startMinutes(10) }
        b.btnTimer15.setOnClickListener { startMinutes(15) }
        b.btnTimer30.setOnClickListener { startMinutes(30) }
        b.btnTimer45.setOnClickListener { startMinutes(45) }
        b.btnTimer60.setOnClickListener { startMinutes(60) }

        b.btnTimerEndTrack.setOnClickListener {
            MusicService.sendAction(activity, MusicService.ACTION_TIMER_END_TRACK)
            Toast.makeText(activity, "Will pause after current song", Toast.LENGTH_SHORT).show()
            dialog.dismiss()
        }

        b.btnStartCustom.setOnClickListener {
            val mins = b.etCustomMinutes.text?.toString()?.trim()?.toIntOrNull()
            if (mins != null && mins in 1..240) {
                startMinutes(mins)
            } else {
                Toast.makeText(activity, "Enter 1 to 240 minutes", Toast.LENGTH_SHORT).show()
            }
        }

        b.btnCancelTimer.setOnClickListener {
            MusicService.sendAction(activity, MusicService.ACTION_TIMER_CANCEL)
            Toast.makeText(activity, R.string.timer_off, Toast.LENGTH_SHORT).show()
            dialog.dismiss()
        }

        dialog.show()
    }

    fun showTextInput(
        activity: Activity,
        titleRes: Int,
        initialText: String = "",
        positiveText: String = "Save",
        onConfirm: (String) -> Unit
    ) {
        val b = DialogTextInputBinding.inflate(LayoutInflater.from(activity))
        b.etInput.setText(initialText)
        b.etInput.setSelection(initialText.length)

        MaterialAlertDialogBuilder(activity)
            .setTitle(titleRes)
            .setView(b.root)
            .setPositiveButton(positiveText) { _, _ ->
                val text = b.etInput.text?.toString()?.trim().orEmpty()
                if (text.isNotEmpty()) {
                    onConfirm(text)
                } else {
                    Toast.makeText(activity, "Name cannot be empty", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    fun showAddToPlaylist(activity: Activity, song: Song, onUpdated: (() -> Unit)? = null) {
        val app = LiteBeatApp.instance
        val playlists = app.db.getPlaylists()
        val labels = ArrayList<String>(playlists.size + 1)
        labels.add("+ ${activity.getString(R.string.action_add_playlist)}")
        playlists.forEach { labels.add("${it.name} (${it.songCount})") }

        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.playlist_add_title)
            .setItems(labels.toTypedArray()) { _, which ->
                if (which == 0) {
                    showTextInput(activity, R.string.playlist_create_title, positiveText = "Create") { name ->
                        val newId = app.db.createPlaylist(name)
                        if (newId > 0) {
                            app.db.addSongToPlaylist(newId, song.id)
                            Toast.makeText(activity, "Added to \"$name\"", Toast.LENGTH_SHORT).show()
                            onUpdated?.invoke()
                        }
                    }
                } else {
                    val pl = playlists[which - 1]
                    val added = app.db.addSongToPlaylist(pl.id, song.id)
                    val msg = if (added) "Added to \"${pl.name}\"" else "Already in \"${pl.name}\""
                    Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
                    onUpdated?.invoke()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    fun showSortDialog(activity: Activity, onSelected: (SortOrder) -> Unit) {
        val app = LiteBeatApp.instance
        val orders = SortOrder.entries
        val labels = orders.map { it.label }.toTypedArray()
        val checked = orders.indexOf(app.prefs.sortOrder).coerceAtLeast(0)

        MaterialAlertDialogBuilder(activity)
            .setTitle("Sort Songs")
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                val picked = orders[which]
                app.prefs.sortOrder = picked
                dialog.dismiss()
                onSelected(picked)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    fun showSettingsDialog(activity: Activity, onLibraryChanged: () -> Unit) {
        val app = LiteBeatApp.instance
        val currentMin = app.prefs.minDurationSec
        val hiddenCount = app.prefs.hiddenFolders.size
        val items = arrayOf(
            "Min song length (currently ${currentMin}s)",
            "Filter folders ($hiddenCount hidden)",
            "Rescan music library"
        )

        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.action_settings)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> showMinDurationDialog(activity, onLibraryChanged)
                    1 -> showFolderFilterDialog(activity, onLibraryChanged)
                    2 -> {
                        app.artLoader.clearMissingCache()
                        onLibraryChanged()
                        Toast.makeText(activity, "Library rescanned", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showMinDurationDialog(activity: Activity, onChanged: () -> Unit) {
        val app = LiteBeatApp.instance
        val options = intArrayOf(0, 10, 15, 30, 60)
        val labels = arrayOf(
            "Show all audio clips (0s)",
            "Hide clips under 10 seconds",
            "Hide clips under 15 seconds (recommended)",
            "Hide clips under 30 seconds",
            "Hide clips under 60 seconds"
        )
        val checked = options.indexOf(app.prefs.minDurationSec).takeIf { it >= 0 } ?: 2

        MaterialAlertDialogBuilder(activity)
            .setTitle("Minimum Song Duration")
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                app.prefs.minDurationSec = options[which]
                dialog.dismiss()
                onChanged()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showFolderFilterDialog(activity: Activity, onChanged: () -> Unit) {
        val app = LiteBeatApp.instance
        val folders = app.mediaRepo.getAllFolders()
        if (folders.isEmpty()) {
            Toast.makeText(activity, "No audio folders scanned yet", Toast.LENGTH_SHORT).show()
            return
        }
        val hidden = app.prefs.hiddenFolders.toMutableSet()
        val labels = folders.map { (path, count) ->
            val name = java.io.File(path).name.ifEmpty { path }
            "$name ($count)"
        }.toTypedArray()
        val checked = BooleanArray(folders.size) { i -> !hidden.contains(folders[i].first) }

        MaterialAlertDialogBuilder(activity)
            .setTitle("Visible Music Folders")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                val path = folders[which].first
                if (isChecked) hidden.remove(path) else hidden.add(path)
            }
            .setPositiveButton("Apply") { _, _ ->
                app.prefs.hiddenFolders = hidden
                onChanged()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    fun formatRemainingMs(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val h = totalSec / 3600L
        val m = (totalSec % 3600L) / 60L
        val s = totalSec % 60L
        return if (h > 0) {
            String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, s)
        } else {
            String.format(java.util.Locale.US, "%d:%02d", m, s)
        }
    }
}

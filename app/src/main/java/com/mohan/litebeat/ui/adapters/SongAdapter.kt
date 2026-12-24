package com.mohan.litebeat.ui.adapters

import android.content.Context
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.mohan.litebeat.LiteBeatApp
import com.mohan.litebeat.R
import com.mohan.litebeat.data.Song
import com.mohan.litebeat.data.formatDuration
import com.mohan.litebeat.databinding.ItemSectionHeaderBinding
import com.mohan.litebeat.databinding.ItemSongBinding

sealed class LibraryRow {
    data class Header(val title: String, val subtitle: String = "") : LibraryRow()
    data class SongItem(
        val song: Song,
        val badgeText: String? = null,
        val isFavorite: Boolean = false
    ) : LibraryRow()
}

class SongListAdapter(
    private val context: Context,
    private val onSongClick: (Song, List<Song>) -> Unit,
    private val onMoreClick: (Song, View) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private val items = ArrayList<LibraryRow>()
    private val queueRef = ArrayList<Song>()
    private var activeSongId: Long = -1L
    private val thumbPx: Int = (context.resources.displayMetrics.density * 52).toInt()

    private val colorPrimary = resolveAttrColor(context, R.attr.lbPrimary)
    private val colorTextPrimary = resolveAttrColor(context, R.attr.lbTextPrimary)

    fun submitRows(newRows: List<LibraryRow>, backingQueue: List<Song>) {
        items.clear()
        items.addAll(newRows)
        queueRef.clear()
        queueRef.addAll(backingQueue)
        notifyDataSetChanged()
    }

    fun submitSongs(songs: List<Song>, favoriteIds: Set<Long> = emptySet(), badgeProvider: ((Song) -> String?)? = null) {
        val rows = songs.map { song ->
            LibraryRow.SongItem(
                song = song,
                badgeText = badgeProvider?.invoke(song),
                isFavorite = favoriteIds.contains(song.id)
            )
        }
        submitRows(rows, songs)
    }

    fun setActiveSongId(songId: Long) {
        if (activeSongId == songId) return
        val oldId = activeSongId
        activeSongId = songId
        items.forEachIndexed { idx, row ->
            if (row is LibraryRow.SongItem && (row.song.id == oldId || row.song.id == songId)) {
                notifyItemChanged(idx)
            }
        }
    }

    override fun getItemViewType(position: Int): Int = when (items[position]) {
        is LibraryRow.Header -> TYPE_HEADER
        is LibraryRow.SongItem -> TYPE_SONG
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == TYPE_HEADER) {
            HeaderVH(ItemSectionHeaderBinding.inflate(inflater, parent, false))
        } else {
            SongVH(ItemSongBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = items[position]) {
            is LibraryRow.Header -> (holder as HeaderVH).bind(row)
            is LibraryRow.SongItem -> (holder as SongVH).bind(row)
        }
    }

    override fun getItemCount(): Int = items.size

    private inner class HeaderVH(private val b: ItemSectionHeaderBinding) :
        RecyclerView.ViewHolder(b.root) {
        fun bind(row: LibraryRow.Header) {
            b.tvSectionTitle.text = row.title
            b.tvSectionSubtitle.text = row.subtitle
            b.tvSectionSubtitle.visibility = if (row.subtitle.isNotEmpty()) View.VISIBLE else View.GONE
        }
    }

    private inner class SongVH(private val b: ItemSongBinding) :
        RecyclerView.ViewHolder(b.root) {
        fun bind(row: LibraryRow.SongItem) {
            val song = row.song
            val isActive = song.id == activeSongId
            b.tvTitle.text = song.title
            b.tvTitle.setTextColor(if (isActive) colorPrimary else colorTextPrimary)
            b.tvSubtitle.text = "${song.artist} · ${formatDuration(song.durationMs)}"

            if (!row.badgeText.isNullOrEmpty()) {
                b.tvBadge.visibility = View.VISIBLE
                b.tvBadge.text = row.badgeText
            } else {
                b.tvBadge.visibility = View.GONE
            }

            b.ivFavDot.visibility = if (row.isFavorite) View.VISIBLE else View.GONE
            LiteBeatApp.instance.artLoader.load(song, b.ivArt, thumbPx)

            b.root.setOnClickListener {
                val targetQueue = if (queueRef.isNotEmpty()) queueRef.toList() else listOf(song)
                onSongClick(song, targetQueue)
            }
            b.btnMore.setOnClickListener { onMoreClick(song, it) }
        }
    }

    companion object {
        private const val TYPE_HEADER = 0
        private const val TYPE_SONG = 1

        fun resolveAttrColor(context: Context, attr: Int): Int {
            val tv = TypedValue()
            context.theme.resolveAttribute(attr, tv, true)
            return tv.data
        }
    }
}

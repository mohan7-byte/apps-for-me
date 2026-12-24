package com.mohan.litebeat.ui.adapters

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.mohan.litebeat.data.Playlist
import com.mohan.litebeat.databinding.ItemPlaylistBinding

class PlaylistAdapter(
    private val onClick: (Playlist) -> Unit,
    private val onMoreClick: (Playlist, View) -> Unit
) : RecyclerView.Adapter<PlaylistAdapter.VH>() {

    private val items = ArrayList<Playlist>()

    fun submit(playlists: List<Playlist>) {
        items.clear()
        items.addAll(playlists)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemPlaylistBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(items[position])

    override fun getItemCount(): Int = items.size

    inner class VH(private val b: ItemPlaylistBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(playlist: Playlist) {
            b.tvName.text = playlist.name
            val label = if (playlist.songCount == 1) "1 song" else "${playlist.songCount} songs"
            b.tvCount.text = label
            b.root.setOnClickListener { onClick(playlist) }
            b.btnMore.setOnClickListener { onMoreClick(playlist, it) }
        }
    }
}

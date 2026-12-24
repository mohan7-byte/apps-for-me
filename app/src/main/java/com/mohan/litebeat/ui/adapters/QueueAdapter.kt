package com.mohan.litebeat.ui.adapters

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.mohan.litebeat.R
import com.mohan.litebeat.data.Song
import com.mohan.litebeat.data.formatDuration
import com.mohan.litebeat.databinding.ItemQueueSongBinding

class QueueAdapter(
    context: Context,
    private val onJumpClick: (Int) -> Unit,
    private val onRemoveClick: (Int) -> Unit
) : RecyclerView.Adapter<QueueAdapter.VH>() {

    private val items = ArrayList<Song>()
    private var currentIndex = -1

    private val primaryColor = SongListAdapter.resolveAttrColor(context, R.attr.lbPrimary)
    private val textPrimaryColor = SongListAdapter.resolveAttrColor(context, R.attr.lbTextPrimary)

    fun submit(songs: List<Song>, activeIndex: Int) {
        items.clear()
        items.addAll(songs)
        currentIndex = activeIndex
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val b = ItemQueueSongBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(b)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val song = items[position]
        val isNow = position == currentIndex
        holder.b.tvIndex.text = (position + 1).toString()
        holder.b.tvIndex.setTextColor(if (isNow) primaryColor else SongListAdapter.resolveAttrColor(holder.b.root.context, R.attr.lbTextTertiary))
        holder.b.tvTitle.text = song.title
        holder.b.tvTitle.setTextColor(if (isNow) primaryColor else textPrimaryColor)
        holder.b.tvArtist.text = "${song.artist} · ${formatDuration(song.durationMs)}"
        holder.b.tvNowBadge.visibility = if (isNow) View.VISIBLE else View.GONE
        holder.b.btnRemove.visibility = View.VISIBLE

        holder.b.root.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) onJumpClick(pos)
        }
        holder.b.btnRemove.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) onRemoveClick(pos)
        }
    }

    override fun getItemCount(): Int = items.size

    class VH(val b: ItemQueueSongBinding) : RecyclerView.ViewHolder(b.root)
}

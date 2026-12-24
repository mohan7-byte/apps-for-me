package com.mohan.litebeat.ui.adapters

import android.content.Context
import android.graphics.Typeface
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.mohan.litebeat.R
import com.mohan.litebeat.data.LyricLine
import com.mohan.litebeat.databinding.ItemLyricLineBinding

class LyricsAdapter(
    context: Context,
    private val onLineClick: (LyricLine) -> Unit
) : RecyclerView.Adapter<LyricsAdapter.VH>() {

    private val lines = ArrayList<LyricLine>()
    private var activeIndex = -1

    private val activeColor = SongListAdapter.resolveAttrColor(context, R.attr.lbPrimary)
    private val inactiveColor = SongListAdapter.resolveAttrColor(context, R.attr.lbLyricInactive)

    fun submit(newLines: List<LyricLine>) {
        lines.clear()
        lines.addAll(newLines)
        activeIndex = -1
        notifyDataSetChanged()
    }

    /**
     * Only redraws the previous and new active rows for silky-smooth 60fps lyric highlighting.
     */
    fun setActiveIndex(index: Int): Boolean {
        if (index == activeIndex) return false
        val old = activeIndex
        activeIndex = index
        if (old in lines.indices) notifyItemChanged(old)
        if (index in lines.indices) notifyItemChanged(index)
        return true
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val b = ItemLyricLineBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(b)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val line = lines[position]
        val isActive = position == activeIndex
        holder.b.tvLyricLine.apply {
            text = line.text
            setTextColor(if (isActive) activeColor else inactiveColor)
            textSize = if (isActive) 20f else 16f
            alpha = if (isActive) 1f else 0.72f
            setTypeface(null, if (isActive) Typeface.BOLD else Typeface.NORMAL)
            setOnClickListener { onLineClick(line) }
        }
    }

    override fun getItemCount(): Int = lines.size

    class VH(val b: ItemLyricLineBinding) : RecyclerView.ViewHolder(b.root)
}

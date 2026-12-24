package com.mohan.litebeat.ui.adapters

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.view.LayoutInflater
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import androidx.recyclerview.widget.RecyclerView
import com.mohan.litebeat.R
import com.mohan.litebeat.data.LyricLine
import com.mohan.litebeat.data.LyricTransition
import com.mohan.litebeat.databinding.ItemLyricLineBinding
import kotlin.math.abs

/**
 * High-performance 60fps time-synced lyrics adapter with 3 hardware-accelerated transitions:
 * - GLIDE: Classic smooth scale + distance depth fade + accent color crossfade
 * - LIFT:  Kinetic wave rise (+10dp -> 0dp) + gentle scale + color crossfade
 * - FOCUS: Minimalist pure opacity + color crossfade (no zoom or bounce)
 *
 * Updates visible ViewHolders directly without notifyItemChanged() to eliminate layout flicker.
 */
class LyricsAdapter(
    context: Context,
    private val onLineClick: (LyricLine) -> Unit
) : RecyclerView.Adapter<LyricsAdapter.VH>() {

    private val lines = ArrayList<LyricLine>()
    private var activeIndex = -1
    private var attachedRecycler: RecyclerView? = null
    private var transitionStyle: LyricTransition = LyricTransition.GLIDE

    private val activeColor = SongListAdapter.resolveAttrColor(context, R.attr.lbPrimary)
    private val inactiveColor = SongListAdapter.resolveAttrColor(context, R.attr.lbLyricInactive)
    private val liftPx = 10f * context.resources.displayMetrics.density
    private val settleAbovePx = -5f * context.resources.displayMetrics.density
    private val settleBelowPx = 5f * context.resources.displayMetrics.density
    private val argbEvaluator = ArgbEvaluator()
    private val fastOutSlowIn = PathInterpolator(0.4f, 0f, 0.2f, 1f)
    private val decelerate = DecelerateInterpolator(1.5f)

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        attachedRecycler = recyclerView
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        attachedRecycler = null
        super.onDetachedFromRecyclerView(recyclerView)
    }

    fun setTransitionStyle(style: LyricTransition) {
        if (transitionStyle == style) return
        transitionStyle = style
        refreshVisibleRows(animate = true, previousIndex = activeIndex)
    }

    fun submit(newLines: List<LyricLine>) {
        lines.clear()
        lines.addAll(newLines)
        activeIndex = -1
        notifyDataSetChanged()
    }

    /**
     * Smoothly transitions visible lyric rows in-place when the active line advances.
     * Returns true if the active index actually changed.
     */
    fun setActiveIndex(index: Int): Boolean {
        if (index == activeIndex) return false
        val old = activeIndex
        activeIndex = index
        refreshVisibleRows(animate = true, previousIndex = old)
        return true
    }

    private fun refreshVisibleRows(animate: Boolean, previousIndex: Int) {
        val rv = attachedRecycler ?: run {
            notifyDataSetChanged()
            return
        }
        val childCount = rv.childCount
        for (i in 0 until childCount) {
            val child = rv.getChildAt(i) ?: continue
            val vh = rv.getChildViewHolder(child) as? VH ?: continue
            val pos = vh.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) {
                applyVisualState(
                    vh = vh,
                    position = pos,
                    animate = animate,
                    isNewlyActive = (pos == activeIndex && previousIndex != activeIndex)
                )
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val b = ItemLyricLineBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(b)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val line = lines[position]
        holder.b.tvLyricLine.text = line.text
        holder.b.tvLyricLine.setOnClickListener { onLineClick(line) }
        applyVisualState(holder, position, animate = false, isNewlyActive = false)
    }

    override fun onViewRecycled(holder: VH) {
        holder.cancelAnimations()
        super.onViewRecycled(holder)
    }

    override fun getItemCount(): Int = lines.size

    private fun applyVisualState(
        vh: VH,
        position: Int,
        animate: Boolean,
        isNewlyActive: Boolean
    ) {
        val tv = vh.b.tvLyricLine
        val isActive = position == activeIndex
        val dist = if (activeIndex >= 0) abs(position - activeIndex) else 2

        val targetAlpha = when {
            isActive -> 1.0f
            dist == 1 -> if (transitionStyle == LyricTransition.FOCUS) 0.48f else 0.54f
            dist == 2 -> 0.32f
            else -> 0.20f
        }

        val targetScale = when (transitionStyle) {
            LyricTransition.GLIDE -> if (isActive) 1.05f else 0.90f
            LyricTransition.LIFT -> if (isActive) 1.04f else 0.91f
            LyricTransition.FOCUS -> 1.0f
        }

        val targetTranslationY = when (transitionStyle) {
            LyricTransition.LIFT -> when {
                isActive -> 0f
                activeIndex >= 0 && position < activeIndex -> settleAbovePx
                activeIndex >= 0 && position > activeIndex -> settleBelowPx
                else -> 0f
            }
            LyricTransition.GLIDE, LyricTransition.FOCUS -> 0f
        }

        val targetColor = if (isActive) activeColor else inactiveColor

        // Ensure scaling always happens cleanly from the center
        tv.pivotX = if (tv.width > 0) tv.width * 0.5f else 0f
        tv.pivotY = if (tv.height > 0) tv.height * 0.5f else 0f

        vh.cancelAnimations()

        if (!animate || tv.width == 0) {
            tv.alpha = targetAlpha
            tv.scaleX = targetScale
            tv.scaleY = targetScale
            tv.translationY = targetTranslationY
            tv.setTextColor(targetColor)
            vh.displayedColor = targetColor
            return
        }

        val duration = when (transitionStyle) {
            LyricTransition.GLIDE -> 290L
            LyricTransition.LIFT -> 330L
            LyricTransition.FOCUS -> 380L
        }
        val interp = when (transitionStyle) {
            LyricTransition.GLIDE -> fastOutSlowIn
            LyricTransition.LIFT -> decelerate
            LyricTransition.FOCUS -> fastOutSlowIn
        }

        // For LIFT style, nudge the incoming active line slightly below before gliding up
        if (transitionStyle == LyricTransition.LIFT && isNewlyActive) {
            tv.translationY = liftPx
            tv.alpha = 0.45f
            tv.scaleX = 0.94f
            tv.scaleY = 0.94f
        }

        tv.animate()
            .alpha(targetAlpha)
            .scaleX(targetScale)
            .scaleY(targetScale)
            .translationY(targetTranslationY)
            .setDuration(duration)
            .setInterpolator(interp)
            .start()

        val startColor = vh.displayedColor
        if (startColor != targetColor) {
            vh.colorAnimator = ValueAnimator.ofObject(argbEvaluator, startColor, targetColor).apply {
                this.duration = duration
                interpolator = interp
                addUpdateListener { anim ->
                    val c = anim.animatedValue as Int
                    vh.displayedColor = c
                    tv.setTextColor(c)
                }
                start()
            }
        }
    }

    class VH(val b: ItemLyricLineBinding) : RecyclerView.ViewHolder(b.root) {
        var colorAnimator: ValueAnimator? = null
        var displayedColor: Int = b.tvLyricLine.currentTextColor

        fun cancelAnimations() {
            b.tvLyricLine.animate().cancel()
            colorAnimator?.cancel()
            colorAnimator = null
        }
    }
}

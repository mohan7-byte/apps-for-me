package com.mohan.litebeat.ui.views

import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import kotlin.math.abs

/**
 * Smooth finger-following swipe-down dismiss container for the full-screen player.
 * - Tracks vertical downward drag from header, album art, bottom controls, and left/right screen edges.
 * - Even while viewing scrollable lyrics, dragging from either outer edge (32dp) or pulling down
 *   when scrolled to the top smoothly drags the player down into the mini player.
 * - Never steals horizontal swipes (album art next/prev) or SeekBar scrubbing.
 */
class SwipeDismissLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    var onDismissed: (() -> Unit)? = null
    var onDragProgress: ((Float) -> Unit)? = null
    var scrollableViewProvider: (() -> View?)? = null
    var excludedTouchViewProvider: (() -> View?)? = null

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val density = context.resources.displayMetrics.density
    private val edgeZonePx = 32f * density
    private val dismissDistancePx = 115f * density
    private val dismissVelocityPx = 900f * density

    private var downX = 0f
    private var downY = 0f
    private var isDragging = false
    private var dragStartY = 0f
    private var startedInEdge = false
    private var startedInExcluded = false
    private var velocityTracker: VelocityTracker? = null
    private val tempRect = Rect()
    private val interpolator = DecelerateInterpolator(1.6f)
    private var isClosing = false

    private fun getContentView(): View? = if (childCount > 0) getChildAt(0) else null

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (isClosing) return true
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.rawX
                downY = ev.rawY
                isDragging = false
                startedInEdge = ev.rawX <= edgeZonePx || ev.rawX >= (width - edgeZonePx)
                startedInExcluded = isPointInsideView(ev.rawX, ev.rawY, excludedTouchViewProvider?.invoke())
                recycleTracker()
                velocityTracker = VelocityTracker.obtain().apply { addMovement(ev) }
            }

            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(ev)
                if (startedInExcluded) return false

                val dx = ev.rawX - downX
                val dy = ev.rawY - downY
                if (dy > touchSlop && dy > abs(dx) * 1.15f) {
                    val scrollable = scrollableViewProvider?.invoke()
                    val touchInScrollable = !startedInEdge &&
                        scrollable != null &&
                        scrollable.visibility == View.VISIBLE &&
                        isPointInsideView(ev.rawX, ev.rawY, scrollable)

                    val canScrollUp = touchInScrollable && (scrollable?.canScrollVertically(-1) == true)
                    if (!canScrollUp) {
                        isDragging = true
                        dragStartY = ev.rawY
                        parent?.requestDisallowInterceptTouchEvent(true)
                        return true
                    }
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                recycleTracker()
                isDragging = false
            }
        }
        return false
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (isClosing) return true
        velocityTracker?.addMovement(ev)
        val content = getContentView() ?: return super.onTouchEvent(ev)

        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val dy = (ev.rawY - dragStartY).coerceAtLeast(0f)
                content.translationY = dy
                val h = height.coerceAtLeast(1).toFloat()
                val progress = (dy / h).coerceIn(0f, 1f)
                val scale = 1f - (progress * 0.045f)
                content.scaleX = scale
                content.scaleY = scale
                onDragProgress?.invoke(progress)
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val dy = (ev.rawY - dragStartY).coerceAtLeast(0f)
                velocityTracker?.computeCurrentVelocity(1000)
                val vy = velocityTracker?.yVelocity ?: 0f
                recycleTracker()
                isDragging = false

                if (dy > dismissDistancePx || (dy > 32f * density && vy > dismissVelocityPx)) {
                    animateDismiss(content)
                } else {
                    animateReset(content)
                }
                return true
            }
        }
        return super.onTouchEvent(ev)
    }

    fun animateCloseProgrammatic() {
        if (isClosing) return
        val content = getContentView()
        if (content == null) {
            onDismissed?.invoke()
            return
        }
        animateDismiss(content)
    }

    private fun animateDismiss(content: View) {
        isClosing = true
        val targetY = height.coerceAtLeast(1).toFloat()
        content.animate()
            .translationY(targetY)
            .scaleX(0.96f)
            .scaleY(0.96f)
            .setDuration(220L)
            .setInterpolator(interpolator)
            .setUpdateListener {
                val progress = (content.translationY / targetY).coerceIn(0f, 1f)
                onDragProgress?.invoke(progress)
            }
            .withEndAction {
                onDragProgress?.invoke(1f)
                onDismissed?.invoke()
            }
            .start()
    }

    private fun animateReset(content: View) {
        val targetY = height.coerceAtLeast(1).toFloat()
        content.animate()
            .translationY(0f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(220L)
            .setInterpolator(interpolator)
            .setUpdateListener {
                val progress = (content.translationY / targetY).coerceIn(0f, 1f)
                onDragProgress?.invoke(progress)
            }
            .withEndAction { onDragProgress?.invoke(0f) }
            .start()
    }

    private fun isPointInsideView(rawX: Float, rawY: Float, view: View?): Boolean {
        if (view == null || view.visibility != View.VISIBLE) return false
        val loc = IntArray(2)
        view.getLocationOnScreen(loc)
        tempRect.set(loc[0], loc[1], loc[0] + view.width, loc[1] + view.height)
        return tempRect.contains(rawX.toInt(), rawY.toInt())
    }

    private fun recycleTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }
}

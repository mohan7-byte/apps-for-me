package com.mohan.litebeat.ui.views

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import kotlin.math.abs

/**
 * Mini player container that passes taps cleanly to child buttons/open-player action,
 * while letting the user swipe down smoothly to stop playback and dismiss the mini player completely.
 */
class SwipeDownMiniPlayerLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    var onSwipeDismiss: (() -> Unit)? = null

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val density = context.resources.displayMetrics.density
    private val dismissDistancePx = 44f * density
    private val dismissVelocityPx = 650f * density
    private val fadeRangePx = 100f * density

    private var downX = 0f
    private var downY = 0f
    private var dragStartY = 0f
    private var isDragging = false
    private var isDismissing = false
    private var velocityTracker: VelocityTracker? = null
    private val interpolator = DecelerateInterpolator(1.5f)

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (isDismissing) return true
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.rawX
                downY = ev.rawY
                isDragging = false
                recycleTracker()
                velocityTracker = VelocityTracker.obtain().apply { addMovement(ev) }
            }

            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(ev)
                val dx = ev.rawX - downX
                val dy = ev.rawY - downY
                if (dy > touchSlop && dy > abs(dx) * 1.15f) {
                    isDragging = true
                    dragStartY = ev.rawY
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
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
        if (isDismissing) return true
        velocityTracker?.addMovement(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                if (isDragging) {
                    val dy = (ev.rawY - dragStartY).coerceAtLeast(0f)
                    translationY = dy
                    alpha = (1f - (dy / fadeRangePx)).coerceIn(0.15f, 1f)
                    return true
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (isDragging) {
                    val dy = (ev.rawY - dragStartY).coerceAtLeast(0f)
                    velocityTracker?.computeCurrentVelocity(1000)
                    val vy = velocityTracker?.yVelocity ?: 0f
                    recycleTracker()
                    isDragging = false

                    if (dy > dismissDistancePx || (dy > 16f * density && vy > dismissVelocityPx)) {
                        isDismissing = true
                        animate()
                            .translationY(height.coerceAtLeast(120) + 40f * density)
                            .alpha(0f)
                            .setDuration(190L)
                            .setInterpolator(interpolator)
                            .withEndAction {
                                isDismissing = false
                                onSwipeDismiss?.invoke()
                                // Reset transforms so it reappears cleanly next time a song plays
                                translationY = 0f
                                alpha = 1f
                            }
                            .start()
                    } else {
                        animate()
                            .translationY(0f)
                            .alpha(1f)
                            .setDuration(190L)
                            .setInterpolator(interpolator)
                            .start()
                    }
                    return true
                }
                recycleTracker()
            }
        }
        return super.onTouchEvent(ev)
    }

    private fun recycleTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }
}

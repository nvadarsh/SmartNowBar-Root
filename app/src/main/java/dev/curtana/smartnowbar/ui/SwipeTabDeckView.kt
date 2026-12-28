package dev.curtana.smartnowbar.ui

import android.content.Context
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import kotlin.math.abs

/**
 * Custom smooth swipeable tab deck for TYPE_ACCESSIBILITY_OVERLAY (zero ViewPager2/Fragment deps).
 * - Tracks horizontal drag live (translationX) and snaps on >20% drag or quick fling.
 * - Keeps child SeekBar drags untouched because SeekBar calls requestDisallowInterceptTouchEvent.
 */
class SwipeTabDeckView(context: Context) : FrameLayout(context) {

    private val touchSlop = (ViewConfiguration.get(context).scaledTouchSlop * 1.25f)
    private var velocityTracker: VelocityTracker? = null
    private var downX = 0f
    private var downY = 0f
    private var isDragging = false

    private var pages: List<View> = emptyList()
    var currentIndex: Int = 0
        private set

    var onPageChanged: ((Int) -> Unit)? = null
    var onUserInteract: (() -> Unit)? = null

    fun setPages(newPages: List<View>, initialIndex: Int) {
        removeAllViews()
        pages = newPages
        currentIndex = initialIndex.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
        pages.forEachIndexed { idx, view ->
            view.visibility = if (idx == currentIndex) View.VISIBLE else View.GONE
            view.translationX = 0f
            view.alpha = 1f
            addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
    }

    fun selectPage(targetIndex: Int, animate: Boolean = true, notify: Boolean = true) {
        if (pages.isEmpty()) return
        val clamped = targetIndex.coerceIn(0, pages.size - 1)
        if (clamped == currentIndex) {
            snapCurrentBack()
            return
        }

        val prevIdx = currentIndex
        val dir = if (clamped > prevIdx) 1 else -1
        currentIndex = clamped

        val oldV = pages[prevIdx]
        val newV = pages[clamped]
        val w = width.takeIf { it > 0 }?.toFloat() ?: resources.displayMetrics.widthPixels.toFloat()

        if (!animate) {
            pages.forEachIndexed { idx, v ->
                v.visibility = if (idx == clamped) View.VISIBLE else View.GONE
                v.translationX = 0f
                v.alpha = 1f
            }
        } else {
            oldV.animate().cancel()
            newV.animate().cancel()

            newV.visibility = View.VISIBLE
            newV.translationX = dir * w * 0.85f
            newV.alpha = 0.55f

            oldV.animate()
                .translationX(-dir * w * 0.85f)
                .alpha(0f)
                .setDuration(200L)
                .setInterpolator(DecelerateInterpolator())
                .withEndAction {
                    oldV.visibility = View.GONE
                    oldV.translationX = 0f
                    oldV.alpha = 1f
                }
                .start()

            newV.animate()
                .translationX(0f)
                .alpha(1f)
                .setDuration(220L)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }

        if (notify) onPageChanged?.invoke(clamped)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (pages.size <= 1) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                isDragging = false
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().apply { addMovement(ev) }
            }
            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(ev)
                val dx = ev.x - downX
                val dy = ev.y - downY
                if (abs(dx) > touchSlop && abs(dx) > abs(dy) * 1.25f) {
                    isDragging = true
                    onUserInteract?.invoke()
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isDragging = false
                velocityTracker?.recycle()
                velocityTracker = null
            }
        }
        return false
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (pages.size <= 1) return false
        velocityTracker?.addMovement(ev)
        val w = width.takeIf { it > 0 }?.toFloat() ?: 1f

        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.x - downX
                val curView = pages.getOrNull(currentIndex) ?: return true
                val neighborIdx = if (dx < 0) currentIndex + 1 else currentIndex - 1
                val hasNeighbor = neighborIdx in pages.indices
                // Rubber-band slightly if swiping past first/last tab
                val tx = if (hasNeighbor) dx else dx * 0.25f
                curView.translationX = tx
                curView.alpha = (1f - (abs(tx) / (w * 1.4f))).coerceIn(0.45f, 1f)

                pages.forEachIndexed { idx, v ->
                    if (idx == currentIndex) return@forEachIndexed
                    if (idx == neighborIdx && hasNeighbor) {
                        v.visibility = View.VISIBLE
                        val offset = if (dx < 0) w + dx else -w + dx
                        v.translationX = offset
                        v.alpha = (abs(dx) / (w * 0.9f)).coerceIn(0.2f, 1f)
                    } else {
                        v.visibility = View.GONE
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val dx = ev.x - downX
                velocityTracker?.computeCurrentVelocity(1000)
                val vx = velocityTracker?.xVelocity ?: 0f
                velocityTracker?.recycle()
                velocityTracker = null
                isDragging = false

                val threshold = w * 0.20f
                val target = when {
                    (dx < -threshold || vx < -650f) && currentIndex < pages.size - 1 -> currentIndex + 1
                    (dx > threshold || vx > 650f) && currentIndex > 0 -> currentIndex - 1
                    else -> currentIndex
                }
                if (target != currentIndex) {
                    val prev = pages[currentIndex]
                    val next = pages[target]
                    val dir = if (target > currentIndex) 1 else -1
                    currentIndex = target

                    prev.animate()
                        .translationX(-dir * w)
                        .alpha(0f)
                        .setDuration(170L)
                        .setInterpolator(DecelerateInterpolator())
                        .withEndAction {
                            prev.visibility = View.GONE
                            prev.translationX = 0f
                            prev.alpha = 1f
                        }
                        .start()

                    next.visibility = View.VISIBLE
                    next.animate()
                        .translationX(0f)
                        .alpha(1f)
                        .setDuration(180L)
                        .setInterpolator(DecelerateInterpolator())
                        .start()

                    onPageChanged?.invoke(currentIndex)
                } else {
                    snapCurrentBack()
                }
                return true
            }
        }
        return super.onTouchEvent(ev)
    }

    private fun snapCurrentBack() {
        pages.forEachIndexed { idx, v ->
            if (idx == currentIndex) {
                v.visibility = View.VISIBLE
                v.animate().translationX(0f).alpha(1f).setDuration(160L).setInterpolator(DecelerateInterpolator()).start()
            } else if (v.visibility == View.VISIBLE) {
                v.animate().alpha(0f).setDuration(120L).withEndAction {
                    v.visibility = View.GONE
                    v.translationX = 0f
                    v.alpha = 1f
                }.start()
            }
        }
    }
}

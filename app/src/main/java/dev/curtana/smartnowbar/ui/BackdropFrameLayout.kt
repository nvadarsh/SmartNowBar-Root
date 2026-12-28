package dev.curtana.smartnowbar.ui

import android.content.Context
import android.view.View
import android.widget.FrameLayout

/**
 * Custom FrameLayout that measures the designated content child FIRST and then forces
 * all backdrop children (blurred artwork, dark scrim) to EXACTLY match the content's size.
 * Fixes the classic Android FrameLayout bug where a MATCH_PARENT scrim inside a
 * WRAP_CONTENT parent expands to AT_MOST (the full screen height).
 */
class BackdropFrameLayout(context: Context) : FrameLayout(context) {
    private val backdropViews = HashSet<View>()

    fun addBackdropView(view: View) {
        backdropViews.add(view)
        addView(view, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        var contentW = 0
        var contentH = 0
        val count = childCount
        for (i in 0 until count) {
            val child = getChildAt(i)
            if (child.visibility == View.GONE || child in backdropViews) continue
            measureChildWithMargins(child, widthMeasureSpec, 0, heightMeasureSpec, 0)
            contentW = maxOf(contentW, child.measuredWidth)
            contentH = maxOf(contentH, child.measuredHeight)
        }

        val finalW = resolveSize(contentW + paddingLeft + paddingRight, widthMeasureSpec)
        val finalH = resolveSize(contentH + paddingTop + paddingBottom, heightMeasureSpec)

        val exactW = MeasureSpec.makeMeasureSpec(
            (finalW - paddingLeft - paddingRight).coerceAtLeast(0),
            MeasureSpec.EXACTLY
        )
        val exactH = MeasureSpec.makeMeasureSpec(
            (finalH - paddingTop - paddingBottom).coerceAtLeast(0),
            MeasureSpec.EXACTLY
        )
        for (view in backdropViews) {
            if (view.parent === this && view.visibility != View.GONE) {
                view.measure(exactW, exactH)
            }
        }
        setMeasuredDimension(finalW, finalH)
    }
}

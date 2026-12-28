package dev.curtana.smartnowbar.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.TextView

/**
 * Dual-TextView vertical lyric crossfade ticker.
 * Switches smoothly over ~340ms without rebuilding the surrounding Smart Now Bar card.
 */
class AnimatedLyricTickerView(context: Context) : FrameLayout(context) {
    private val smoothInterp = PathInterpolator(0.22f, 1.0f, 0.36f, 1.0f)
    private val primaryA = buildTextView()
    private val primaryB = buildTextView()
    private var showingA = true
    private var currentText = ""

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun buildTextView(): TextView = TextView(context).apply {
        textSize = 13f
        setTextColor(Color.WHITE)
        setTypeface(typeface, Typeface.BOLD)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    }

    init {
        clipChildren = true
        clipToPadding = true
        primaryB.alpha = 0f
        addView(primaryA)
        addView(primaryB)
    }

    fun setAccentColor(color: Int) {
        primaryA.setTextColor(color)
        primaryB.setTextColor(color)
    }

    fun setTextAnimated(next: String, animate: Boolean = true) {
        if (next == currentText) return
        currentText = next

        val incoming = if (showingA) primaryB else primaryA
        val outgoing = if (showingA) primaryA else primaryB
        showingA = !showingA

        incoming.animate().cancel()
        outgoing.animate().cancel()
        incoming.text = next

        if (!animate || !isAttachedToWindow) {
            incoming.alpha = 1f
            incoming.translationY = 0f
            outgoing.alpha = 0f
            outgoing.translationY = 0f
            return
        }

        val shiftPx = dp(12).toFloat()
        outgoing.animate()
            .translationY(-shiftPx)
            .alpha(0f)
            .setDuration(260L)
            .setInterpolator(smoothInterp)
            .start()

        incoming.translationY = shiftPx
        incoming.alpha = 0f
        incoming.animate()
            .translationY(0f)
            .alpha(1f)
            .setDuration(340L)
            .setInterpolator(smoothInterp)
            .start()
    }
}

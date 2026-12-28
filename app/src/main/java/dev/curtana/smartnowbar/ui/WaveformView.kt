package dev.curtana.smartnowbar.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import kotlin.math.sin

/**
 * Lightweight 4-bar animated audio waveform for media playback.
 * Runs only while visible, attached, and actively playing.
 */
class WaveformView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#7FB7FF")
        style = Paint.Style.FILL
    }
    private var playing = false
    private var phase = 0f
    private var ticking = false

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!playing || !isAttachedToWindow || visibility != VISIBLE) {
                ticking = false
                return
            }
            phase += 0.35f
            invalidate()
            postDelayed(this, 110L)
        }
    }

    fun setBarColor(color: Int) {
        paint.color = color
        invalidate()
    }

    fun setPlaying(isPlaying: Boolean) {
        if (playing == isPlaying) return
        playing = isPlaying
        if (playing && isAttachedToWindow && visibility == VISIBLE) {
            startTicker()
        } else {
            stopTicker()
            invalidate()
        }
    }

    private fun startTicker() {
        if (ticking) return
        ticking = true
        post(tickRunnable)
    }

    private fun stopTicker() {
        if (!ticking) return
        ticking = false
        removeCallbacks(tickRunnable)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (playing && visibility == VISIBLE) startTicker()
    }

    override fun onDetachedFromWindow() {
        stopTicker()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE && playing && isAttachedToWindow) startTicker()
        else stopTicker()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val bars = 4
        val gap = w * 0.14f
        val barW = ((w - gap * (bars - 1)) / bars).coerceAtLeast(2f)
        val radius = barW / 2f

        for (i in 0 until bars) {
            val frac = if (playing) {
                val wave = (sin(phase + i * 1.15f) + 1f) * 0.5f
                0.28f + wave * 0.72f
            } else {
                if (i % 2 == 0) 0.35f else 0.55f
            }
            val barH = (h * frac).coerceAtLeast(barW)
            val left = i * (barW + gap)
            val top = (h - barH) / 2f
            canvas.drawRoundRect(left, top, left + barW, top + barH, radius, radius, paint)
        }
    }
}

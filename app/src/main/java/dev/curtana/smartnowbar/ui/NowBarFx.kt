package dev.curtana.smartnowbar.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.View
import android.widget.TextView

/** Pill background: shaded fill, two drifting curve lines and a light that orbits the edge. */
class AuroraDrawable(
    private val fill: Int,
    private val accent: Int,
    private val radius: Float,
    private val density: Float
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val clip = Path()
    private val wave = Path()
    private val matrix = Matrix()
    private var sweep: SweepGradient? = null
    private var shade: LinearGradient? = null
    private val tick = Runnable { invalidateSelf() }

    override fun onBoundsChange(b: Rect) {
        rect.set(b)
        rect.inset(density, density)
        if (rect.width() <= 0f || rect.height() <= 0f) {
            sweep = null
            shade = null
            return
        }
        clip.reset()
        clip.addRoundRect(rect, radius, radius, Path.Direction.CW)
        sweep = SweepGradient(
            rect.centerX(), rect.centerY(),
            intArrayOf(tone(30), tone(255), 0xFFC084FC.toInt(), tone(30), tone(30)),
            floatArrayOf(0f, 0.2f, 0.34f, 0.55f, 1f)
        )
        shade = LinearGradient(
            0f, rect.top, 0f, rect.bottom,
            blend(fill, accent, 0.16f), fill, Shader.TileMode.CLAMP
        )
    }

    override fun setVisible(visible: Boolean, restart: Boolean): Boolean {
        val changed = super.setVisible(visible, restart)
        if (!visible) {
            unscheduleSelf(tick)
        } else if (changed || restart) {
            invalidateSelf()
        }
        return changed
    }

    override fun draw(canvas: Canvas) {
        if (rect.width() <= 0f || rect.height() <= 0f) return
        // Clock-based phase, so re-rendering the bar never restarts the motion.
        val t = SystemClock.uptimeMillis()
        paint.style = Paint.Style.FILL
        paint.color = Color.BLACK
        paint.shader = shade
        canvas.drawRoundRect(rect, radius, radius, paint)

        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = density
        canvas.save()
        canvas.clipPath(clip)
        for (i in 0..1) {
            val shift = ((t % (4000L + i * 2000L)) / (4000f + i * 2000f)) * rect.width()
            val y = rect.top + rect.height() * (0.62f + i * 0.16f)
            val half = rect.width() / 2f
            wave.reset()
            val x = rect.left - rect.width() + shift
            wave.moveTo(x, y)
            repeat(4) {
                wave.rQuadTo(half / 2f, -rect.height() * 0.28f, half, 0f)
                wave.rQuadTo(half / 2f, rect.height() * 0.28f, half, 0f)
            }
            paint.color = tone(38 - i * 14)
            canvas.drawPath(wave, paint)
        }
        canvas.restore()

        matrix.setRotate((t % 3600L) / 10f, rect.centerX(), rect.centerY())
        sweep?.setLocalMatrix(matrix)
        paint.shader = sweep
        paint.color = Color.BLACK
        paint.strokeWidth = 1.4f * density
        canvas.drawRoundRect(rect, radius, radius, paint)

        unscheduleSelf(tick)
        if (isVisible && ValueAnimator.areAnimatorsEnabled()) {
            scheduleSelf(tick, t + 33L) // ~30 fps to save battery
        }
    }

    private fun tone(a: Int) = (accent and 0x00FFFFFF) or (a shl 24)

    private fun blend(a: Int, b: Int, f: Float) = Color.argb(
        Color.alpha(a),
        (Color.red(a) * (1 - f) + Color.red(b) * f).toInt(),
        (Color.green(a) * (1 - f) + Color.green(b) * f).toInt(),
        (Color.blue(a) * (1 - f) + Color.blue(b) * f).toInt()
    )

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(filter: ColorFilter?) {}

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** Lyric line that fills with colour as it is sung. Timing is estimated from line length. */
class KaraokeTextView(context: Context, private val accent: Int) : TextView(context) {
    companion object {
        private var line = ""
        private var startedAt = 0L
    }

    override fun onDraw(canvas: Canvas) {
        val current = text?.toString().orEmpty()
        if (current.isEmpty()) {
            paint.shader = null
            super.onDraw(canvas)
            return
        }
        val now = SystemClock.uptimeMillis()
        if (current != line) {
            line = current
            startedAt = now
        }
        val duration = (current.length * 85L).coerceIn(1200L, 6000L)
        val p = ((now - startedAt) / duration.toFloat()).coerceIn(0f, 1f)
        val w = minOf(paint.measureText(current), width.toFloat()).coerceAtLeast(1f)
        paint.shader = LinearGradient(
            0f, 0f, w, 0f,
            intArrayOf(accent, Color.WHITE, 0x66FFFFFF, 0x66FFFFFF),
            floatArrayOf(0f, p, minOf(p + 0.08f, 1f), 1f),
            Shader.TileMode.CLAMP
        )
        super.onDraw(canvas)
        if (p < 1f && isAttachedToWindow) postInvalidateOnAnimation()
    }
}

/** Circular battery gauge with the side label and percentage inside. */
class BatteryRingView(
    context: Context,
    private val label: String,
    private val percent: Int,
    accent: Int
) : View(context) {
    private val color = if (percent <= 20) 0xFFEF4444.toInt() else accent
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val born = SystemClock.uptimeMillis()

    override fun onDraw(canvas: Canvas) {
        val d = resources.displayMetrics.density
        val cx = width / 2f
        val cy = height / 2f
        val r = (minOf(cx, cy) - 4f * d).coerceAtLeast(1f)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 5f * d
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = 0xFF252F42.toInt()
        canvas.drawCircle(cx, cy, r, paint)

        val t = ((SystemClock.uptimeMillis() - born) / 600f).coerceIn(0f, 1f)
        val eased = 1f - (1f - t) * (1f - t)
        paint.color = color
        canvas.drawArc(cx - r, cy - r, cx + r, cy + r, -90f, 3.6f * percent * eased, false, paint)

        paint.style = Paint.Style.FILL
        paint.textAlign = Paint.Align.CENTER
        paint.typeface = Typeface.DEFAULT_BOLD
        paint.color = Color.WHITE
        paint.textSize = 14f * d
        canvas.drawText("$percent%", cx, cy + 2f * d, paint)
        paint.color = 0xFF94A3B8.toInt()
        paint.textSize = 9f * d
        canvas.drawText(label, cx, cy + 14f * d, paint)
        if (t < 1f && isAttachedToWindow) postInvalidateOnAnimation()
    }
}

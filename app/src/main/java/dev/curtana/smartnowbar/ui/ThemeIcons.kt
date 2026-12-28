package dev.curtana.smartnowbar.ui

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.CornerPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable

/**
 * Pure Canvas vector drawables so icons stay razor sharp across densities with zero
 * missing emoji boxes or dated system media icons.
 * Media transport glyphs (PLAY / PAUSE / PREV / NEXT) share an identical optical height
 * (~0.60 * size) with YouTube Music-style rounded corners so Play/Pause never jumps.
 */
object ThemeIcons {

    enum class Kind {
        EARBUDS,
        LIGHTNING,
        TORCH,
        BELL,
        MUSIC_NOTE,
        PREV,
        NEXT,
        PLAY,
        PAUSE
    }

    fun icon(kind: Kind, color: Int): Drawable = object : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.FILL
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        override fun draw(canvas: Canvas) {
            val w = bounds.width().toFloat()
            val h = bounds.height().toFloat()
            if (w <= 0f || h <= 0f) return
            val cx = bounds.left + w / 2f
            val cy = bounds.top + h / 2f
            val s = minOf(w, h)

            when (kind) {
                Kind.EARBUDS -> {
                    val r = s * 0.145f
                    canvas.drawCircle(cx - s * 0.21f, cy - s * 0.10f, r, paint)
                    canvas.drawRoundRect(
                        RectF(cx - s * 0.20f, cy - s * 0.08f, cx - s * 0.11f, cy + s * 0.28f),
                        s * 0.045f, s * 0.045f, paint
                    )
                    canvas.drawCircle(cx + s * 0.21f, cy - s * 0.10f, r, paint)
                    canvas.drawRoundRect(
                        RectF(cx + s * 0.11f, cy - s * 0.08f, cx + s * 0.20f, cy + s * 0.28f),
                        s * 0.045f, s * 0.045f, paint
                    )
                    val stroke = Paint(paint).apply {
                        style = Paint.Style.STROKE
                        strokeWidth = s * 0.06f
                        alpha = 180
                    }
                    canvas.drawArc(
                        RectF(cx - s * 0.10f, cy - s * 0.30f, cx + s * 0.10f, cy - s * 0.08f),
                        215f, 110f, false, stroke
                    )
                }

                Kind.LIGHTNING -> {
                    val path = Path().apply {
                        moveTo(cx + s * 0.06f, cy - s * 0.38f)
                        lineTo(cx - s * 0.24f, cy + s * 0.04f)
                        lineTo(cx - s * 0.01f, cy + s * 0.04f)
                        lineTo(cx - s * 0.08f, cy + s * 0.38f)
                        lineTo(cx + s * 0.24f, cy - s * 0.04f)
                        lineTo(cx + s * 0.01f, cy - s * 0.04f)
                        close()
                    }
                    canvas.drawPath(path, paint)
                }

                Kind.TORCH -> {
                    val body = Path().apply {
                        moveTo(cx - s * 0.20f, cy - s * 0.30f)
                        lineTo(cx + s * 0.20f, cy - s * 0.30f)
                        lineTo(cx + s * 0.11f, cy - s * 0.05f)
                        lineTo(cx + s * 0.11f, cy + s * 0.34f)
                        lineTo(cx - s * 0.11f, cy + s * 0.34f)
                        lineTo(cx - s * 0.11f, cy - s * 0.05f)
                        close()
                    }
                    canvas.drawPath(body, paint)
                    canvas.drawRoundRect(
                        RectF(cx - s * 0.22f, cy - s * 0.37f, cx + s * 0.22f, cy - s * 0.29f),
                        s * 0.04f, s * 0.04f, paint
                    )
                }

                Kind.BELL -> {
                    val dome = Path().apply {
                        moveTo(cx - s * 0.28f, cy + s * 0.18f)
                        cubicTo(cx - s * 0.28f, cy - s * 0.28f, cx + s * 0.28f, cy - s * 0.28f, cx + s * 0.28f, cy + s * 0.18f)
                        close()
                    }
                    canvas.drawPath(dome, paint)
                    canvas.drawRoundRect(
                        RectF(cx - s * 0.33f, cy + s * 0.14f, cx + s * 0.33f, cy + s * 0.23f),
                        s * 0.04f, s * 0.04f, paint
                    )
                    canvas.drawCircle(cx, cy + s * 0.30f, s * 0.075f, paint)
                }

                Kind.MUSIC_NOTE -> {
                    canvas.drawCircle(cx - s * 0.11f, cy + s * 0.20f, s * 0.13f, paint)
                    canvas.drawRoundRect(
                        RectF(cx - s * 0.02f, cy - s * 0.32f, cx + s * 0.07f, cy + s * 0.22f),
                        s * 0.03f, s * 0.03f, paint
                    )
                    val flag = Path().apply {
                        moveTo(cx + s * 0.02f, cy - s * 0.32f)
                        lineTo(cx + s * 0.28f, cy - s * 0.20f)
                        lineTo(cx + s * 0.28f, cy - s * 0.05f)
                        lineTo(cx + s * 0.02f, cy - s * 0.17f)
                        close()
                    }
                    canvas.drawPath(flag, paint)
                }

                Kind.PLAY -> {
                    // Optically centered YT Music-style rounded play triangle (height 0.60s)
                    val triPaint = Paint(paint).apply {
                        pathEffect = CornerPathEffect(s * 0.055f)
                    }
                    val path = Path().apply {
                        moveTo(cx - s * 0.19f, cy - s * 0.32f)
                        lineTo(cx + s * 0.30f, cy)
                        lineTo(cx - s * 0.19f, cy + s * 0.32f)
                        close()
                    }
                    canvas.drawPath(path, triPaint)
                }

                Kind.PAUSE -> {
                    // Matching bold rounded pause bars (height 0.58s, centered)
                    val halfH = s * 0.29f
                    val r = s * 0.045f
                    canvas.drawRoundRect(
                        RectF(cx - s * 0.22f, cy - halfH, cx - s * 0.06f, cy + halfH),
                        r, r, paint
                    )
                    canvas.drawRoundRect(
                        RectF(cx + s * 0.06f, cy - halfH, cx + s * 0.22f, cy + halfH),
                        r, r, paint
                    )
                }

                Kind.NEXT -> {
                    // Uniform height (0.58s) rounded skip-next triangle + crisp vertical bar
                    val halfH = s * 0.29f
                    val triPaint = Paint(paint).apply {
                        pathEffect = CornerPathEffect(s * 0.04f)
                    }
                    val tri = Path().apply {
                        moveTo(cx - s * 0.28f, cy - halfH)
                        lineTo(cx + s * 0.14f, cy)
                        lineTo(cx - s * 0.28f, cy + halfH)
                        close()
                    }
                    canvas.drawPath(tri, triPaint)
                    canvas.drawRoundRect(
                        RectF(cx + s * 0.15f, cy - halfH, cx + s * 0.25f, cy + halfH),
                        s * 0.04f, s * 0.04f, paint
                    )
                }

                Kind.PREV -> {
                    // Uniform height (0.58s) crisp vertical bar + rounded skip-prev triangle
                    val halfH = s * 0.29f
                    val triPaint = Paint(paint).apply {
                        pathEffect = CornerPathEffect(s * 0.04f)
                    }
                    val tri = Path().apply {
                        moveTo(cx + s * 0.28f, cy - halfH)
                        lineTo(cx - s * 0.14f, cy)
                        lineTo(cx + s * 0.28f, cy + halfH)
                        close()
                    }
                    canvas.drawPath(tri, triPaint)
                    canvas.drawRoundRect(
                        RectF(cx - s * 0.25f, cy - halfH, cx - s * 0.15f, cy + halfH),
                        s * 0.04f, s * 0.04f, paint
                    )
                }
            }
        }

        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}

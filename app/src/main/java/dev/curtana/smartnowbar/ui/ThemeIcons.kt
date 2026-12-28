package dev.curtana.smartnowbar.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable

/**
 * Pure Canvas vector drawables so icons stay razor sharp across densities with zero
 * missing emoji boxes or dated system media icons.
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
                    // Left & right sleek wireless earbuds silhouettes
                    val r = s * 0.145f
                    // Left bud head + stem
                    canvas.drawCircle(cx - s * 0.21f, cy - s * 0.10f, r, paint)
                    canvas.drawRoundRect(
                        RectF(cx - s * 0.20f, cy - s * 0.08f, cx - s * 0.11f, cy + s * 0.28f),
                        s * 0.045f, s * 0.045f, paint
                    )
                    // Right bud head + stem
                    canvas.drawCircle(cx + s * 0.21f, cy - s * 0.10f, r, paint)
                    canvas.drawRoundRect(
                        RectF(cx + s * 0.11f, cy - s * 0.08f, cx + s * 0.20f, cy + s * 0.28f),
                        s * 0.045f, s * 0.045f, paint
                    )
                    // Tiny subtle wireless wave arc between them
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
                    val path = Path().apply {
                        moveTo(cx - s * 0.18f, cy - s * 0.28f)
                        lineTo(cx + s * 0.28f, cy)
                        lineTo(cx - s * 0.18f, cy + s * 0.28f)
                        close()
                    }
                    canvas.drawPath(path, paint)
                }

                Kind.PAUSE -> {
                    canvas.drawRoundRect(
                        RectF(cx - s * 0.22f, cy - s * 0.26f, cx - s * 0.06f, cy + s * 0.26f),
                        s * 0.045f, s * 0.045f, paint
                    )
                    canvas.drawRoundRect(
                        RectF(cx + s * 0.06f, cy - s * 0.26f, cx + s * 0.22f, cy + s * 0.26f),
                        s * 0.045f, s * 0.045f, paint
                    )
                }

                Kind.NEXT -> {
                    val tri = Path().apply {
                        moveTo(cx - s * 0.26f, cy - s * 0.24f)
                        lineTo(cx + s * 0.10f, cy)
                        lineTo(cx - s * 0.26f, cy + s * 0.24f)
                        close()
                    }
                    canvas.drawPath(tri, paint)
                    canvas.drawRoundRect(
                        RectF(cx + s * 0.14f, cy - s * 0.24f, cx + s * 0.24f, cy + s * 0.24f),
                        s * 0.035f, s * 0.035f, paint
                    )
                }

                Kind.PREV -> {
                    val tri = Path().apply {
                        moveTo(cx + s * 0.26f, cy - s * 0.24f)
                        lineTo(cx - s * 0.10f, cy)
                        lineTo(cx + s * 0.26f, cy + s * 0.24f)
                        close()
                    }
                    canvas.drawPath(tri, paint)
                    canvas.drawRoundRect(
                        RectF(cx - s * 0.24f, cy - s * 0.24f, cx - s * 0.14f, cy + s * 0.24f),
                        s * 0.035f, s * 0.035f, paint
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

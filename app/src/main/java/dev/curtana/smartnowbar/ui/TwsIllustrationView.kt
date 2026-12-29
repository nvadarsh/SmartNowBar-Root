package dev.curtana.smartnowbar.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.view.View

class TwsIllustrationView(context: Context) : View(context) {
    private var ledColor: Int = Color.parseColor("#22C55E")
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun setLedColor(color: Int) {
        ledColor = color
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val cx = w * 0.5f
        val caseW = w * 0.78f
        val caseLeft = cx - caseW / 2f
        val caseRight = cx + caseW / 2f

        paint.shader = LinearGradient(
            cx, h * 0.14f, cx, h * 0.52f,
            Color.parseColor("#2B313E"), Color.parseColor("#0A0D12"),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(
            RectF(caseLeft + caseW * 0.03f, h * 0.14f, caseRight - caseW * 0.03f, h * 0.54f),
            w * 0.24f, w * 0.24f, paint
        )

        paint.shader = null
        paint.color = Color.parseColor("#181C24")
        canvas.drawRoundRect(
            RectF(caseLeft + caseW * 0.12f, h * 0.24f, caseRight - caseW * 0.12f, h * 0.52f),
            w * 0.16f, w * 0.16f, paint
        )

        paint.color = Color.parseColor("#353C4B")
        canvas.drawCircle(cx - caseW * 0.19f, h * 0.42f, w * 0.115f, paint)
        paint.color = Color.parseColor("#1D222C")
        canvas.drawCircle(cx - caseW * 0.19f, h * 0.42f, w * 0.075f, paint)
        paint.color = Color.parseColor("#4B5567")
        canvas.drawCircle(cx - caseW * 0.22f, h * 0.39f, w * 0.025f, paint)

        val rcx = cx + caseW * 0.20f
        val rcy = h * 0.30f
        paint.shader = LinearGradient(
            rcx - w * 0.06f, rcy, rcx + w * 0.06f, h * 0.54f,
            Color.parseColor("#4B5567"), Color.parseColor("#1B202A"),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(
            RectF(rcx - w * 0.035f, rcy + w * 0.02f, rcx + w * 0.045f, h * 0.55f),
            w * 0.03f, w * 0.03f, paint
        )
        paint.shader = LinearGradient(
            rcx - w * 0.10f, rcy - w * 0.08f, rcx + w * 0.10f, rcy + w * 0.08f,
            Color.parseColor("#545E70"), Color.parseColor("#1E232E"),
            Shader.TileMode.CLAMP
        )
        canvas.drawOval(RectF(rcx - w * 0.11f, rcy - w * 0.085f, rcx + w * 0.11f, rcy + w * 0.085f), paint)
        paint.shader = null
        paint.color = Color.parseColor("#0C0E13")
        canvas.drawOval(RectF(rcx - w * 0.13f, rcy - w * 0.04f, rcx - w * 0.05f, rcy + w * 0.045f), paint)

        paint.shader = LinearGradient(
            cx, h * 0.48f, cx, h * 0.90f,
            Color.parseColor("#323947"), Color.parseColor("#0E1117"),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(
            RectF(caseLeft, h * 0.47f, caseRight, h * 0.89f),
            w * 0.22f, w * 0.22f, paint
        )

        paint.shader = null
        paint.color = Color.parseColor("#4D586D")
        paint.strokeWidth = (w * 0.018f).coerceAtLeast(1.2f)
        canvas.drawLine(caseLeft + w * 0.04f, h * 0.48f, caseRight - w * 0.04f, h * 0.48f, paint)

        paint.color = ledColor
        canvas.drawCircle(cx, h * 0.72f, (w * 0.026f).coerceAtLeast(2f), paint)
    }
}

package dev.curtana.smartnowbar.ui

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.abs

data class TabPalette(
    val topColor: Int,
    val bottomColor: Int,
    val accentColor: Int
)

object PaletteExtractor {
    private var lastKey: String = ""
    private var lastPalette: TabPalette? = null

    private val defaultMediaPalette = TabPalette(
        topColor = Color.parseColor("#2A1624"),
        bottomColor = Color.parseColor("#11131E"),
        accentColor = Color.parseColor("#F472B6")
    )

    fun extractForMedia(cacheKey: String, bitmap: Bitmap?): TabPalette {
        if (bitmap == null || bitmap.isRecycled) return defaultMediaPalette
        val cached = lastPalette
        if (cacheKey == lastKey && cached != null) return cached

        val palette = runCatching {
            val tiny = Bitmap.createScaledBitmap(bitmap, 8, 8, true)
            val hsv = FloatArray(3)
            var bestScore = -1f
            var bestHue = 330f
            var bestSat = 0.55f

            for (y in 0 until tiny.height) {
                for (x in 0 until tiny.width) {
                    val px = tiny.getPixel(x, y)
                    Color.colorToHSV(px, hsv)
                    val sat = hsv[1]
                    val value = hsv[2]
                    // Prefer rich mid-tone colors over flat black/white borders
                    val score = sat * (1f - abs(value - 0.58f))
                    if (score > bestScore && value > 0.14f) {
                        bestScore = score
                        bestHue = hsv[0]
                        bestSat = sat
                    }
                }
            }
            if (tiny != bitmap) tiny.recycle()

            val accent = Color.HSVToColor(floatArrayOf(bestHue, bestSat.coerceIn(0.45f, 0.85f), 0.94f))
            val top = Color.HSVToColor(floatArrayOf(bestHue, bestSat.coerceIn(0.38f, 0.72f), 0.28f))
            val bottom = Color.HSVToColor(floatArrayOf(bestHue, bestSat.coerceIn(0.28f, 0.55f), 0.11f))
            TabPalette(top, bottom, accent)
        }.getOrDefault(defaultMediaPalette)

        lastKey = cacheKey
        lastPalette = palette
        return palette
    }
}

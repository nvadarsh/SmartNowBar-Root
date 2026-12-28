package dev.curtana.smartnowbar.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import dev.curtana.smartnowbar.core.ActivityCard
import dev.curtana.smartnowbar.core.CardDismissAction
import dev.curtana.smartnowbar.core.CompactSlot
import dev.curtana.smartnowbar.core.NowBarConfig
import dev.curtana.smartnowbar.core.SmartNowBarEngine
import dev.curtana.smartnowbar.core.SmartNowBarState
import java.util.Locale

/**
 * Single unified renderer powering both:
 *  - Mode.COMPACT_STATUS_BAR (capsule beside the clock, left of curtana's center punch-hole)
 *  - Mode.EXPANDED_LOCK_SCREEN (media, blurred artwork backdrop, lyrics, BT, charging, activity cards)
 */
class SmartNowBarView(
    context: Context,
    private val mode: Mode,
    private val engine: SmartNowBarEngine,
    private val onDismissAction: (CardDismissAction?, String) -> Unit,
    private val onCompactTap: (() -> Unit)? = null,
    private val onClosePeek: (() -> Unit)? = null
) : FrameLayout(context) {

    enum class Mode {
        COMPACT_STATUS_BAR,
        EXPANDED_LOCK_SCREEN
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun parseColorSafe(hex: String, fallback: String): Int =
        runCatching { Color.parseColor(hex) }.getOrElse { Color.parseColor(fallback) }

    private fun withAlphaPercent(color: Int, alphaPercent: Int): Int {
        val a = ((alphaPercent.coerceIn(15, 100) / 100f) * 255f).toInt()
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
    }

    private fun roundedBg(color: Int, radiusDp: Int, strokeColor: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeColor != null) setStroke(dp(1), strokeColor)
        }

    fun render(state: SmartNowBarState, artwork: Bitmap?, config: NowBarConfig) {
        removeAllViews()
        clipToOutline = true
        when (mode) {
            Mode.COMPACT_STATUS_BAR -> renderCompact(state, config)
            Mode.EXPANDED_LOCK_SCREEN -> renderExpanded(state, artwork, config)
        }
    }

    private fun renderCompact(state: SmartNowBarState, config: NowBarConfig) {
        val slot = engine.selectCompactSlot(state)
        if (slot is CompactSlot.Hidden) {
            visibility = View.GONE
            return
        }
        visibility = View.VISIBLE

        val bgBase = parseColorSafe(config.bgColorHex, "#141820")
        val accent = parseColorSafe(config.accentColorHex, "#7FB7FF")
        val pillHeight = dp(config.compactHeightDp.coerceIn(20, 36))

        background = roundedBg(
            color = withAlphaPercent(bgBase, config.bgAlphaPercent),
            radiusDp = config.cornerRadiusDp.coerceIn(10, 24),
            strokeColor = withAlphaPercent(accent, 40)
        )

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(9), 0, dp(9), 0)
            layoutParams = LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, pillHeight)
            setOnClickListener { onCompactTap?.invoke() }
        }

        val maxTextPx = (state.availableWidthPx - dp(32)).coerceAtLeast(dp(44))

        val labelText = when (slot) {
            is CompactSlot.Progress -> slot.label
            is CompactSlot.Lyric -> slot.text
            is CompactSlot.Media -> if (slot.isPlaying) "▶ ${slot.title}" else slot.title
            is CompactSlot.Bluetooth -> slot.batteryPercent?.let { "BT ${slot.name} $it%" } ?: "BT ${slot.name}"
            is CompactSlot.Charging -> String.format(Locale.US, "⚡ %.1fW · %d%%", slot.watts, slot.percent)
            is CompactSlot.Activity -> slot.label
            CompactSlot.Hidden -> ""
        }

        if (slot is CompactSlot.Progress) {
            row.addView(ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
                isIndeterminate = slot.indeterminate
                max = 100
                progress = ((slot.fraction ?: 0f) * 100).toInt()
                layoutParams = LinearLayout.LayoutParams(dp(30), dp(4)).apply { marginEnd = dp(6) }
            })
        }

        row.addView(TextView(context).apply {
            text = labelText
            textSize = 11f
            setTextColor(Color.parseColor("#EEF2F7"))
            setTypeface(typeface, Typeface.BOLD)
            isSingleLine = true
            maxWidth = maxTextPx
            ellipsize = TextUtils.TruncateAt.MARQUEE
            isSelected = true
        })

        addView(row)
    }

    private fun renderExpanded(state: SmartNowBarState, artwork: Bitmap?, config: NowBarConfig) {
        visibility = View.VISIBLE

        val bgBase = parseColorSafe(config.bgColorHex, "#141820")
        val accent = parseColorSafe(config.accentColorHex, "#7FB7FF")
        val radius = config.cornerRadiusDp.coerceIn(12, 28)

        background = roundedBg(
            color = withAlphaPercent(bgBase, config.bgAlphaPercent),
            radiusDp = radius,
            strokeColor = Color.parseColor("#334155")
        )

        // Hardware-blurred artwork layer behind content (never blurs text).
        if (config.enableArtBlur && artwork != null) {
            val blurView = ImageView(context).apply {
                setImageBitmap(artwork)
                scaleType = ImageView.ScaleType.CENTER_CROP
                alpha = 0.28f
                setRenderEffect(RenderEffect.createBlurEffect(28f, 28f, Shader.TileMode.CLAMP))
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            }
            addView(blurView)
        }

        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }

        if (onClosePeek != null) {
            val peekHeader = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT,
                    LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
            }
            peekHeader.addView(TextView(context).apply {
                text = "Smart Now Bar"
                textSize = 11f
                setTextColor(accent)
                setTypeface(typeface, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            })
            peekHeader.addView(TextView(context).apply {
                text = "✕ Close"
                textSize = 11f
                setTextColor(Color.parseColor("#DCE3EE"))
                background = roundedBg(Color.parseColor("#2A3242"), 10)
                setPadding(dp(8), dp(3), dp(8), dp(3))
                setOnClickListener { onClosePeek.invoke() }
            })
            col.addView(peekHeader)
        }

        var renderedAnything = false

        // 1. Media + Artwork + Active Lyric
        state.media?.let { media ->
            renderedAnything = true
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT,
                    LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) }
            }

            if (artwork != null) {
                row.addView(ImageView(context).apply {
                    setImageBitmap(artwork)
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    background = roundedBg(Color.parseColor("#222834"), 10)
                    clipToOutline = true
                    layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(12) }
                })
            }

            val textCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            }
            textCol.addView(TextView(context).apply {
                text = media.title
                textSize = 15f
                setTextColor(Color.parseColor("#F5F7FA"))
                setTypeface(typeface, Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            if (media.artist.isNotBlank()) {
                textCol.addView(TextView(context).apply {
                    text = media.artist
                    textSize = 12f
                    setTextColor(Color.parseColor("#B0BAC9"))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
            }
            if (media.isPlaying && !state.lyric?.text.isNullOrBlank()) {
                textCol.addView(TextView(context).apply {
                    text = state.lyric?.text
                    textSize = 12f
                    setTextColor(accent)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, dp(2), 0, 0)
                })
            }
            row.addView(textCol)
            row.addView(buildCloseButton("Stop", CardDismissAction.StopMedia(media.packageName), "Media: ${media.title}"))
            col.addView(row)
        }

        // 2. Bluetooth & Charging Pills
        val bt = state.bluetooth?.takeIf { "bt:${it.address}" !in state.hiddenLocalIds }
        val ch = state.charging?.takeIf { it.isPlugged && "chg:active" !in state.hiddenLocalIds }
        if (bt != null || ch != null) {
            renderedAnything = true
            if (bt != null) {
                val twsParts = listOfNotNull(
                    bt.leftPercent?.let { "L $it%" },
                    bt.rightPercent?.let { "R $it%" },
                    bt.casePercent?.let { "Case $it%" }
                )
                val suffix = when {
                    twsParts.isNotEmpty() -> " · ${twsParts.joinToString(" / ")}"
                    bt.batteryPercent != null -> " · ${bt.batteryPercent}%"
                    else -> ""
                }
                col.addView(
                    buildPillRow(
                        label = "BT · ${bt.deviceName}$suffix",
                        action = CardDismissAction.HideLocalCard("bt:${bt.address}"),
                        actionTag = "Hide",
                        logName = "BT pill"
                    )
                )
            }
            if (ch != null) {
                val typeTag = ch.usbType?.let { " ($it)" }.orEmpty()
                val label = String.format(
                    Locale.US,
                    "%s%s · %d%% · %.2fW · %.0fmA · %.2fV · %.1f°C",
                    if (ch.isCharging) "Charging" else "Plugged",
                    typeTag,
                    ch.percent,
                    ch.watts,
                    ch.currentMa,
                    ch.voltageV,
                    ch.tempC
                )
                col.addView(
                    buildPillRow(
                        label = label,
                        action = CardDismissAction.HideLocalCard("chg:active"),
                        actionTag = "Hide",
                        logName = "Charging pill"
                    )
                )
            }
        }

        // 3. Ongoing / Progress Activity Cards
        val cards = engine.visibleActivities(state)
        if (cards.isNotEmpty()) {
            renderedAnything = true
            cards.forEach { card -> col.addView(buildActivityCard(card)) }
        }

        if (!renderedAnything) {
            col.addView(TextView(context).apply {
                text = "No active media, Bluetooth device, charging session, or ongoing progress notifications."
                textSize = 12f
                setTextColor(Color.parseColor("#9AA5B6"))
            })
        }

        addView(col)
    }

    private fun buildPillRow(
        label: String,
        action: CardDismissAction,
        actionTag: String,
        logName: String
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = roundedBg(Color.parseColor("#33222A38"), 12)
        setPadding(dp(10), dp(6), dp(8), dp(6))
        layoutParams = LinearLayout.LayoutParams(
            LayoutParams.MATCH_PARENT,
            LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) }

        addView(TextView(context).apply {
            text = label
            textSize = 12f
            setTextColor(Color.parseColor("#E5EBF5"))
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        addView(buildCloseButton(actionTag, action, logName))
    }

    private fun buildActivityCard(card: ActivityCard): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = roundedBg(Color.parseColor("#441E2430"), 14, Color.parseColor("#354054"))
        setPadding(dp(10), dp(8), dp(10), dp(8))
        layoutParams = LinearLayout.LayoutParams(
            LayoutParams.MATCH_PARENT,
            LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) }

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        textCol.addView(TextView(context).apply {
            text = card.title
            textSize = 13f
            setTextColor(Color.parseColor("#F1F5FA"))
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        if (card.subtitle.isNotBlank()) {
            textCol.addView(TextView(context).apply {
                text = card.subtitle
                textSize = 11f
                setTextColor(Color.parseColor("#A5B0C0"))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
        }
        header.addView(textCol)

        val actionLabel = when (card.dismissAction) {
            is CardDismissAction.CancelIntent -> "Cancel"
            is CardDismissAction.DismissNotification -> "Dismiss"
            is CardDismissAction.StopMedia -> "Stop"
            is CardDismissAction.HideLocalCard -> "Hide"
            null -> null
        }
        if (actionLabel != null) {
            header.addView(buildCloseButton(actionLabel, card.dismissAction, card.title))
        }
        addView(header)

        if (card.indeterminate || (card.progressMax != null && card.progressMax > 0)) {
            addView(ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
                isIndeterminate = card.indeterminate
                max = card.progressMax ?: 100
                progress = card.progress ?: 0
                layoutParams = LinearLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT,
                    dp(6)
                ).apply { topMargin = dp(6) }
            })
        }
    }

    private fun buildCloseButton(tag: String, action: CardDismissAction?, logName: String): TextView =
        TextView(context).apply {
            text = "✕ $tag"
            textSize = 11f
            setTextColor(Color.parseColor("#FF8F8F"))
            background = roundedBg(Color.parseColor("#552E2025"), 10)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(8) }
            setOnClickListener { onDismissAction(action, logName) }
        }
}

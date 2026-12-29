package dev.curtana.smartnowbar.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import dev.curtana.smartnowbar.core.ActivityCard
import dev.curtana.smartnowbar.core.AppInfoCache
import dev.curtana.smartnowbar.core.BluetoothSnapshot
import dev.curtana.smartnowbar.core.ChargingSnapshot
import dev.curtana.smartnowbar.core.CompactSlot
import dev.curtana.smartnowbar.core.MediaSnapshot
import dev.curtana.smartnowbar.core.NowBarConfig
import dev.curtana.smartnowbar.core.NowBarTab
import dev.curtana.smartnowbar.core.RecentAppEntry
import dev.curtana.smartnowbar.core.SmartNowBarEngine
import dev.curtana.smartnowbar.core.SmartNowBarRuntime
import dev.curtana.smartnowbar.core.SmartNowBarState
import dev.curtana.smartnowbar.core.SystemEventKind
import dev.curtana.smartnowbar.root.RootRecentAppsReader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs

/**
 * Smart Now Bar v9 (zero blur, manual themes, fixed-width pill, running-ticker tab slide,
 * 2-section expanded deck with lyrics above media controls, "Currently open" above icon,
 * markline-aligned width, 3x2 Recent Apps grid with close X, and per-MAC Bluetooth artwork).
 */
class SmartNowBarView(
    context: Context,
    private val mode: Mode,
    private val engine: SmartNowBarEngine,
    private val onCompactTap: (() -> Unit)? = null,
    private val onCompactSwipe: ((Int) -> Unit)? = null,
    private val onInteraction: (() -> Unit)? = null,
    private val onAppOpened: ((String) -> Unit)? = null
) : FrameLayout(context) {

    enum class Mode {
        COMPACT_STATUS_BAR,
        EXPANDED_LOCK_SCREEN
    }

    private var lastState: SmartNowBarState? = null
    private var lastConfig: NowBarConfig? = null
    private var lastCompactSlot: CompactSlot? = null
    private var lastCompactTabId: String? = null
    private var isScrubbingSeekBar = false

    private var mediaSeekBar: SeekBar? = null
    private var mediaElapsedTv: TextView? = null
    private var mediaDurationTv: TextView? = null
    private var autoCloseBar: View? = null
    private var waveformCompact: WaveformView? = null
    private var waveformExpanded: WaveformView? = null

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun parseColorSafe(hex: String, fallback: String): Int =
        runCatching { Color.parseColor(hex) }.getOrElse { Color.parseColor(fallback) }

    private fun withAlpha(color: Int, alphaPercent: Int): Int {
        val a = ((alphaPercent.coerceIn(10, 100) / 100f) * 255f).toInt()
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
    }

    private fun solidBg(
        color: Int,
        radiusDp: Int,
        strokeColor: Int? = null,
        strokeDp: Int = 1
    ): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
        if (strokeColor != null) setStroke(dp(strokeDp), strokeColor)
    }

    private fun applyCleanOutline(radiusDp: Int) {
        val r = dp(radiusDp).toFloat()
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                if (view.width > 0 && view.height > 0) {
                    outline.setRoundRect(0, 0, view.width, view.height, r)
                }
            }
        }
        clipToOutline = true
    }

    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
        if (mode == Mode.EXPANDED_LOCK_SCREEN && (ev?.action == MotionEvent.ACTION_DOWN || ev?.action == MotionEvent.ACTION_MOVE)) {
            onInteraction?.invoke()
        }
        return super.dispatchTouchEvent(ev)
    }

    fun getCurrentCompactSlot(): CompactSlot? = lastCompactSlot

    fun matchesTabSelection(state: SmartNowBarState, config: NowBarConfig): Boolean {
        val tabs = engine.buildActiveTabs(state, config)
        val idx = engine.resolveSelectedTabIndex(tabs, state)
        val curId = tabs.getOrNull(idx)?.tabId
        return curId != null && curId == lastCompactTabId
    }

    fun startAutoCloseBar(durationMs: Long) {
        val bar = autoCloseBar ?: return
        bar.animate().cancel()
        bar.visibility = View.VISIBLE
        bar.pivotX = 0f
        bar.scaleX = 1f
        bar.animate()
            .scaleX(0f)
            .setDuration(durationMs.coerceAtLeast(1_000L))
            .start()
    }

    fun stopAutoCloseBar() {
        val bar = autoCloseBar ?: return
        bar.animate().cancel()
        bar.visibility = View.GONE
    }

    fun updateLiveTicks() {
        val media = lastState?.media ?: return
        val posMs = media.estimatedPositionMs()
        if (!isScrubbingSeekBar) {
            mediaSeekBar?.let { sb ->
                if (media.durationMs > 0L) {
                    sb.progress = ((posMs.toFloat() / media.durationMs.toFloat()) * 1000f).toInt().coerceIn(0, 1000)
                }
            }
            mediaElapsedTv?.text = formatTime(posMs)
        }
        mediaDurationTv?.text = if (media.durationMs > 0L) formatTime(media.durationMs) else "--:--"
        waveformCompact?.setPlaying(media.isPlaying)
        waveformExpanded?.setPlaying(media.isPlaying)
    }

    fun render(
        state: SmartNowBarState,
        artwork: Bitmap?,
        config: NowBarConfig,
        showCountdownBar: Boolean = false,
        isLockScreen: Boolean = false
    ) {
        if (isScrubbingSeekBar) {
            lastState = state
            lastConfig = config
            return
        }
        lastState = state
        lastConfig = config
        mediaSeekBar = null
        mediaElapsedTv = null
        mediaDurationTv = null
        autoCloseBar = null
        waveformCompact = null
        waveformExpanded = null

        removeAllViews()
        applyCleanOutline(config.cornerRadiusDp.coerceIn(12, 26))

        when (mode) {
            Mode.COMPACT_STATUS_BAR -> renderCompact(state, config, isLockScreen)
            Mode.EXPANDED_LOCK_SCREEN -> renderExpanded(state, artwork, config, showCountdownBar, isLockScreen)
        }
    }

    // -----------------------------------------------------------------------
    // COMPACT PILL: Fixed width, manual theme, zero dots, running-ticker slide
    // -----------------------------------------------------------------------
    private fun renderCompact(state: SmartNowBarState, config: NowBarConfig, isLockScreen: Boolean) {
        val tabs = engine.buildActiveTabs(state, config)
        if (state.shadeExpanded || state.availableWidthPx < state.minReadableWidthPx || tabs.isEmpty()) {
            lastCompactSlot = CompactSlot.Hidden
            lastCompactTabId = null
            visibility = View.GONE
            return
        }
        val idx = engine.resolveSelectedTabIndex(tabs, state)
        val activeTab = tabs[idx]
        val slot = engine.tabToCompactSlot(activeTab)
        val tabChanged = lastCompactTabId != null && lastCompactTabId != activeTab.tabId
        lastCompactTabId = activeTab.tabId
        lastCompactSlot = slot
        visibility = View.VISIBLE

        val bgSolid = withAlpha(parseColorSafe(config.bgColorHex, "#050608"), config.bgAlphaPercent.coerceIn(85, 100))
        val accent = parseColorSafe(config.accentColorHex, "#7FB7FF")
        val radius = if (isLockScreen) 22 else config.cornerRadiusDp.coerceIn(12, 24)
        val pillHeight = if (isLockScreen) dp(42) else dp(config.compactHeightDp.coerceIn(24, 38))

        // Fixed width locked to user setting, clamped cleanly inside cutout / lock budget
        val desiredWidthPx = if (isLockScreen) {
            dp((config.compactFixedWidthDp + 44).coerceIn(160, 260))
        } else {
            dp(config.compactFixedWidthDp.coerceIn(104, 220))
        }
        val fixedWidthPx = desiredWidthPx.coerceAtMost(state.availableWidthPx.coerceAtLeast(dp(96)))

        background = solidBg(
            color = bgSolid,
            radiusDp = radius,
            strokeColor = if (config.enableGlowBorder) withAlpha(accent, 42) else Color.parseColor("#262D3B"),
            strokeDp = 1
        )
        elevation = if (isLockScreen) dp(4).toFloat() else 0f

        val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        var startX = 0f
        var consumedSwipe = false

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(9), 0, dp(10), 0)
            layoutParams = LayoutParams(fixedWidthPx, pillHeight)
            setOnTouchListener { v, ev ->
                val swipeTrigger = maxOf(dp(16).toFloat(), touchSlop * 1.15f)
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = ev.rawX
                        consumedSwipe = false
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = ev.rawX - startX
                        if (tabs.size > 1 && abs(dx) > swipeTrigger && !consumedSwipe) {
                            consumedSwipe = true
                            onCompactSwipe?.invoke(if (dx < 0) 1 else -1)
                        }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        val dx = ev.rawX - startX
                        if (!consumedSwipe && tabs.size > 1 && abs(dx) > swipeTrigger) {
                            consumedSwipe = true
                            onCompactSwipe?.invoke(if (dx < 0) 1 else -1)
                        } else if (!consumedSwipe) {
                            v.performClick()
                            onCompactTap?.invoke()
                        }
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        consumedSwipe = false
                        true
                    }
                    else -> false
                }
            }
        }

        // Leading icon: custom per-MAC TWS art -> app icon -> crisp vector icon
        val iconSize = dp(if (isLockScreen) 22 else 17)
        when (slot) {
            is CompactSlot.Bluetooth -> {
                val customBt = SmartNowBarRuntime.getBluetoothArtwork(context, state.bluetooth?.address)
                row.addView(ImageView(context).apply {
                    if (customBt != null) {
                        setImageBitmap(customBt)
                        scaleType = ImageView.ScaleType.CENTER_CROP
                    } else {
                        setImageDrawable(ThemeIcons.icon(ThemeIcons.Kind.EARBUDS, accent))
                        scaleType = ImageView.ScaleType.FIT_CENTER
                    }
                    layoutParams = LinearLayout.LayoutParams(iconSize, iconSize).apply { marginEnd = dp(6) }
                })
            }
            is CompactSlot.Charging -> row.addView(ImageView(context).apply {
                setImageDrawable(ThemeIcons.icon(ThemeIcons.Kind.LIGHTNING, accent))
                layoutParams = LinearLayout.LayoutParams(iconSize, iconSize).apply { marginEnd = dp(5) }
            })
            is CompactSlot.Torch -> row.addView(ImageView(context).apply {
                setImageDrawable(ThemeIcons.icon(ThemeIcons.Kind.TORCH, accent))
                layoutParams = LinearLayout.LayoutParams(iconSize, iconSize).apply { marginEnd = dp(5) }
            })
            is CompactSlot.SystemEvent -> row.addView(ImageView(context).apply {
                val k = when (slot.kind) {
                    SystemEventKind.CHARGING, SystemEventKind.LOW_BATTERY -> ThemeIcons.Kind.LIGHTNING
                    SystemEventKind.BLUETOOTH -> ThemeIcons.Kind.EARBUDS
                    SystemEventKind.TORCH -> ThemeIcons.Kind.TORCH
                    SystemEventKind.RINGER, SystemEventKind.DND -> ThemeIcons.Kind.BELL
                }
                setImageDrawable(ThemeIcons.icon(k, accent))
                layoutParams = LinearLayout.LayoutParams(iconSize, iconSize).apply { marginEnd = dp(5) }
            })
            else -> {
                val iconPkg = when (slot) {
                    is CompactSlot.PeekNotification -> slot.packageName
                    is CompactSlot.Call -> slot.packageName
                    is CompactSlot.Progress -> slot.packageName
                    is CompactSlot.Lyric -> slot.packageName
                    is CompactSlot.Media -> slot.packageName
                    is CompactSlot.Activity -> slot.packageName
                    is CompactSlot.CurrentApp -> slot.packageName
                    else -> null
                }
                if (iconPkg != null) {
                    val dr = AppInfoCache.getIcon(context, iconPkg) ?: ThemeIcons.icon(ThemeIcons.Kind.MUSIC_NOTE, accent)
                    row.addView(ImageView(context).apply {
                        setImageDrawable(dr)
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        layoutParams = LinearLayout.LayoutParams(iconSize, iconSize).apply {
                            if (!(slot is CompactSlot.CurrentApp && config.compactIconOnlyIdle)) marginEnd = dp(6)
                        }
                    })
                }
            }
        }

        if (slot is CompactSlot.CurrentApp && config.compactIconOnlyIdle) {
            addView(row)
            return
        }

        if (slot is CompactSlot.Progress) {
            row.addView(ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
                isIndeterminate = slot.indeterminate
                max = 100
                progress = ((slot.fraction ?: 0f) * 100).toInt()
                progressTintList = ColorStateList.valueOf(accent)
                layoutParams = LinearLayout.LayoutParams(dp(24), dp(4)).apply { marginEnd = dp(5) }
            })
        }

        val labelText = when (slot) {
            is CompactSlot.PeekNotification -> slot.title
            is CompactSlot.SystemEvent -> slot.label
            is CompactSlot.Call -> "Call · ${slot.label}"
            is CompactSlot.Progress -> slot.label
            is CompactSlot.Torch -> "Torch"
            is CompactSlot.Lyric -> slot.text
            is CompactSlot.Media -> slot.title
            is CompactSlot.Activity -> slot.label
            is CompactSlot.Bluetooth -> when {
                slot.leftPercent != null && slot.rightPercent != null -> "L${slot.leftPercent} R${slot.rightPercent}"
                slot.batteryPercent != null -> "${slot.name.substringBefore(' ')} ${slot.batteryPercent}%"
                else -> slot.name.substringBefore(' ')
            }
            is CompactSlot.Charging -> String.format(Locale.US, "%.0fW · %d%%", slot.watts, slot.percent)
            is CompactSlot.CurrentApp -> slot.label
            CompactSlot.Hidden -> ""
        }

        // Running ticker / marquee text (NO dots!)
        val tickerTv = TextView(context).apply {
            text = labelText
            textSize = if (isLockScreen) 12.5f else 11.5f
            setTextColor(Color.parseColor("#F8FAFC"))
            setTypeface(typeface, Typeface.BOLD)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.MARQUEE
            marqueeRepeatLimit = -1
            isSelected = true
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        row.addView(tickerTv)

        if (config.showMediaWaveform && (slot is CompactSlot.Media || slot is CompactSlot.Lyric)) {
            val wf = WaveformView(context).apply {
                setBarColor(accent)
                setPlaying(true)
                layoutParams = LinearLayout.LayoutParams(dp(15), dp(12)).apply { marginStart = dp(6) }
            }
            waveformCompact = wf
            row.addView(wf)
        }

        if (tabChanged) {
            tickerTv.translationX = dp(24).toFloat()
            tickerTv.alpha = 0.25f
            tickerTv.animate()
                .translationX(0f)
                .alpha(1f)
                .setDuration(240L)
                .start()
        }

        addView(row)
    }

    // -----------------------------------------------------------------------
    // EXPANDED PANEL (2 SECTIONS ONLY, ZERO BLUR, MARKLINE WIDTH, 3x2 GRID)
    // -----------------------------------------------------------------------
    private fun renderExpanded(
        state: SmartNowBarState,
        artwork: Bitmap?,
        config: NowBarConfig,
        showCountdownBar: Boolean,
        isLockScreen: Boolean
    ) {
        val now = System.currentTimeMillis()
        val tabs = engine.buildActiveTabs(state, config, now)
        val recents = if (isLockScreen && !config.showRecentsOnLockScreen) {
            emptyList()
        } else {
            engine.filteredRecentApps(state, config, now)
        }

        if (tabs.isEmpty() && recents.isEmpty()) {
            visibility = View.GONE
            return
        }
        visibility = View.VISIBLE

        val idx = engine.resolveSelectedTabIndex(tabs, state, now)
        val activeTab = tabs.getOrNull(idx)
        val bgSolid = withAlpha(parseColorSafe(config.bgColorHex, "#050608"), config.bgAlphaPercent.coerceIn(88, 100))
        val accent = parseColorSafe(config.accentColorHex, "#7FB7FF")
        val radius = config.cornerRadiusDp.coerceIn(14, 26)
        val borderCol = if (config.enableGlowBorder) withAlpha(accent, 48) else Color.parseColor("#2A3242")

        val outerCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }

        // Section 1: Active Tab Card (NO top tab chips, NO bottom dots, NO blur!)
        if (activeTab != null) {
            val section1 = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = solidBg(bgSolid, radius, borderCol, 1)
                elevation = dp(6).toFloat()
                layoutParams = LinearLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT,
                    LayoutParams.WRAP_CONTENT
                ).apply { if (recents.isNotEmpty()) bottomMargin = dp(8) }
            }

            val bar = View(context).apply {
                setBackgroundColor(accent)
                visibility = if (showCountdownBar) View.VISIBLE else View.GONE
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(2))
            }
            autoCloseBar = bar
            section1.addView(bar)

            section1.addView(buildTabContent(activeTab, artwork, config, accent))
            outerCol.addView(section1)
        }

        // Section 2: Recent Apps 3x2 Grid (icon + name + close X only, NO timestamps/RAM/status)
        if (recents.isNotEmpty()) {
            outerCol.addView(buildRecentAppsGridCard(recents, bgSolid, accent, borderCol, radius))
        }

        addView(outerCol)
    }

    private fun buildTabContent(
        tab: NowBarTab,
        artwork: Bitmap?,
        config: NowBarConfig,
        accent: Int
    ): View = when (tab) {
        is NowBarTab.Media -> buildMediaSection(tab.media, tab.lyric?.text, artwork, config, accent)
        is NowBarTab.Bluetooth -> buildBluetoothSection(tab.bt, accent)
        is NowBarTab.Charging -> buildChargingSection(tab.charging, accent)
        is NowBarTab.Torch -> buildTorchSection(accent)
        is NowBarTab.Peek -> buildPeekSection(tab.peek.packageName, tab.peek.title, tab.peek.text, tab.peek.contentIntent)
        is NowBarTab.SystemEv -> buildSystemEventSection(tab.event.kind, tab.event.label, tab.event.detail, accent)
        is NowBarTab.Activity -> buildActivitySection(tab.card, accent)
        is NowBarTab.CurrentApp -> buildCurrentAppSection(tab.app.packageName, tab.app.label, accent)
    }

    // Lyrics embedded directly ABOVE the media controls (zero blur, crisp solid surface)
    private fun buildMediaSection(
        media: MediaSnapshot,
        lyricText: String?,
        artwork: Bitmap?,
        config: NowBarConfig,
        accent: Int
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(10), dp(12), dp(10))

        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setOnClickListener {
                onInteraction?.invoke()
                SmartNowBarRuntime.mediaBridge?.openMediaApp()
                onAppOpened?.invoke(media.packageName)
            }
        }

        val artWrap = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(50), dp(50)).apply { marginEnd = dp(10) }
        }
        artWrap.addView(ImageView(context).apply {
            if (artwork != null && !artwork.isRecycled) setImageBitmap(artwork)
            else setImageDrawable(AppInfoCache.getIcon(context, media.packageName) ?: ThemeIcons.icon(ThemeIcons.Kind.MUSIC_NOTE, accent))
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = LayoutParams(dp(50), dp(50))
        })
        if (artwork != null) {
            AppInfoCache.getIcon(context, media.packageName)?.let { badge ->
                artWrap.addView(ImageView(context).apply {
                    setImageDrawable(badge)
                    background = solidBg(Color.parseColor("#E6050608"), 5)
                    setPadding(dp(1), dp(1), dp(1), dp(1))
                    layoutParams = LayoutParams(dp(16), dp(16)).apply { gravity = Gravity.BOTTOM or Gravity.END }
                })
            }
        }
        topRow.addView(artWrap)

        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        textCol.addView(TextView(context).apply {
            text = media.title
            textSize = 14.5f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MARQUEE
            isSelected = true
        })
        if (media.artist.isNotBlank()) {
            textCol.addView(TextView(context).apply {
                text = media.artist
                textSize = 11.5f
                setTextColor(Color.parseColor("#CBD5E1"))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
        }
        topRow.addView(textCol)

        if (config.showMediaWaveform) {
            val wf = WaveformView(context).apply {
                setBarColor(accent)
                setPlaying(media.isPlaying)
                layoutParams = LinearLayout.LayoutParams(dp(20), dp(16)).apply { marginStart = dp(8) }
            }
            waveformExpanded = wf
            topRow.addView(wf)
        }
        addView(topRow)

        // Embedded lyrics line ABOVE SeekBar and media controls
        if (!lyricText.isNullOrBlank()) {
            addView(TextView(context).apply {
                text = lyricText
                textSize = 11.5f
                setTextColor(accent)
                setTypeface(typeface, Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.MARQUEE
                isSelected = true
                setPadding(0, dp(7), 0, 0)
            })
        }

        // SeekBar + timestamps
        val posMs = media.estimatedPositionMs()
        val seekRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
            }
        }
        val elapsedTv = TextView(context).apply {
            text = formatTime(posMs)
            textSize = 10f
            setTextColor(Color.parseColor("#CBD5E1"))
            minWidth = dp(32)
        }
        mediaElapsedTv = elapsedTv
        seekRow.addView(elapsedTv)

        val sb = SeekBar(context).apply {
            max = 1000
            progress = if (media.durationMs > 0L) {
                ((posMs.toFloat() / media.durationMs.toFloat()) * 1000f).toInt().coerceIn(0, 1000)
            } else 0
            isEnabled = media.durationMs > 0L && media.canSeek
            progressTintList = ColorStateList.valueOf(accent)
            thumbTintList = ColorStateList.valueOf(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(seekBar: SeekBar?) {
                    isScrubbingSeekBar = true
                    onInteraction?.invoke()
                }
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser && media.durationMs > 0L) {
                        elapsedTv.text = formatTime((media.durationMs * progress) / 1000L)
                    }
                }
                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    isScrubbingSeekBar = false
                    onInteraction?.invoke()
                    val p = seekBar?.progress ?: return
                    if (media.durationMs > 0L) {
                        SmartNowBarRuntime.mediaBridge?.seekTo((media.durationMs * p) / 1000L)
                    }
                }
            })
        }
        mediaSeekBar = sb
        seekRow.addView(sb)

        val durTv = TextView(context).apply {
            text = if (media.durationMs > 0L) formatTime(media.durationMs) else "--:--"
            textSize = 10f
            setTextColor(Color.parseColor("#CBD5E1"))
            gravity = Gravity.END
            minWidth = dp(32)
        }
        mediaDurationTv = durTv
        seekRow.addView(durTv)
        addView(seekRow)

        // Fixed-size YouTube Music transport controls (46dp Prev | 54dp white Play/Pause | 46dp Next)
        val controls = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(58)).apply {
                topMargin = dp(2)
            }
        }
        controls.addView(mediaBtn(ThemeIcons.Kind.PREV, "Previous", null, Color.parseColor("#38FFFFFF"), Color.WHITE, 46, 28, media.canSkipPrevious, 12) {
            onInteraction?.invoke()
            SmartNowBarRuntime.mediaBridge?.skipPrevious()
        })
        controls.addView(mediaBtn(
            if (media.isPlaying) ThemeIcons.Kind.PAUSE else ThemeIcons.Kind.PLAY,
            if (media.isPlaying) "Pause" else "Play",
            Color.WHITE,
            Color.parseColor("#33000000"),
            Color.parseColor("#080A0F"),
            54,
            28,
            true,
            4
        ) {
            onInteraction?.invoke()
            SmartNowBarRuntime.mediaBridge?.togglePlayPause()
        })
        controls.addView(mediaBtn(ThemeIcons.Kind.NEXT, "Next", null, Color.parseColor("#38FFFFFF"), Color.WHITE, 46, 28, media.canSkipNext, 12) {
            onInteraction?.invoke()
            SmartNowBarRuntime.mediaBridge?.skipNext()
        })
        addView(controls)
    }

    private fun mediaBtn(
        kind: ThemeIcons.Kind,
        desc: String,
        bg: Int?,
        rippleColor: Int,
        tint: Int,
        boxDp: Int,
        iconDp: Int,
        enabled: Boolean,
        marginSideDp: Int,
        onClick: () -> Unit
    ): ImageView = ImageView(context).apply {
        contentDescription = desc
        scaleType = ImageView.ScaleType.FIT_CENTER
        setImageDrawable(ThemeIcons.icon(kind, tint))
        val pad = dp(((boxDp - iconDp) / 2).coerceAtLeast(0))
        setPadding(pad, pad, pad, pad)
        val contentDrawable = bg?.let { solidBg(it, boxDp) }
        val maskDrawable = solidBg(Color.WHITE, boxDp)
        background = RippleDrawable(ColorStateList.valueOf(rippleColor), contentDrawable, maskDrawable)
        isClickable = enabled
        isFocusable = enabled
        isEnabled = enabled
        alpha = if (enabled) 1f else 0.38f
        layoutParams = LinearLayout.LayoutParams(dp(boxDp), dp(boxDp)).apply {
            marginStart = dp(marginSideDp)
            marginEnd = dp(marginSideDp)
        }
        setOnClickListener { if (enabled) onClick() }
    }

    // Bluetooth section with per-MAC custom TWS artwork & clean L/R/Case readouts
    private fun buildBluetoothSection(bt: BluetoothSnapshot, accent: Int): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(10), dp(12), dp(10))

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            }
        }
        val customArt = SmartNowBarRuntime.getBluetoothArtwork(context, bt.address)
        header.addView(FrameLayout(context).apply {
            background = solidBg(Color.parseColor("#181D29"), 12, withAlpha(accent, 45))
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(dp(56), dp(56)).apply { marginEnd = dp(10) }
            addView(ImageView(context).apply {
                if (customArt != null) {
                    setImageBitmap(customArt)
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
                } else {
                    setImageDrawable(ThemeIcons.icon(ThemeIcons.Kind.EARBUDS, accent))
                    layoutParams = LayoutParams(dp(30), dp(30)).apply { gravity = Gravity.CENTER }
                }
            })
        })
        val infoCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        infoCol.addView(TextView(context).apply {
            text = bt.deviceName
            textSize = 14.5f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        infoCol.addView(TextView(context).apply {
            text = if (customArt != null) "CUSTOM TWS ART" else "BLUETOOTH CONNECTED"
            textSize = 9.5f
            letterSpacing = 0.06f
            setTextColor(accent)
            setTypeface(typeface, Typeface.BOLD)
        })
        header.addView(infoCol)
        addView(header)

        val barsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        val hasTws = bt.leftPercent != null || bt.rightPercent != null || bt.casePercent != null
        if (hasTws) {
            if (bt.leftPercent != null) barsRow.addView(batteryChip("L", bt.leftPercent, accent, 4))
            if (bt.rightPercent != null) barsRow.addView(batteryChip("R", bt.rightPercent, accent, 4))
            if (bt.casePercent != null) barsRow.addView(batteryChip("CASE", bt.casePercent, accent, 0))
        } else if (bt.batteryPercent != null) {
            barsRow.addView(batteryChip("BATTERY", bt.batteryPercent, accent, 0))
        } else {
            barsRow.addView(TextView(context).apply {
                text = "Connected — tap BT Artwork in app to set image"
                textSize = 11.5f
                setTextColor(Color.parseColor("#CBD5E1"))
            })
        }
        addView(barsRow)
    }

    private fun batteryChip(label: String, percent: Int, accent: Int, marginEndDp: Int): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = solidBg(Color.parseColor("#141923"), 10, Color.parseColor("#2A3346"))
        setPadding(dp(8), dp(6), dp(8), dp(6))
        layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
            if (marginEndDp > 0) marginEnd = dp(marginEndDp)
        }
        addView(TextView(context).apply {
            text = label
            textSize = 9f
            setTextColor(Color.parseColor("#94A3B8"))
            setTypeface(typeface, Typeface.BOLD)
        })
        addView(TextView(context).apply {
            text = "$percent%"
            textSize = 14f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
        })
        addView(ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = percent.coerceIn(0, 100)
            progressTintList = ColorStateList.valueOf(accent)
            progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor("#2A3346"))
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(4)).apply { topMargin = dp(3) }
        })
    }

    private fun buildChargingSection(ch: ChargingSnapshot, accent: Int): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(10), dp(12), dp(10))
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(ImageView(context).apply {
            setImageDrawable(ThemeIcons.icon(ThemeIcons.Kind.LIGHTNING, accent))
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(10) }
        })
        row.addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply {
                text = String.format(Locale.US, "%d%% · %.1f W", ch.percent, ch.watts)
                textSize = 16f
                setTextColor(Color.WHITE)
                setTypeface(typeface, Typeface.BOLD)
            })
            addView(TextView(context).apply {
                text = String.format(Locale.US, "%.0f mA · %.2f V · %.0f°C", ch.currentMa, ch.voltageV, ch.tempC)
                textSize = 11f
                setTextColor(Color.parseColor("#94A3B8"))
            })
        })
        addView(row)
    }

    private fun buildTorchSection(accent: Int): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), dp(12), dp(12), dp(12))
        addView(ImageView(context).apply {
            setImageDrawable(ThemeIcons.icon(ThemeIcons.Kind.TORCH, accent))
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(10) }
        })
        addView(TextView(context).apply {
            text = "Flashlight ON · Tap to turn off"
            textSize = 13.5f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
        })
        setOnClickListener {
            onInteraction?.invoke()
            SmartNowBarRuntime.torchToggle?.invoke()
        }
    }

    private fun buildPeekSection(pkg: String, title: String, body: String, intent: android.app.PendingIntent?): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            AppInfoCache.getIcon(context, pkg)?.let { d ->
                addView(ImageView(context).apply {
                    setImageDrawable(d)
                    layoutParams = LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(10) }
                })
            }
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
                addView(TextView(context).apply {
                    text = title
                    textSize = 13.5f
                    setTextColor(Color.WHITE)
                    setTypeface(typeface, Typeface.BOLD)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                if (body.isNotBlank()) {
                    addView(TextView(context).apply {
                        text = body
                        textSize = 11.5f
                        setTextColor(Color.parseColor("#CBD5E1"))
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                    })
                }
            })
            setOnClickListener {
                onInteraction?.invoke()
                SmartNowBarRuntime.openPendingIntentOrApp(context, intent, pkg)
                onAppOpened?.invoke(pkg)
            }
        }

    private fun buildSystemEventSection(kind: SystemEventKind, label: String, detail: String, accent: Int): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            val iconKind = when (kind) {
                SystemEventKind.CHARGING, SystemEventKind.LOW_BATTERY -> ThemeIcons.Kind.LIGHTNING
                SystemEventKind.BLUETOOTH -> ThemeIcons.Kind.EARBUDS
                SystemEventKind.TORCH -> ThemeIcons.Kind.TORCH
                SystemEventKind.RINGER, SystemEventKind.DND -> ThemeIcons.Kind.BELL
            }
            addView(ImageView(context).apply {
                setImageDrawable(ThemeIcons.icon(iconKind, accent))
                layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(10) }
            })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(context).apply {
                    text = label
                    textSize = 14f
                    setTextColor(Color.WHITE)
                    setTypeface(typeface, Typeface.BOLD)
                })
                if (detail.isNotBlank()) {
                    addView(TextView(context).apply {
                        text = detail
                        textSize = 11.5f
                        setTextColor(Color.parseColor("#94A3B8"))
                    })
                }
            })
        }

    private fun buildActivitySection(card: ActivityCard, accent: Int): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(10), dp(12), dp(10))
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        AppInfoCache.getIcon(context, card.packageName)?.let { d ->
            row.addView(ImageView(context).apply {
                setImageDrawable(d)
                layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply { marginEnd = dp(10) }
            })
        }
        row.addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(context).apply {
                text = card.title
                textSize = 13.5f
                setTextColor(Color.WHITE)
                setTypeface(typeface, Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            if (card.subtitle.isNotBlank()) {
                addView(TextView(context).apply {
                    text = card.subtitle
                    textSize = 11f
                    setTextColor(Color.parseColor("#94A3B8"))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
            }
        })
        addView(row)
        if (card.indeterminate || (card.progressMax != null && card.progressMax > 0)) {
            addView(ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
                isIndeterminate = card.indeterminate
                max = card.progressMax ?: 100
                progress = card.progress ?: 0
                progressTintList = ColorStateList.valueOf(accent)
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(5)).apply { topMargin = dp(8) }
            })
        }
        setOnClickListener {
            onInteraction?.invoke()
            SmartNowBarRuntime.openPendingIntentOrApp(context, card.contentIntent, card.packageName)
            onAppOpened?.invoke(card.packageName)
        }
    }

    // "Currently open" placed ABOVE the app icon (matches user's layout request)
    private fun buildCurrentAppSection(pkg: String, label: String, accent: Int): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(12), dp(10), dp(12), dp(12))
        addView(TextView(context).apply {
            text = "Currently open"
            textSize = 10f
            letterSpacing = 0.05f
            setTextColor(accent)
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6)
            }
        })
        AppInfoCache.getIcon(context, pkg)?.let { d ->
            addView(ImageView(context).apply {
                setImageDrawable(d)
                layoutParams = LinearLayout.LayoutParams(dp(42), dp(42)).apply { bottomMargin = dp(6) }
            })
        }
        addView(TextView(context).apply {
            text = label
            textSize = 13.5f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
    }

    // Section 2: 3-column grid (3 per row, 2 rows = 6 apps), icon + name + close X ONLY
    private fun buildRecentAppsGridCard(
        recents: List<RecentAppEntry>,
        bgSolid: Int,
        accent: Int,
        borderCol: Int,
        radius: Int
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = solidBg(bgSolid, radius, borderCol, 1)
        elevation = dp(6).toFloat()
        setPadding(dp(10), dp(10), dp(10), dp(10))
        layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)

        addView(TextView(context).apply {
            text = "RECENT APPS"
            textSize = 9.5f
            letterSpacing = 0.09f
            setTextColor(accent)
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            }
        })

        val capped = recents.take(6)
        val rows = capped.chunked(3)
        rows.forEachIndexed { rIdx, rowItems ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    if (rIdx > 0) topMargin = dp(8)
                }
            }
            for (c in 0 until 3) {
                val entry = rowItems.getOrNull(c)
                if (entry != null) {
                    row.addView(buildRecentGridTile(entry, accent, if (c < 2) 6 else 0))
                } else {
                    row.addView(View(context).apply {
                        layoutParams = LinearLayout.LayoutParams(0, dp(1), 1f).apply {
                            if (c < 2) marginEnd = dp(6)
                        }
                    })
                }
            }
            addView(row)
        }
    }

    private fun buildRecentGridTile(entry: RecentAppEntry, accent: Int, marginEndDp: Int): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = solidBg(
                color = if (entry.isCurrent) Color.parseColor("#1B2333") else Color.parseColor("#121620"),
                radiusDp = 12,
                strokeColor = if (entry.isCurrent) accent else Color.parseColor("#252D3D"),
                strokeDp = 1
            )
            setPadding(dp(4), dp(6), dp(4), dp(6))
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                if (marginEndDp > 0) marginEnd = dp(marginEndDp)
            }

            val iconWrap = FrameLayout(context).apply {
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(40))
            }
            iconWrap.addView(ImageView(context).apply {
                AppInfoCache.getIcon(context, entry.packageName)?.let { setImageDrawable(it) }
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LayoutParams(dp(34), dp(34)).apply { gravity = Gravity.CENTER }
            })
            iconWrap.addView(TextView(context).apply {
                text = "×"
                textSize = 10.5f
                setTextColor(Color.WHITE)
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                includeFontPadding = false
                background = solidBg(Color.parseColor("#E6EF4444"), 9)
                layoutParams = LayoutParams(dp(16), dp(16)).apply { gravity = Gravity.TOP or Gravity.END }
                setOnClickListener {
                    onInteraction?.invoke()
                    val pkg = entry.packageName
                    val appLabel = entry.label
                    SmartNowBarRuntime.removeRecentApp(pkg)
                    CoroutineScope(Dispatchers.Main.immediate).launch {
                        RootRecentAppsReader.forceStopApp(pkg, context.packageName)
                        SmartNowBarRuntime.logEvent("Closed $appLabel")
                    }
                }
            })
            addView(iconWrap)

            // Icon + name ONLY (no "Now", "1 new", "Playing", timestamps, or MB)
            addView(TextView(context).apply {
                text = entry.label
                textSize = 10f
                setTextColor(Color.parseColor("#F1F5FA"))
                setTypeface(typeface, Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                setPadding(0, dp(3), 0, 0)
            })

            setOnClickListener {
                onInteraction?.invoke()
                if (AppInfoCache.launchApp(context, entry.packageName)) {
                    SmartNowBarRuntime.logEvent("Opened ${entry.label}")
                    onAppOpened?.invoke(entry.packageName)
                }
            }
        }

    private fun formatTime(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        return String.format(Locale.US, "%d:%02d", totalSec / 60L, totalSec % 60L)
    }
}

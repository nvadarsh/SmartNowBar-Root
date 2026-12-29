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
    private var lastExpandedTabId: String? = null
    private var pendingSlideDirection: Int = 1
    private var isScrubbingSeekBar = false

    private var mediaSeekBar: SeekBar? = null
    private var mediaElapsedTv: TextView? = null
    private var mediaDurationTv: TextView? = null
    private var mediaLyricContainer: LinearLayout? = null
    private var mediaLyricCurrentTv: TextView? = null
    private var mediaLyricNextTv: TextView? = null
    private var lastDisplayedLyric: String? = null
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
        val trackedId = if (mode == Mode.EXPANDED_LOCK_SCREEN) lastExpandedTabId else lastCompactTabId
        return curId != null && curId == trackedId
    }

    fun startAutoCloseBar(durationMs: Long) {}
    fun stopAutoCloseBar() {}

    fun updateLiveTicks() {
        val liveState = SmartNowBarRuntime.engine.state.value
        val media = liveState.media ?: lastState?.media ?: return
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

        val currentLine = liveState.lyric?.text?.trim().orEmpty()
        val nextLine = liveState.lyric?.nextText?.trim().orEmpty()
        val container = mediaLyricContainer
        val curTv = mediaLyricCurrentTv
        val nxtTv = mediaLyricNextTv
        if (container != null && curTv != null && nxtTv != null) {
            if (currentLine.isNotEmpty()) {
                container.visibility = View.VISIBLE
                if (currentLine != lastDisplayedLyric) {
                    lastDisplayedLyric = currentLine
                    curTv.text = currentLine
                    curTv.isSelected = true
                    curTv.animate().cancel()
                    curTv.alpha = 0.25f
                    curTv.translationY = dp(6).toFloat()
                    curTv.animate().alpha(1f).translationY(0f).setDuration(200L).start()
                }
                if (nextLine.isNotEmpty() && nextLine != currentLine) {
                    nxtTv.text = nextLine
                    nxtTv.visibility = View.VISIBLE
                } else {
                    nxtTv.visibility = View.GONE
                }
            } else {
                lastDisplayedLyric = null
                container.visibility = View.GONE
            }
        }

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
        mediaLyricContainer = null
        mediaLyricCurrentTv = null
        mediaLyricNextTv = null
        lastDisplayedLyric = null
        waveformCompact = null
        waveformExpanded = null

        removeAllViews()
        applyCleanOutline(config.cornerRadiusDp.coerceIn(12, 26))

        when (mode) {
            Mode.COMPACT_STATUS_BAR -> renderCompact(state, config, isLockScreen)
            Mode.EXPANDED_LOCK_SCREEN -> renderExpanded(state, artwork, config, isLockScreen)
        }
    }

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

        val desiredWidthPx = if (isLockScreen) {
            dp((config.compactFixedWidthDp + 44).coerceIn(160, 260))
        } else {
            dp(config.compactFixedWidthDp.coerceIn(104, 220))
        }
        val fixedWidthPx = desiredWidthPx.coerceAtMost(state.availableWidthPx.coerceAtLeast(dp(96)))

        background = solidBg(
            color = bgSolid,
            radiusDp = radius,
            strokeColor = if (config.enableGlowBorder) withAlpha(accent, 44) else Color.parseColor("#262D3B"),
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
            tickerTv.animate().translationX(0f).alpha(1f).setDuration(240L).start()
        }

        addView(row)
    }

    private fun isPointInsideSeekBar(root: View, rawX: Float, rawY: Float): Boolean {
        if (root is SeekBar && root.visibility == View.VISIBLE) {
            val loc = IntArray(2)
            root.getLocationOnScreen(loc)
            val pad = dp(12)
            return rawX >= loc[0] - pad && rawX <= loc[0] + root.width + pad &&
                rawY >= loc[1] - pad && rawY <= loc[1] + root.height + pad
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                if (isPointInsideSeekBar(root.getChildAt(i), rawX, rawY)) return true
            }
        }
        return false
    }

    private inner class SwipeInterceptLayout(
        context: Context,
        private val canSwipe: Boolean
    ) : LinearLayout(context) {
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var intercepting = false
        private var hitSeekBar = false
        private var swipeFired = false

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            if (!canSwipe) return false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    hitSeekBar = isPointInsideSeekBar(this, ev.rawX, ev.rawY)
                    intercepting = false
                    swipeFired = false
                    return false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (hitSeekBar) return false
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    if (!intercepting && abs(dx) > touchSlop && abs(dx) > abs(dy) * 1.15f) {
                        intercepting = true
                        parent?.requestDisallowInterceptTouchEvent(true)
                        return true
                    }
                    return intercepting
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    intercepting = false
                    hitSeekBar = false
                    return false
                }
                else -> return false
            }
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            if (!canSwipe) return super.onTouchEvent(ev)
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    hitSeekBar = isPointInsideSeekBar(this, ev.rawX, ev.rawY)
                    swipeFired = false
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (hitSeekBar || swipeFired) return true
                    val dx = ev.rawX - downX
                    getChildAt(0)?.translationX = (dx * 0.25f).coerceIn(-dp(40).toFloat(), dp(40).toFloat())
                    val dragTrigger = maxOf(dp(42).toFloat(), touchSlop * 2.4f)
                    if (abs(dx) >= dragTrigger) {
                        swipeFired = true
                        val dir = if (dx < 0) 1 else -1
                        pendingSlideDirection = dir
                        onInteraction?.invoke()
                        onCompactSwipe?.invoke(dir)
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    val dx = ev.rawX - downX
                    val releaseTrigger = maxOf(dp(26).toFloat(), touchSlop * 1.4f)
                    if (!hitSeekBar && !swipeFired && abs(dx) >= releaseTrigger) {
                        swipeFired = true
                        val dir = if (dx < 0) 1 else -1
                        pendingSlideDirection = dir
                        onInteraction?.invoke()
                        onCompactSwipe?.invoke(dir)
                    } else {
                        getChildAt(0)?.animate()?.translationX(0f)?.setDuration(140L)?.start()
                        if (!swipeFired) performClick()
                    }
                    intercepting = false
                    hitSeekBar = false
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    getChildAt(0)?.animate()?.translationX(0f)?.setDuration(140L)?.start()
                    intercepting = false
                    hitSeekBar = false
                    swipeFired = false
                    return true
                }
                else -> return super.onTouchEvent(ev)
            }
        }
    }

    private fun renderExpanded(
        state: SmartNowBarState,
        artwork: Bitmap?,
        config: NowBarConfig,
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
            lastExpandedTabId = null
            visibility = View.GONE
            return
        }
        visibility = View.VISIBLE

        val idx = engine.resolveSelectedTabIndex(tabs, state, now)
        val activeTab = tabs.getOrNull(idx)
        val prevTabId = lastExpandedTabId
        lastExpandedTabId = activeTab?.tabId
        val tabChanged = prevTabId != null && activeTab != null && prevTabId != activeTab.tabId

        val bgSolid = withAlpha(parseColorSafe(config.bgColorHex, "#050608"), config.bgAlphaPercent.coerceIn(90, 100))
        val accent = parseColorSafe(config.accentColorHex, "#7FB7FF")
        val radius = config.cornerRadiusDp.coerceIn(14, 26)
        val borderCol = if (config.enableGlowBorder) withAlpha(accent, 46) else Color.parseColor("#2A3242")

        val outerCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }

        // Section 1: Clean swipeable card (mini header removed)
        if (activeTab != null) {
            val section1 = SwipeInterceptLayout(context, canSwipe = tabs.size > 1).apply {
                orientation = LinearLayout.VERTICAL
                background = solidBg(bgSolid, radius, borderCol, 1)
                elevation = dp(8).toFloat()
                clipChildren = true
                clipToPadding = true
                layoutParams = LinearLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT,
                    LayoutParams.WRAP_CONTENT
                ).apply { if (recents.isNotEmpty()) bottomMargin = dp(10) }
            }

            val tabBody = buildTabContent(activeTab, artwork, config, accent)
            section1.addView(tabBody)
            if (tabChanged) {
                tabBody.translationX = (if (pendingSlideDirection >= 0) dp(34) else -dp(34)).toFloat()
                tabBody.alpha = 0.35f
                tabBody.animate()
                    .translationX(0f)
                    .alpha(1f)
                    .setDuration(210L)
                    .start()
            }
            outerCol.addView(section1)
        }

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
        is NowBarTab.Media -> buildMediaSection(tab.media, tab.lyric?.text, tab.lyric?.nextText, artwork, config, accent)
        is NowBarTab.Bluetooth -> buildBluetoothSection(tab.bt, accent)
        is NowBarTab.Charging -> buildChargingSection(tab.charging, accent)
        is NowBarTab.Torch -> buildTorchSection(accent)
        is NowBarTab.Peek -> buildPeekSection(tab.peek.packageName, tab.peek.title, tab.peek.text, tab.peek.contentIntent)
        is NowBarTab.SystemEv -> buildSystemEventSection(tab.event.kind, tab.event.label, tab.event.detail, accent)
        is NowBarTab.Activity -> buildActivitySection(tab.card, accent)
        is NowBarTab.CurrentApp -> buildCurrentAppSection(tab.app.packageName, tab.app.label, accent)
    }

    private fun buildMediaSection(
        media: MediaSnapshot,
        lyricText: String?,
        lyricNextText: String?,
        artwork: Bitmap?,
        config: NowBarConfig,
        accent: Int
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(10), dp(14), dp(12))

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
            layoutParams = LinearLayout.LayoutParams(dp(54), dp(54)).apply { marginEnd = dp(12) }
        }
        artWrap.addView(ImageView(context).apply {
            if (artwork != null && !artwork.isRecycled) setImageBitmap(artwork)
            else setImageDrawable(AppInfoCache.getIcon(context, media.packageName) ?: ThemeIcons.icon(ThemeIcons.Kind.MUSIC_NOTE, accent))
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = LayoutParams(dp(54), dp(54))
        })
        if (artwork != null) {
            AppInfoCache.getIcon(context, media.packageName)?.let { badge ->
                artWrap.addView(ImageView(context).apply {
                    setImageDrawable(badge)
                    background = solidBg(Color.parseColor("#E6050608"), 5)
                    setPadding(dp(1), dp(1), dp(1), dp(1))
                    layoutParams = LayoutParams(dp(17), dp(17)).apply { gravity = Gravity.BOTTOM or Gravity.END }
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
            textSize = 15.5f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MARQUEE
            isSelected = true
        })
        if (media.artist.isNotBlank()) {
            textCol.addView(TextView(context).apply {
                text = media.artist
                textSize = 12f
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
                layoutParams = LinearLayout.LayoutParams(dp(22), dp(18)).apply { marginStart = dp(8) }
            }
            waveformExpanded = wf
            topRow.addView(wf)
        }
        addView(topRow)

        // Clean floating 2-line lyrics directly inside the first card (no inner pill, no label, no placeholder)
        val curClean = lyricText?.trim().orEmpty()
        val nxtClean = lyricNextText?.trim().orEmpty()
        val lyricCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (curClean.isNotEmpty()) View.VISIBLE else View.GONE
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10)
                bottomMargin = dp(2)
            }
        }
        val curTv = TextView(context).apply {
            text = curClean
            textSize = 14f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            includeFontPadding = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MARQUEE
            marqueeRepeatLimit = -1
            isSelected = true
        }
        val nxtTv = TextView(context).apply {
            text = nxtClean
            textSize = 12f
            setTextColor(Color.parseColor("#94A3B8"))
            includeFontPadding = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            visibility = if (nxtClean.isNotEmpty() && nxtClean != curClean) View.VISIBLE else View.GONE
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(2)
            }
        }
        lastDisplayedLyric = curClean.ifEmpty { null }
        mediaLyricContainer = lyricCol
        mediaLyricCurrentTv = curTv
        mediaLyricNextTv = nxtTv
        lyricCol.addView(curTv)
        lyricCol.addView(nxtTv)
        addView(lyricCol)

        val posMs = media.estimatedPositionMs()
        val seekRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(7)
            }
        }
        val elapsedTv = TextView(context).apply {
            text = formatTime(posMs)
            textSize = 10.5f
            setTextColor(Color.parseColor("#CBD5E1"))
            minWidth = dp(34)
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
            textSize = 10.5f
            setTextColor(Color.parseColor("#CBD5E1"))
            gravity = Gravity.END
            minWidth = dp(34)
        }
        mediaDurationTv = durTv
        seekRow.addView(durTv)
        addView(seekRow)

        val controls = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(60)).apply { topMargin = dp(2) }
        }
        controls.addView(mediaBtn(ThemeIcons.Kind.PREV, "Previous", null, Color.parseColor("#38FFFFFF"), Color.WHITE, 46, 28, media.canSkipPrevious, 14) {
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
            6
        ) {
            onInteraction?.invoke()
            SmartNowBarRuntime.mediaBridge?.togglePlayPause()
        })
        controls.addView(mediaBtn(ThemeIcons.Kind.NEXT, "Next", null, Color.parseColor("#38FFFFFF"), Color.WHITE, 46, 28, media.canSkipNext, 14) {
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

    private fun buildBluetoothSection(bt: BluetoothSnapshot, accent: Int): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(8), dp(14), dp(14))

        val customArt = SmartNowBarRuntime.getBluetoothArtwork(context, bt.address)
        val heroRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            }
        }

        val artFrame = FrameLayout(context).apply {
            background = solidBg(Color.parseColor("#0F141F"), 16, withAlpha(accent, 42))
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(dp(74), dp(74)).apply { marginEnd = dp(14) }
        }
        if (customArt != null) {
            artFrame.addView(ImageView(context).apply {
                setImageBitmap(customArt)
                scaleType = ImageView.ScaleType.CENTER_CROP
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            })
        } else {
            artFrame.addView(TwsIllustrationView(context).apply {
                setLedColor(Color.parseColor("#22C55E"))
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            })
        }
        heroRow.addView(artFrame)

        val infoCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        infoCol.addView(TextView(context).apply {
            text = bt.deviceName
            textSize = 16.5f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        infoCol.addView(TextView(context).apply {
            text = if (customArt != null) "● CONNECTED · CUSTOM ART" else "● CONNECTED · AUDIO READY"
            textSize = 10f
            letterSpacing = 0.06f
            setTextColor(Color.parseColor("#34D399"))
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(3), 0, 0)
        })
        if (bt.batteryPercent != null && bt.leftPercent == null && bt.rightPercent == null) {
            infoCol.addView(TextView(context).apply {
                text = "Battery ${bt.batteryPercent}%"
                textSize = 12.5f
                setTextColor(accent)
                setTypeface(typeface, Typeface.BOLD)
                setPadding(0, dp(4), 0, 0)
            })
        }
        heroRow.addView(infoCol)
        addView(heroRow)

        val barsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        val hasTws = bt.leftPercent != null || bt.rightPercent != null || bt.casePercent != null
        if (hasTws) {
            if (bt.leftPercent != null) barsRow.addView(batteryChip("L", bt.leftPercent, accent, 6))
            if (bt.rightPercent != null) barsRow.addView(batteryChip("R", bt.rightPercent, accent, 6))
            if (bt.casePercent != null) barsRow.addView(batteryChip("CASE", bt.casePercent, accent, 0))
        } else if (bt.batteryPercent != null) {
            barsRow.addView(batteryChip("HEADSET BATTERY", bt.batteryPercent, accent, 0))
        }
        addView(barsRow)
    }

    private fun batteryChip(label: String, percent: Int, accent: Int, marginEndDp: Int): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = solidBg(Color.parseColor("#111622"), 12, Color.parseColor("#263042"))
        setPadding(dp(10), dp(7), dp(10), dp(8))
        layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
            if (marginEndDp > 0) marginEnd = dp(marginEndDp)
        }
        val top = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(TextView(context).apply {
            text = label
            textSize = 9.5f
            setTextColor(Color.parseColor("#94A3B8"))
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        })
        top.addView(TextView(context).apply {
            text = "$percent%"
            textSize = 13f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
        })
        addView(top)
        addView(ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = percent.coerceIn(0, 100)
            progressTintList = ColorStateList.valueOf(if (percent <= 20) Color.parseColor("#EF4444") else accent)
            progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor("#252F42"))
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(5)).apply { topMargin = dp(5) }
        })
    }

    private fun buildChargingSection(ch: ChargingSnapshot, accent: Int): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(10), dp(14), dp(12))
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(ImageView(context).apply {
            setImageDrawable(ThemeIcons.icon(ThemeIcons.Kind.LIGHTNING, accent))
            layoutParams = LinearLayout.LayoutParams(dp(30), dp(30)).apply { marginEnd = dp(12) }
        })
        row.addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply {
                text = String.format(Locale.US, "%d%% · %.1f W", ch.percent, ch.watts)
                textSize = 16.5f
                setTextColor(Color.WHITE)
                setTypeface(typeface, Typeface.BOLD)
            })
            addView(TextView(context).apply {
                text = String.format(Locale.US, "%.0f mA · %.2f V · %.0f°C", ch.currentMa, ch.voltageV, ch.tempC)
                textSize = 11.5f
                setTextColor(Color.parseColor("#94A3B8"))
            })
        })
        addView(row)
    }

    private fun buildTorchSection(accent: Int): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(12))
        addView(ImageView(context).apply {
            setImageDrawable(ThemeIcons.icon(ThemeIcons.Kind.TORCH, accent))
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(12) }
        })
        addView(TextView(context).apply {
            text = "Flashlight ON · Tap to turn off"
            textSize = 14f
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
            setPadding(dp(14), dp(10), dp(14), dp(12))
            AppInfoCache.getIcon(context, pkg)?.let { d ->
                addView(ImageView(context).apply {
                    setImageDrawable(d)
                    layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(12) }
                })
            }
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
                addView(TextView(context).apply {
                    text = title
                    textSize = 14f
                    setTextColor(Color.WHITE)
                    setTypeface(typeface, Typeface.BOLD)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                if (body.isNotBlank()) {
                    addView(TextView(context).apply {
                        text = body
                        textSize = 12f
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
            setPadding(dp(14), dp(12), dp(14), dp(12))
            val iconKind = when (kind) {
                SystemEventKind.CHARGING, SystemEventKind.LOW_BATTERY -> ThemeIcons.Kind.LIGHTNING
                SystemEventKind.BLUETOOTH -> ThemeIcons.Kind.EARBUDS
                SystemEventKind.TORCH -> ThemeIcons.Kind.TORCH
                SystemEventKind.RINGER, SystemEventKind.DND -> ThemeIcons.Kind.BELL
            }
            addView(ImageView(context).apply {
                setImageDrawable(ThemeIcons.icon(iconKind, accent))
                layoutParams = LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginEnd = dp(12) }
            })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(context).apply {
                    text = label
                    textSize = 14.5f
                    setTextColor(Color.WHITE)
                    setTypeface(typeface, Typeface.BOLD)
                })
                if (detail.isNotBlank()) {
                    addView(TextView(context).apply {
                        text = detail
                        textSize = 12f
                        setTextColor(Color.parseColor("#94A3B8"))
                    })
                }
            })
        }

    private fun buildActivitySection(card: ActivityCard, accent: Int): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(10), dp(14), dp(12))
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        AppInfoCache.getIcon(context, card.packageName)?.let { d ->
            row.addView(ImageView(context).apply {
                setImageDrawable(d)
                layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(12) }
            })
        }
        row.addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(context).apply {
                text = card.title
                textSize = 14f
                setTextColor(Color.WHITE)
                setTypeface(typeface, Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            if (card.subtitle.isNotBlank()) {
                addView(TextView(context).apply {
                    text = card.subtitle
                    textSize = 11.5f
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

    private fun buildCurrentAppSection(pkg: String, label: String, accent: Int): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(14), dp(10), dp(14), dp(14))
        addView(TextView(context).apply {
            text = "Currently open"
            textSize = 10.5f
            letterSpacing = 0.05f
            setTextColor(accent)
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            }
        })
        AppInfoCache.getIcon(context, pkg)?.let { d ->
            addView(ImageView(context).apply {
                setImageDrawable(d)
                layoutParams = LinearLayout.LayoutParams(dp(46), dp(46)).apply { bottomMargin = dp(7) }
            })
        }
        addView(TextView(context).apply {
            text = label
            textSize = 14.5f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
    }

    private fun buildRecentAppsGridCard(
        recents: List<RecentAppEntry>,
        bgSolid: Int,
        accent: Int,
        borderCol: Int,
        radius: Int
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = solidBg(bgSolid, radius, borderCol, 1)
        elevation = dp(8).toFloat()
        setPadding(dp(12), dp(10), dp(12), dp(12))
        layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)

        val hdr = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            }
        }
        hdr.addView(TextView(context).apply {
            text = "RECENT APPS"
            textSize = 9.5f
            letterSpacing = 0.09f
            setTextColor(accent)
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        })
        hdr.addView(TextView(context).apply {
            text = "${recents.size.coerceAtMost(6)} active"
            textSize = 9.5f
            setTextColor(Color.parseColor("#94A3B8"))
            setTypeface(typeface, Typeface.BOLD)
        })
        addView(hdr)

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
                    row.addView(buildRecentGridTile(entry, accent, if (c < 2) 8 else 0))
                } else {
                    row.addView(View(context).apply {
                        layoutParams = LinearLayout.LayoutParams(0, dp(1), 1f).apply {
                            if (c < 2) marginEnd = dp(8)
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
                color = if (entry.isCurrent) Color.parseColor("#182132") else Color.parseColor("#10141E"),
                radiusDp = 14,
                strokeColor = if (entry.isCurrent) accent else Color.parseColor("#242D3E"),
                strokeDp = 1
            )
            setPadding(dp(6), dp(8), dp(6), dp(8))
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                if (marginEndDp > 0) marginEnd = dp(marginEndDp)
            }

            val iconWrap = FrameLayout(context).apply {
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(44))
            }
            iconWrap.addView(ImageView(context).apply {
                AppInfoCache.getIcon(context, entry.packageName)?.let { setImageDrawable(it) }
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LayoutParams(dp(38), dp(38)).apply { gravity = Gravity.CENTER }
            })
            iconWrap.addView(TextView(context).apply {
                text = "×"
                textSize = 11f
                setTextColor(Color.WHITE)
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                includeFontPadding = false
                background = solidBg(Color.parseColor("#E6EF4444"), 10)
                layoutParams = LayoutParams(dp(18), dp(18)).apply { gravity = Gravity.TOP or Gravity.END }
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

            addView(TextView(context).apply {
                text = entry.label
                textSize = 10.5f
                setTextColor(Color.parseColor("#F1F5FA"))
                setTypeface(typeface, Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                setPadding(0, dp(4), 0, 0)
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

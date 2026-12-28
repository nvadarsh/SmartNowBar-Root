package dev.curtana.smartnowbar.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.animation.PathInterpolator
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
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
 * Unified Smart Now Bar v3.0 (ZERO X / Cancel / Hide buttons, zero bleed-through):
 *  - Mode.COMPACT_STATUS_BAR: swipe left/right on the pill right of the clock to switch active tabs!
 *  - Mode.EXPANDED_LOCK_SCREEN:
 *      1) Opaque, richly themed SWIPEABLE TAB DECK (Music with album-art gradient, Bluetooth with
 *         ocean-blue earbuds + L/R/Case bars, Charging with emerald telemetry, Activities with indigo
 *         progress cards, Torch with amber theme, Notification Peek with cyan theme).
 *      2) Separate RECENT APPS horizontal carousel card directly BELOW the active tab deck.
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
    private var lastCarouselScrollX = 0
    private var isScrubbingSeekBar = false
    private var activeTabs: List<NowBarTab> = emptyList()
    private var activeTabIndex = 0
    private var tabSignature: String = ""

    private var mediaSeekBar: SeekBar? = null
    private var mediaElapsedTv: TextView? = null
    private var mediaDurationTv: TextView? = null
    private var autoCloseBar: View? = null
    private var waveformCompact: WaveformView? = null
    private var waveformExpanded: WaveformView? = null
    private var carouselScrollView: HorizontalScrollView? = null
    private var tabDeck: SwipeTabDeckView? = null
    private var tabChipViews: List<LinearLayout> = emptyList()
    private var dotViews: List<View> = emptyList()
    private var deckCardShell: FrameLayout? = null
    private var lyricsStripCard: View? = null
    private var belowLyricTicker: AnimatedLyricTickerView? = null
    private var belowNextLyricTv: TextView? = null
    private var belowLyricArt: ImageView? = null
    private var belowLyricWaveform: WaveformView? = null
    private var lastBelowTrackKey: String = ""
    private val smoothEase = PathInterpolator(0.22f, 1.0f, 0.36f, 1.0f)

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

    private fun gradientBg(
        topColor: Int,
        bottomColor: Int,
        radiusDp: Int,
        strokeColor: Int? = null,
        strokeDp: Int = 1
    ): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        intArrayOf(topColor, bottomColor)
    ).apply {
        cornerRadius = dp(radiusDp).toFloat()
        if (strokeColor != null) setStroke(dp(strokeDp), strokeColor)
    }

    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
        if (mode == Mode.EXPANDED_LOCK_SCREEN && (ev?.action == MotionEvent.ACTION_DOWN || ev?.action == MotionEvent.ACTION_MOVE)) {
            onInteraction?.invoke()
        }
        return super.dispatchTouchEvent(ev)
    }

    /** True when the rendered expanded deck already matches the state's active tab list & selection. */
    fun matchesTabSelection(state: SmartNowBarState, config: NowBarConfig): Boolean {
        val now = System.currentTimeMillis()
        val tabs = engine.buildActiveTabs(state, config, now)
        val sig = tabs.joinToString("|") { it.tabId }
        val idx = engine.resolveSelectedTabIndex(tabs, state, now)
        return sig == tabSignature && idx == activeTabIndex
    }

    fun getCurrentCompactSlot(): CompactSlot? = lastCompactSlot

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

    /** Staggered soft entrance for the below lyrics + thumbnail strip when opening the bar. */
    fun playOpeningCascade() {
        val strip = lyricsStripCard ?: return
        strip.animate().cancel()
        strip.alpha = 0f
        strip.translationY = dp(14).toFloat()
        strip.scaleX = 0.94f
        strip.scaleY = 0.94f
        strip.animate()
            .alpha(1f)
            .translationY(0f)
            .scaleX(1f)
            .scaleY(1f)
            .setStartDelay(90L)
            .setDuration(380L)
            .setInterpolator(smoothEase)
            .start()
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
        belowLyricWaveform?.setPlaying(media.isPlaying)
        updateBelowLyricText(media, animate = true)
    }

    private fun updateBelowLyricText(media: MediaSnapshot, animate: Boolean) {
        val ticker = belowLyricTicker ?: return
        val nextTv = belowNextLyricTv
        val state = lastState ?: return
        val bundle = state.syncedLyrics
        val liveBroadcast = state.lyric?.text?.takeIf { it.isNotBlank() }

        if (bundle != null && bundle.isSynced && bundle.lines.isNotEmpty()) {
            val idx = bundle.findIndexAt(media.estimatedPositionMs())
            val active = if (idx in bundle.lines.indices) bundle.lines[idx].text else (liveBroadcast ?: media.title)
            val upcoming = if (idx >= 0 && idx + 1 < bundle.lines.size) bundle.lines[idx + 1].text else media.artist.ifBlank { "Now Playing" }
            ticker.setTextAnimated(active, animate = animate)
            nextTv?.text = upcoming
        } else if (liveBroadcast != null) {
            ticker.setTextAnimated(liveBroadcast, animate = animate)
            nextTv?.text = media.title + if (media.artist.isNotBlank()) " · ${media.artist}" else ""
        } else {
            ticker.setTextAnimated(media.title, animate = animate)
            nextTv?.text = media.artist.ifBlank { "Playing" }
        }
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
        carouselScrollView?.let { lastCarouselScrollX = it.scrollX }
        lastState = state
        lastConfig = config
        mediaSeekBar = null
        mediaElapsedTv = null
        mediaDurationTv = null
        autoCloseBar = null
        waveformCompact = null
        waveformExpanded = null
        carouselScrollView = null
        tabDeck = null
        tabChipViews = emptyList()
        dotViews = emptyList()
        deckCardShell = null
        lyricsStripCard = null
        belowLyricTicker = null
        belowNextLyricTv = null
        belowLyricArt = null
        belowLyricWaveform = null

        removeAllViews()
        clipToOutline = true

        when (mode) {
            Mode.COMPACT_STATUS_BAR -> renderCompact(state, artwork, config, isLockScreen)
            Mode.EXPANDED_LOCK_SCREEN -> renderExpanded(state, artwork, config, showCountdownBar, isLockScreen)
        }
    }

    // -----------------------------------------------------------------------
    // COMPACT STATUS-BAR PILL (Swipe left/right to cycle tabs, tap to open)
    // -----------------------------------------------------------------------
    private fun renderCompact(state: SmartNowBarState, artwork: Bitmap?, config: NowBarConfig, isLockScreen: Boolean) {
        val tabs = engine.buildActiveTabs(state, config)
        if (state.shadeExpanded || state.availableWidthPx < state.minReadableWidthPx || tabs.isEmpty()) {
            lastCompactSlot = CompactSlot.Hidden
            visibility = View.GONE
            return
        }
        val idx = engine.resolveSelectedTabIndex(tabs, state)
        val activeTab = tabs[idx]
        val slot = engine.tabToCompactSlot(activeTab)
        lastCompactSlot = slot
        visibility = View.VISIBLE

        val accent = when (activeTab) {
            is NowBarTab.Media -> PaletteExtractor.extractForMedia(
                "${activeTab.media.packageName}:${activeTab.media.title}:${artwork?.generationId ?: 0}",
                artwork
            ).accentColor
            else -> parseColorSafe(activeTab.accentHex, config.accentColorHex)
        }
        val bgBase = parseColorSafe(config.bgColorHex, "#0F141F")
        val pillTop = blendColors(bgBase, accent, 0.16f)
        val pillHeight = if (isLockScreen) dp(44) else dp(config.compactHeightDp.coerceIn(22, 40))

        elevation = if (isLockScreen) dp(8).toFloat() else 0f
        background = gradientBg(
            topColor = withAlpha(pillTop, config.bgAlphaPercent.coerceAtLeast(88)),
            bottomColor = withAlpha(bgBase, config.bgAlphaPercent.coerceAtLeast(92)),
            radiusDp = if (isLockScreen) 24 else config.cornerRadiusDp.coerceIn(12, 24),
            strokeColor = withAlpha(accent, if (config.enableGlowBorder) 72 else 35),
            strokeDp = 1
        )

        val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        var startX = 0f
        var consumedSwipe = false

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(if (isLockScreen) 14 else 8), 0, dp(if (isLockScreen) 14 else 10), 0)
            layoutParams = LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, pillHeight)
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

        // Leading icon (real app logo OR themed vector icon)
        when (slot) {
            is CompactSlot.Bluetooth -> row.addView(ImageView(context).apply {
                setImageDrawable(ThemeIcons.icon(ThemeIcons.Kind.EARBUDS, accent))
                layoutParams = LinearLayout.LayoutParams(dp(15), dp(15)).apply { marginEnd = dp(5) }
            })
            is CompactSlot.Charging -> row.addView(ImageView(context).apply {
                setImageDrawable(ThemeIcons.icon(ThemeIcons.Kind.LIGHTNING, accent))
                layoutParams = LinearLayout.LayoutParams(dp(14), dp(14)).apply { marginEnd = dp(4) }
            })
            is CompactSlot.Torch -> row.addView(ImageView(context).apply {
                setImageDrawable(ThemeIcons.icon(ThemeIcons.Kind.TORCH, accent))
                layoutParams = LinearLayout.LayoutParams(dp(14), dp(14)).apply { marginEnd = dp(5) }
            })
            is CompactSlot.SystemEvent -> row.addView(ImageView(context).apply {
                val k = when (slot.kind) {
                    SystemEventKind.CHARGING, SystemEventKind.LOW_BATTERY -> ThemeIcons.Kind.LIGHTNING
                    SystemEventKind.BLUETOOTH -> ThemeIcons.Kind.EARBUDS
                    SystemEventKind.TORCH -> ThemeIcons.Kind.TORCH
                    SystemEventKind.RINGER, SystemEventKind.DND -> ThemeIcons.Kind.BELL
                }
                setImageDrawable(ThemeIcons.icon(k, accent))
                layoutParams = LinearLayout.LayoutParams(dp(14), dp(14)).apply { marginEnd = dp(5) }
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
                        background = solidBg(Color.TRANSPARENT, 6)
                        clipToOutline = true
                        layoutParams = LinearLayout.LayoutParams(dp(if (isLockScreen) 20 else 18), dp(if (isLockScreen) 20 else 18)).apply {
                            if (!(slot is CompactSlot.CurrentApp && config.compactIconOnlyIdle)) marginEnd = dp(5)
                        }
                    })
                }
            }
        }

        if (slot is CompactSlot.CurrentApp && config.compactIconOnlyIdle) {
            row.setPadding(dp(5), 0, dp(5), 0)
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

        val hasWaveform = config.showMediaWaveform && (slot is CompactSlot.Media || slot is CompactSlot.Lyric)
        val hasTabDots = tabs.size > 1
        val reservePx = dp(36 + (if (hasWaveform) 22 else 0) + (if (hasTabDots) 16 else 0))
        val maxTextPx = (state.availableWidthPx - reservePx - (if (isLockScreen) dp(24) else 0)).coerceAtLeast(dp(34))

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

        row.addView(TextView(context).apply {
            text = labelText
            textSize = if (isLockScreen) 12.5f else 11.5f
            setTextColor(Color.parseColor("#F8FAFC"))
            setTypeface(typeface, Typeface.BOLD)
            isSingleLine = true
            maxWidth = maxTextPx
            ellipsize = TextUtils.TruncateAt.MARQUEE
            isSelected = true
        })

        if (hasWaveform) {
            val wf = WaveformView(context).apply {
                setBarColor(accent)
                setPlaying(true)
                layoutParams = LinearLayout.LayoutParams(dp(15), dp(12)).apply { marginStart = dp(5) }
            }
            waveformCompact = wf
            row.addView(wf)
        }

        // Subtle pill dot indicator showing multiple swipeable tabs are active
        if (hasTabDots) {
            row.addView(LinearLayout(context).apply {
                orientation = if (isLockScreen) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = dp(if (isLockScreen) 8 else 5)
                }
                tabs.take(3).forEachIndexed { i, _ ->
                    addView(View(context).apply {
                        val active = i == idx.coerceAtMost(2)
                        background = solidBg(if (active) accent else Color.parseColor("#5594A3B8"), 4)
                        layoutParams = if (isLockScreen) {
                            LinearLayout.LayoutParams(dp(if (active) 10 else 4), dp(4)).apply {
                                if (i > 0) marginStart = dp(3)
                            }
                        } else {
                            LinearLayout.LayoutParams(dp(4), dp(if (active) 6 else 4)).apply {
                                if (i > 0) topMargin = dp(2)
                            }
                        }
                    })
                }
            })
        }

        addView(row)
    }

    // -----------------------------------------------------------------------
    // EXPANDED UNIFIED PANEL:
    //   1) Opaque, richly themed SWIPEABLE TABS DECK (one active feature per tab!)
    //   2) Separate RECENT APPS category card directly BELOW!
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

        activeTabs = tabs
        activeTabIndex = engine.resolveSelectedTabIndex(tabs, state, now)
        tabSignature = tabs.joinToString("|") { it.tabId }

        val outerCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }

        // 1. SWIPEABLE ACTIVE TABS DECK
        if (tabs.isNotEmpty()) {
            val activeTab = tabs[activeTabIndex]
            val shell = FrameLayout(context).apply {
                clipToOutline = true
                elevation = dp(10).toFloat()
                layoutParams = LinearLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT,
                    LayoutParams.WRAP_CONTENT
                ).apply { if (recents.isNotEmpty()) bottomMargin = dp(8) }
            }
            deckCardShell = shell

            val deckInner = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            }

            // Hairline auto-close progress bar at the very top edge
            val bar = View(context).apply {
                setBackgroundColor(accentForTab(activeTab, artwork, config))
                visibility = if (showCountdownBar) View.VISIBLE else View.GONE
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(2))
            }
            autoCloseBar = bar
            deckInner.addView(bar)

            // Tab chips strip (only when 2+ tabs exist — swipe OR tap any chip!)
            if (tabs.size > 1) {
                val chipScroll = HorizontalScrollView(context).apply {
                    isHorizontalScrollBarEnabled = false
                    setPadding(dp(12), dp(10), dp(12), dp(2))
                    layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                }
                val chipRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val builtChips = ArrayList<LinearLayout>()
                tabs.forEachIndexed { idx, tab ->
                    val chip = buildTabChip(tab, artwork, config, isSelected = idx == activeTabIndex) {
                        onInteraction?.invoke()
                        tabDeck?.selectPage(idx, animate = true, notify = true)
                    }
                    builtChips.add(chip)
                    chipRow.addView(chip)
                }
                tabChipViews = builtChips
                chipScroll.addView(chipRow)
                deckInner.addView(chipScroll)
            }

            // Swipeable page container
            val pager = SwipeTabDeckView(context).apply {
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                onUserInteract = { onInteraction?.invoke() }
                onPageChanged = { newIdx ->
                    activeTabIndex = newIdx
                    val selected = activeTabs.getOrNull(newIdx)
                    if (selected != null) {
                        updateDeckChrome(selected, artwork, config)
                        SmartNowBarRuntime.engine.selectTab(selected.tabId)
                    }
                }
            }
            val pageViews = tabs.map { tab -> buildTabPage(tab, artwork, config) }
            pager.setPages(pageViews, activeTabIndex)
            tabDeck = pager
            deckInner.addView(pager)

            // Minimal dot page indicator at bottom of tab card (when 2+ tabs)
            if (tabs.size > 1) {
                val dotsRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                    setPadding(0, dp(2), 0, dp(10))
                    layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                }
                val builtDots = ArrayList<View>()
                tabs.forEachIndexed { idx, tab ->
                    val d = View(context)
                    styleDot(d, idx == activeTabIndex, accentForTab(tab, artwork, config))
                    builtDots.add(d)
                    dotsRow.addView(d)
                }
                dotViews = builtDots
                deckInner.addView(dotsRow)
            }

            shell.addView(deckInner)
            updateDeckChrome(activeTab, artwork, config)
            outerCol.addView(shell)
        }

        // 2. SEPARATE "RECENT APPS" CATEGORY CARD DIRECTLY BELOW
        if (recents.isNotEmpty()) {
            outerCol.addView(buildRecentAppsCard(recents, config, now).apply {
                if (config.showLyricsStrip && state.media != null) {
                    (layoutParams as? LinearLayout.LayoutParams)?.bottomMargin = dp(8)
                }
            })
        }

        // 3. ANIMATED LIVE LYRICS + SONG THUMBNAIL STRIP IN BELOW
        val playingMedia = state.media
        if (config.showLyricsStrip && playingMedia != null) {
            val strip = buildBelowLyricsStrip(playingMedia, artwork, config)
            lyricsStripCard = strip
            outerCol.addView(strip)
        }

        addView(outerCol)
    }

    private fun accentForTab(tab: NowBarTab, artwork: Bitmap?, config: NowBarConfig): Int =
        when (tab) {
            is NowBarTab.Media -> PaletteExtractor.extractForMedia(
                "${tab.media.packageName}:${tab.media.title}:${artwork?.generationId ?: 0}",
                artwork
            ).accentColor
            else -> parseColorSafe(tab.accentHex, config.accentColorHex)
        }

    private fun gradientColorsForTab(tab: NowBarTab, artwork: Bitmap?, config: NowBarConfig): Pair<Int, Int> =
        when (tab) {
            is NowBarTab.Media -> {
                val pal = PaletteExtractor.extractForMedia(
                    "${tab.media.packageName}:${tab.media.title}:${artwork?.generationId ?: 0}",
                    artwork
                )
                pal.topColor to pal.bottomColor
            }
            is NowBarTab.Bluetooth -> Color.parseColor("#0A2548") to Color.parseColor("#081529")
            is NowBarTab.Charging -> Color.parseColor("#073326") to Color.parseColor("#071B16")
            is NowBarTab.Torch -> Color.parseColor("#3E2504") to Color.parseColor("#1D1305")
            is NowBarTab.Peek -> Color.parseColor("#0D2D3E") to Color.parseColor("#091923")
            is NowBarTab.Activity -> if (tab.card.isCall) {
                Color.parseColor("#093524") to Color.parseColor("#071B15")
            } else {
                Color.parseColor("#1D1A4C") to Color.parseColor("#0E1027")
            }
            is NowBarTab.SystemEv -> {
                val base = parseColorSafe(tab.event.accentHex, config.accentColorHex)
                blendColors(Color.parseColor("#111622"), base, 0.30f) to Color.parseColor("#0B0E17")
            }
            is NowBarTab.CurrentApp -> Color.parseColor("#182032") to Color.parseColor("#0E131E")
        }

    private fun updateDeckChrome(activeTab: NowBarTab, artwork: Bitmap?, config: NowBarConfig) {
        val alpha = config.bgAlphaPercent.coerceAtLeast(88)
        val radius = config.cornerRadiusDp.coerceIn(14, 28)
        val accent = accentForTab(activeTab, artwork, config)
        val (topCol, botCol) = gradientColorsForTab(activeTab, artwork, config)

        deckCardShell?.background = gradientBg(
            topColor = withAlpha(topCol, alpha),
            bottomColor = withAlpha(botCol, alpha.coerceAtLeast(95)),
            radiusDp = radius,
            strokeColor = withAlpha(accent, if (config.enableGlowBorder) 68 else 32),
            strokeDp = 1
        )
        autoCloseBar?.setBackgroundColor(accent)

        tabChipViews.forEachIndexed { idx, chip ->
            val t = activeTabs.getOrNull(idx) ?: return@forEachIndexed
            val tAccent = accentForTab(t, artwork, config)
            val selected = idx == activeTabIndex
            chip.background = solidBg(
                color = if (selected) withAlpha(tAccent, 30) else Color.parseColor("#24FFFFFF"),
                radiusDp = 12,
                strokeColor = if (selected) withAlpha(tAccent, 80) else Color.TRANSPARENT,
                strokeDp = 1
            )
            val tv = chip.getChildAt(1) as? TextView
            tv?.setTextColor(if (selected) Color.WHITE else Color.parseColor("#C2CCDC"))
        }

        dotViews.forEachIndexed { idx, d ->
            val t = activeTabs.getOrNull(idx) ?: return@forEachIndexed
            styleDot(d, idx == activeTabIndex, accentForTab(t, artwork, config))
        }
    }

    private fun styleDot(v: View, selected: Boolean, accent: Int) {
        v.background = solidBg(if (selected) accent else Color.parseColor("#4DFFFFFF"), 4)
        v.layoutParams = LinearLayout.LayoutParams(dp(if (selected) 16 else 5), dp(5)).apply {
            marginStart = dp(3)
            marginEnd = dp(3)
        }
    }

    private fun buildTabChip(
        tab: NowBarTab,
        artwork: Bitmap?,
        config: NowBarConfig,
        isSelected: Boolean,
        onClick: () -> Unit
    ): LinearLayout = LinearLayout(context).apply {
        val accent = accentForTab(tab, artwork, config)
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(9), dp(4), dp(9), dp(4))
        background = solidBg(
            color = if (isSelected) withAlpha(accent, 30) else Color.parseColor("#24FFFFFF"),
            radiusDp = 12,
            strokeColor = if (isSelected) withAlpha(accent, 80) else Color.TRANSPARENT
        )
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(6) }

        addView(View(context).apply {
            background = solidBg(accent, 4)
            layoutParams = LinearLayout.LayoutParams(dp(6), dp(6)).apply { marginEnd = dp(5) }
        })
        addView(TextView(context).apply {
            text = tab.chipLabel
            textSize = 10.5f
            setTextColor(if (isSelected) Color.WHITE else Color.parseColor("#C2CCDC"))
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
        })
        setOnClickListener { onClick() }
    }

    private fun buildTabPage(tab: NowBarTab, artwork: Bitmap?, config: NowBarConfig): View =
        when (tab) {
            is NowBarTab.Media -> buildMediaPage(tab.media, tab.lyric?.text, artwork, config)
            is NowBarTab.Bluetooth -> buildBluetoothPage(tab.bt)
            is NowBarTab.Charging -> buildChargingPage(tab.charging)
            is NowBarTab.Torch -> buildTorchPage()
            is NowBarTab.Peek -> buildPeekPage(tab.peek.packageName, tab.peek.title, tab.peek.text, tab.peek.contentIntent)
            is NowBarTab.SystemEv -> buildSystemEventPage(tab.event.kind, tab.event.label, tab.event.detail, parseColorSafe(tab.event.accentHex, config.accentColorHex))
            is NowBarTab.Activity -> buildActivityPage(tab.card)
            is NowBarTab.CurrentApp -> buildCurrentAppPage(tab.app.packageName, tab.app.label)
        }

    // --- TAB 1: MEDIA (Blurred Art Scrim + App Logo + Waveform + SeekBar + Prev/Play/Next) ---
    private fun buildMediaPage(
        media: MediaSnapshot,
        lyricText: String?,
        artwork: Bitmap?,
        config: NowBarConfig
    ): BackdropFrameLayout = BackdropFrameLayout(context).apply {
        val pal = PaletteExtractor.extractForMedia(
            "${media.packageName}:${media.title}:${artwork?.generationId ?: 0}",
            artwork
        )
        val accent = pal.accentColor

        if (config.enableArtBlur && artwork != null && !artwork.isRecycled) {
            // Added as backdrops so their height tracks content EXACTLY (never stretches full-screen!)
            addBackdropView(View(context).apply {
                background = gradientBg(
                    Color.parseColor("#880B0D14"),
                    Color.parseColor("#CC0A0C12"),
                    0
                )
            })
            addBackdropView(ImageView(context).apply {
                setImageBitmap(artwork)
                scaleType = ImageView.ScaleType.CENTER_CROP
                alpha = 0.30f
                setRenderEffect(RenderEffect.createBlurEffect(28f, 28f, Shader.TileMode.CLAMP))
            })
        }

        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }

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
            layoutParams = LinearLayout.LayoutParams(dp(56), dp(56)).apply { marginEnd = dp(12) }
        }
        artWrap.addView(ImageView(context).apply {
            if (artwork != null && !artwork.isRecycled) setImageBitmap(artwork)
            else setImageDrawable(AppInfoCache.getIcon(context, media.packageName) ?: ThemeIcons.icon(ThemeIcons.Kind.MUSIC_NOTE, accent))
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = solidBg(Color.parseColor("#222738"), 12)
            clipToOutline = true
            layoutParams = LayoutParams(dp(56), dp(56))
        })
        if (artwork != null) {
            AppInfoCache.getIcon(context, media.packageName)?.let { badge ->
                artWrap.addView(ImageView(context).apply {
                    setImageDrawable(badge)
                    background = solidBg(Color.parseColor("#E60D111A"), 6)
                    setPadding(dp(1), dp(1), dp(1), dp(1))
                    layoutParams = LayoutParams(dp(18), dp(18)).apply { gravity = Gravity.BOTTOM or Gravity.END }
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
            ellipsize = TextUtils.TruncateAt.END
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
        if (media.isPlaying && !lyricText.isNullOrBlank()) {
            textCol.addView(TextView(context).apply {
                text = lyricText
                textSize = 11.5f
                setTextColor(accent)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(2), 0, 0)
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
        col.addView(topRow)

        // SeekBar + timestamps
        val posMs = media.estimatedPositionMs()
        val seekRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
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
        col.addView(seekRow)

        // Fixed-size YouTube Music-style transport row (48dp Prev | 56dp solid white Play/Pause | 48dp Next)
        // Every button locks its exact outer box & 30dp inner icon box so toggling Play/Pause never shifts.
        val controls = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(60)).apply {
                topMargin = dp(4)
            }
        }
        controls.addView(
            mediaBtn(
                kind = ThemeIcons.Kind.PREV,
                desc = "Previous",
                bg = null,
                rippleColor = Color.parseColor("#38FFFFFF"),
                tint = Color.WHITE,
                boxDp = 48,
                iconDp = 30,
                enabled = media.canSkipPrevious,
                marginSideDp = 16
            ) {
                onInteraction?.invoke()
                SmartNowBarRuntime.mediaBridge?.skipPrevious()
            }
        )
        controls.addView(
            mediaBtn(
                kind = if (media.isPlaying) ThemeIcons.Kind.PAUSE else ThemeIcons.Kind.PLAY,
                desc = if (media.isPlaying) "Pause" else "Play",
                bg = Color.WHITE,
                rippleColor = Color.parseColor("#33000000"),
                tint = Color.parseColor("#0E1118"),
                boxDp = 56,
                iconDp = 30,
                enabled = true,
                marginSideDp = 4
            ) {
                onInteraction?.invoke()
                SmartNowBarRuntime.mediaBridge?.togglePlayPause()
            }
        )
        controls.addView(
            mediaBtn(
                kind = ThemeIcons.Kind.NEXT,
                desc = "Next",
                bg = null,
                rippleColor = Color.parseColor("#38FFFFFF"),
                tint = Color.WHITE,
                boxDp = 48,
                iconDp = 30,
                enabled = media.canSkipNext,
                marginSideDp = 16
            ) {
                onInteraction?.invoke()
                SmartNowBarRuntime.mediaBridge?.skipNext()
            }
        )
        col.addView(controls)

        addView(col)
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

    // --- TAB 2: BLUETOOTH (Distinct ocean-blue earbuds + L/R/Case battery bars!) ---
    private fun buildBluetoothPage(bt: BluetoothSnapshot): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(12))

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(12)
            }
        }
        header.addView(FrameLayout(context).apply {
            background = solidBg(Color.parseColor("#2A38BDF8"), 14, Color.parseColor("#6638BDF8"))
            layoutParams = LinearLayout.LayoutParams(dp(50), dp(50)).apply { marginEnd = dp(12) }
            addView(ImageView(context).apply {
                setImageDrawable(ThemeIcons.icon(ThemeIcons.Kind.EARBUDS, Color.parseColor("#7DD3FC")))
                layoutParams = LayoutParams(dp(30), dp(30)).apply { gravity = Gravity.CENTER }
            })
        })
        val infoCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        infoCol.addView(TextView(context).apply {
            text = bt.deviceName
            textSize = 15.5f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        infoCol.addView(TextView(context).apply {
            text = "BLUETOOTH AUDIO · CONNECTED"
            textSize = 10f
            letterSpacing = 0.06f
            setTextColor(Color.parseColor("#7DD3FC"))
            setTypeface(typeface, Typeface.BOLD)
        })
        header.addView(infoCol)
        addView(header)

        // Separate crisp battery chips so L / R / Case NEVER truncate!
        val hasTws = bt.leftPercent != null || bt.rightPercent != null || bt.casePercent != null
        val barsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        if (hasTws) {
            if (bt.leftPercent != null) barsRow.addView(batteryChip("LEFT", bt.leftPercent, marginEndDp = 6))
            if (bt.rightPercent != null) barsRow.addView(batteryChip("RIGHT", bt.rightPercent, marginEndDp = 6))
            if (bt.casePercent != null) barsRow.addView(batteryChip("CASE", bt.casePercent, marginEndDp = 0))
        } else if (bt.batteryPercent != null) {
            barsRow.addView(batteryChip("BATTERY", bt.batteryPercent, marginEndDp = 0))
        } else {
            barsRow.addView(TextView(context).apply {
                text = "Connected — waiting for battery readout from headset"
                textSize = 12f
                setTextColor(Color.parseColor("#BAE6FD"))
            })
        }
        addView(barsRow)
    }

    private fun batteryChip(label: String, percent: Int, marginEndDp: Int): LinearLayout = LinearLayout(context).apply {
        val color = when {
            percent <= 20 -> Color.parseColor("#F87171")
            percent <= 50 -> Color.parseColor("#FBBF24")
            else -> Color.parseColor("#38BDF8")
        }
        orientation = LinearLayout.VERTICAL
        background = solidBg(Color.parseColor("#2A0F172A"), 12, Color.parseColor("#3338BDF8"))
        setPadding(dp(10), dp(8), dp(10), dp(8))
        layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
            if (marginEndDp > 0) marginEnd = dp(marginEndDp)
        }
        addView(TextView(context).apply {
            text = label
            textSize = 9.5f
            letterSpacing = 0.06f
            setTextColor(Color.parseColor("#BAE6FD"))
            setTypeface(typeface, Typeface.BOLD)
        })
        addView(TextView(context).apply {
            text = "$percent%"
            textSize = 17f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(1), 0, dp(4))
        })
        addView(ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = percent.coerceIn(0, 100)
            progressTintList = ColorStateList.valueOf(color)
            progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor("#33FFFFFF"))
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(5))
        })
    }

    // --- TAB 3: CHARGING (Distinct emerald green telemetry!) ---
    private fun buildChargingPage(ch: ChargingSnapshot): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(12))

        val top = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            }
        }
        top.addView(FrameLayout(context).apply {
            background = solidBg(Color.parseColor("#2A34D399"), 14, Color.parseColor("#6634D399"))
            layoutParams = LinearLayout.LayoutParams(dp(50), dp(50)).apply { marginEnd = dp(12) }
            addView(ImageView(context).apply {
                setImageDrawable(ThemeIcons.icon(ThemeIcons.Kind.LIGHTNING, Color.parseColor("#6EE7B7")))
                layoutParams = LayoutParams(dp(28), dp(28)).apply { gravity = Gravity.CENTER }
            })
        })
        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        val usbTag = ch.usbType?.let { " · $it" }.orEmpty()
        titleCol.addView(TextView(context).apply {
            text = String.format(Locale.US, "%d%% · %.1f W", ch.percent, ch.watts)
            textSize = 19f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
        })
        titleCol.addView(TextView(context).apply {
            text = (if (ch.isCharging) "CHARGING" else "PLUGGED IN") + usbTag
            textSize = 10f
            letterSpacing = 0.06f
            setTextColor(Color.parseColor("#6EE7B7"))
            setTypeface(typeface, Typeface.BOLD)
        })
        top.addView(titleCol)
        addView(top)

        addView(ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = ch.percent.coerceIn(0, 100)
            progressTintList = ColorStateList.valueOf(Color.parseColor("#34D399"))
            progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor("#33FFFFFF"))
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(6)).apply {
                bottomMargin = dp(10)
            }
        })

        val statsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        statsRow.addView(statChip("CURRENT", String.format(Locale.US, "%.0f mA", ch.currentMa), 6))
        statsRow.addView(statChip("VOLTAGE", String.format(Locale.US, "%.2f V", ch.voltageV), 6))
        statsRow.addView(statChip("TEMP", String.format(Locale.US, "%.1f °C", ch.tempC), 0))
        addView(statsRow)
    }

    private fun statChip(label: String, value: String, marginEndDp: Int): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = solidBg(Color.parseColor("#2E052019"), 10, Color.parseColor("#3334D399"))
        setPadding(dp(8), dp(6), dp(8), dp(6))
        layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
            if (marginEndDp > 0) marginEnd = dp(marginEndDp)
        }
        addView(TextView(context).apply {
            text = label
            textSize = 9f
            setTextColor(Color.parseColor("#A7F3D0"))
            setTypeface(typeface, Typeface.BOLD)
        })
        addView(TextView(context).apply {
            text = value
            textSize = 13f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
        })
    }

    // --- TAB 4: TORCH (Warm amber theme!) ---
    private fun buildTorchPage(): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), dp(14), dp(14), dp(14))
        addView(FrameLayout(context).apply {
            background = solidBg(Color.parseColor("#33FACC15"), 14, Color.parseColor("#77FACC15"))
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(12) }
            addView(ImageView(context).apply {
                setImageDrawable(ThemeIcons.icon(ThemeIcons.Kind.TORCH, Color.parseColor("#FDE047")))
                layoutParams = LayoutParams(dp(26), dp(26)).apply { gravity = Gravity.CENTER }
            })
        })
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(context).apply {
                text = "Flashlight Active"
                textSize = 15f
                setTextColor(Color.WHITE)
                setTypeface(typeface, Typeface.BOLD)
            })
            addView(TextView(context).apply {
                text = "Tap anywhere on this card to turn off"
                textSize = 12f
                setTextColor(Color.parseColor("#FDE68A"))
            })
        })
        setOnClickListener {
            onInteraction?.invoke()
            SmartNowBarRuntime.torchToggle?.invoke()
        }
    }

    // --- TAB 5: NOTIFICATION PEEK (Cyan theme!) ---
    private fun buildPeekPage(
        pkg: String,
        title: String,
        body: String,
        intent: android.app.PendingIntent?
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(12))
        AppInfoCache.getIcon(context, pkg)?.let { d ->
            addView(ImageView(context).apply {
                setImageDrawable(d)
                layoutParams = LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginEnd = dp(12) }
            })
        }
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        col.addView(TextView(context).apply {
            text = title
            textSize = 14.5f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        if (body.isNotBlank()) {
            col.addView(TextView(context).apply {
                text = body
                textSize = 12f
                setTextColor(Color.parseColor("#CFFAFE"))
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            })
        }
        addView(col)
        setOnClickListener {
            onInteraction?.invoke()
            SmartNowBarRuntime.openPendingIntentOrApp(context, intent, pkg)
            onAppOpened?.invoke(pkg)
        }
    }

    // --- TAB 6: SYSTEM EVENT ---
    private fun buildSystemEventPage(
        kind: SystemEventKind,
        label: String,
        detail: String,
        accent: Int
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), dp(14), dp(14), dp(14))
        val iconKind = when (kind) {
            SystemEventKind.CHARGING, SystemEventKind.LOW_BATTERY -> ThemeIcons.Kind.LIGHTNING
            SystemEventKind.BLUETOOTH -> ThemeIcons.Kind.EARBUDS
            SystemEventKind.TORCH -> ThemeIcons.Kind.TORCH
            SystemEventKind.RINGER, SystemEventKind.DND -> ThemeIcons.Kind.BELL
        }
        addView(FrameLayout(context).apply {
            background = solidBg(withAlpha(accent, 25), 14, withAlpha(accent, 65))
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(46)).apply { marginEnd = dp(12) }
            addView(ImageView(context).apply {
                setImageDrawable(ThemeIcons.icon(iconKind, accent))
                layoutParams = LayoutParams(dp(24), dp(24)).apply { gravity = Gravity.CENTER }
            })
        })
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply {
                text = label
                textSize = 15.5f
                setTextColor(Color.WHITE)
                setTypeface(typeface, Typeface.BOLD)
            })
            if (detail.isNotBlank()) {
                addView(TextView(context).apply {
                    text = detail
                    textSize = 12f
                    setTextColor(Color.parseColor("#CBD5E1"))
                })
            }
        })
    }

    // --- TAB 7: ONGOING ACTIVITY / DOWNLOAD / CALL (Indigo theme!) ---
    private fun buildActivityPage(card: ActivityCard): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(12))
        val accent = if (card.isCall) Color.parseColor("#4ADE80") else Color.parseColor("#818CF8")

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        AppInfoCache.getIcon(context, card.packageName)?.let { d ->
            row.addView(ImageView(context).apply {
                setImageDrawable(d)
                layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(12) }
            })
        }
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        col.addView(TextView(context).apply {
            text = card.title
            textSize = 14.5f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        if (card.subtitle.isNotBlank()) {
            col.addView(TextView(context).apply {
                text = card.subtitle
                textSize = 12f
                setTextColor(Color.parseColor("#C7D2FE"))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
        }
        row.addView(col)
        if (card.progressMax != null && card.progressMax > 0 && !card.indeterminate) {
            val pct = ((card.progress ?: 0) * 100) / card.progressMax
            row.addView(TextView(context).apply {
                text = "${pct.coerceIn(0, 100)}%"
                textSize = 15f
                setTextColor(accent)
                setTypeface(typeface, Typeface.BOLD)
            })
        }
        addView(row)

        if (card.indeterminate || (card.progressMax != null && card.progressMax > 0)) {
            addView(ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
                isIndeterminate = card.indeterminate
                max = card.progressMax ?: 100
                progress = card.progress ?: 0
                progressTintList = ColorStateList.valueOf(accent)
                progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor("#33FFFFFF"))
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(6)).apply {
                    topMargin = dp(10)
                }
            })
        }

        setOnClickListener {
            onInteraction?.invoke()
            SmartNowBarRuntime.openPendingIntentOrApp(context, card.contentIntent, card.packageName)
            onAppOpened?.invoke(card.packageName)
        }
    }

    // --- TAB 8: CURRENT OPENED APP (Fallback idle tab) ---
    private fun buildCurrentAppPage(pkg: String, label: String): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(12))
        AppInfoCache.getIcon(context, pkg)?.let { d ->
            addView(ImageView(context).apply {
                setImageDrawable(d)
                layoutParams = LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginEnd = dp(12) }
            })
        }
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply {
                text = label
                textSize = 15f
                setTextColor(Color.WHITE)
                setTypeface(typeface, Typeface.BOLD)
            })
            addView(TextView(context).apply {
                text = "Currently open"
                textSize = 11.5f
                setTextColor(Color.parseColor("#94A3B8"))
            })
        })
    }

    // -----------------------------------------------------------------------
    // SEPARATE RECENT APPS CATEGORY CARD BELOW TABS
    // -----------------------------------------------------------------------
    private fun buildRecentAppsCard(
        recents: List<RecentAppEntry>,
        config: NowBarConfig,
        nowWallMs: Long
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val alpha = config.bgAlphaPercent.coerceAtLeast(94)
        val radius = config.cornerRadiusDp.coerceIn(14, 24)
        val accent = parseColorSafe(config.accentColorHex, "#7FB7FF")
        background = solidBg(
            color = withAlpha(Color.parseColor("#111622"), alpha),
            radiusDp = radius,
            strokeColor = if (config.enableGlowBorder) Color.parseColor("#447FB7FF") else Color.parseColor("#2A3448"),
            strokeDp = 1
        )
        elevation = dp(6).toFloat()
        setPadding(dp(12), dp(10), dp(12), dp(10))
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
            textSize = 10f
            letterSpacing = 0.10f
            setTextColor(accent)
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        })
        hdr.addView(TextView(context).apply {
            text = "${recents.size}"
            textSize = 9.5f
            setTextColor(Color.parseColor("#CBD5E1"))
            background = solidBg(Color.parseColor("#26334B"), 8)
            setPadding(dp(7), dp(1), dp(7), dp(1))
        })
        addView(hdr)

        val hsv = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        carouselScrollView = hsv

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        recents.forEach { entry ->
            row.addView(buildRecentAppTile(entry, config, accent, nowWallMs))
        }
        hsv.addView(row)
        hsv.post { hsv.scrollTo(lastCarouselScrollX, 0) }
        addView(hsv)
    }

    private fun buildRecentAppTile(
        entry: RecentAppEntry,
        config: NowBarConfig,
        accent: Int,
        nowWallMs: Long
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        background = solidBg(
            color = if (entry.isCurrent) Color.parseColor("#1F2F49") else Color.parseColor("#1A2233"),
            radiusDp = 14,
            strokeColor = if (entry.isCurrent) accent else Color.parseColor("#2C3952"),
            strokeDp = 1
        )
        setPadding(dp(6), dp(8), dp(6), dp(7))
        layoutParams = LinearLayout.LayoutParams(dp(72), LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(8)
        }

        val iconWrap = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(58), dp(42))
        }
        iconWrap.addView(ImageView(context).apply {
            AppInfoCache.getIcon(context, entry.packageName)?.let { setImageDrawable(it) }
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LayoutParams(dp(36), dp(36)).apply { gravity = Gravity.CENTER }
        })
        if (entry.unreadCount > 0) {
            iconWrap.addView(TextView(context).apply {
                text = if (entry.unreadCount > 9) "9+" else entry.unreadCount.toString()
                textSize = 8f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                background = solidBg(accent, 8)
                layoutParams = LayoutParams(dp(15), dp(15)).apply {
                    gravity = Gravity.TOP or Gravity.START
                }
            })
        }
        // Small X badge to force-stop/close ONLY this recent app (keeps main activity tabs X-free)
        iconWrap.addView(TextView(context).apply {
            text = "×"
            textSize = 11f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            includeFontPadding = false
            background = solidBg(Color.parseColor("#E6EF4444"), 9)
            layoutParams = LayoutParams(dp(17), dp(17)).apply {
                gravity = Gravity.TOP or Gravity.END
            }
            setOnClickListener {
                onInteraction?.invoke()
                val targetPkg = entry.packageName
                val appLabel = entry.label
                SmartNowBarRuntime.removeRecentApp(targetPkg)
                SmartNowBarRuntime.logEvent("Closing $appLabel...")
                CoroutineScope(Dispatchers.Main.immediate).launch {
                    val res = RootRecentAppsReader.forceStopApp(targetPkg, context.packageName)
                    SmartNowBarRuntime.logEvent(
                        if (res.isSuccess) "Closed $appLabel" else "Removed $appLabel (${res.exceptionOrNull()?.message})"
                    )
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

        if (config.showAppStatusAndMemory) {
            val statusLine = when {
                entry.isPlayingMedia -> "Playing"
                entry.unreadCount > 0 -> if (entry.unreadCount == 1) "1 new" else "${entry.unreadCount} new"
                entry.isCurrent -> entry.memoryMb?.let { "Now · ${it}M" } ?: "Now"
                else -> {
                    val ago = formatAgo(nowWallMs - entry.lastActiveMs)
                    entry.memoryMb?.let { "${ago} · ${it}M" } ?: ago
                }
            }
            addView(TextView(context).apply {
                text = statusLine
                textSize = 8.5f
                setTextColor(if (entry.isCurrent || entry.isPlayingMedia) accent else Color.parseColor("#94A3B8"))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
            })
        }

        setOnClickListener {
            onInteraction?.invoke()
            if (AppInfoCache.launchApp(context, entry.packageName)) {
                SmartNowBarRuntime.logEvent("Opened ${entry.label}")
                onAppOpened?.invoke(entry.packageName)
            }
        }
    }


    private fun buildBelowLyricsStrip(
        media: MediaSnapshot,
        artwork: Bitmap?,
        config: NowBarConfig
    ): BackdropFrameLayout {
        val pal = PaletteExtractor.extractForMedia(
            "${media.packageName}:${media.title}:${artwork?.generationId ?: 0}",
            artwork
        )
        val accent = pal.accentColor
        val trackKey = "${media.packageName}|${media.title}|${media.artist}"
        val trackChanged = trackKey != lastBelowTrackKey
        lastBelowTrackKey = trackKey

        return BackdropFrameLayout(context).apply {
            clipToOutline = true
            elevation = dp(8).toFloat()
            background = gradientBg(
                topColor = withAlpha(pal.topColor, 95),
                bottomColor = withAlpha(pal.bottomColor, 97),
                radiusDp = config.cornerRadiusDp.coerceIn(14, 24),
                strokeColor = withAlpha(accent, if (config.enableGlowBorder) 68 else 32),
                strokeDp = 1
            )
            layoutParams = LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT
            )

            if (config.enableArtBlur && artwork != null && !artwork.isRecycled) {
                addBackdropView(View(context).apply {
                    background = gradientBg(Color.parseColor("#880A0D14"), Color.parseColor("#CC0A0D14"), 0)
                })
                addBackdropView(ImageView(context).apply {
                    setImageBitmap(artwork)
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    alpha = 0.24f
                    setRenderEffect(RenderEffect.createBlurEffect(26f, 26f, Shader.TileMode.CLAMP))
                })
            }

            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            }

            val thumb = ImageView(context).apply {
                if (artwork != null && !artwork.isRecycled) setImageBitmap(artwork)
                else setImageDrawable(AppInfoCache.getIcon(context, media.packageName) ?: ThemeIcons.icon(ThemeIcons.Kind.MUSIC_NOTE, accent))
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = solidBg(Color.parseColor("#22283A"), 12)
                clipToOutline = true
                layoutParams = LinearLayout.LayoutParams(dp(46), dp(46)).apply { marginEnd = dp(12) }
                if (trackChanged) {
                    alpha = 0.3f
                    scaleX = 0.88f
                    scaleY = 0.88f
                    animate()
                        .alpha(1f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(380L)
                        .setInterpolator(smoothEase)
                        .start()
                }
            }
            belowLyricArt = thumb
            row.addView(thumb)

            val textCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            }

            val tagTv = TextView(context).apply {
                val bundle = lastState?.syncedLyrics
                text = when {
                    bundle?.isSynced == true -> "LIVE LYRICS · ${media.title.uppercase(Locale.ROOT)}"
                    else -> "NOW PLAYING"
                }
                textSize = 9f
                letterSpacing = 0.08f
                setTextColor(accent)
                setTypeface(typeface, Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            textCol.addView(tagTv)

            val ticker = AnimatedLyricTickerView(context).apply {
                setAccentColor(Color.WHITE)
                layoutParams = LinearLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT,
                    LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(2) }
            }
            belowLyricTicker = ticker
            textCol.addView(ticker)

            val nextTv = TextView(context).apply {
                textSize = 11f
                setTextColor(Color.parseColor("#B5C2D6"))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(1), 0, 0)
            }
            belowNextLyricTv = nextTv
            textCol.addView(nextTv)

            row.addView(textCol)

            if (config.showMediaWaveform) {
                val wf = WaveformView(context).apply {
                    setBarColor(accent)
                    setPlaying(media.isPlaying)
                    layoutParams = LinearLayout.LayoutParams(dp(18), dp(16)).apply { marginStart = dp(10) }
                }
                belowLyricWaveform = wf
                row.addView(wf)
            }

            addView(row)
            updateBelowLyricText(media, animate = false)

            setOnClickListener {
                onInteraction?.invoke()
                SmartNowBarRuntime.mediaBridge?.openMediaApp()
                onAppOpened?.invoke(media.packageName)
            }
        }
    }

    private fun blendColors(c1: Int, c2: Int, ratio: Float): Int {
        val inv = 1f - ratio
        val r = (Color.red(c1) * inv + Color.red(c2) * ratio).toInt()
        val g = (Color.green(c1) * inv + Color.green(c2) * ratio).toInt()
        val b = (Color.blue(c1) * inv + Color.blue(c2) * ratio).toInt()
        return Color.rgb(r, g, b)
    }

    private fun formatTime(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        return String.format(Locale.US, "%d:%02d", totalSec / 60L, totalSec % 60L)
    }

    private fun formatAgo(diffMs: Long): String {
        val mins = (diffMs / 60_000L).coerceAtLeast(0L)
        return when {
            mins < 1L -> "Now"
            mins < 60L -> "${mins}m"
            else -> "${mins / 60L}h"
        }
    }
}

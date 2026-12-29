package dev.curtana.smartnowbar.overlay

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.animation.OvershootInterpolator
import androidx.core.content.ContextCompat
import dev.curtana.smartnowbar.core.ActivityCard
import dev.curtana.smartnowbar.core.AppInfoCache
import dev.curtana.smartnowbar.core.BluetoothSnapshot
import dev.curtana.smartnowbar.core.ChargingSnapshot
import dev.curtana.smartnowbar.core.CompactSlot
import dev.curtana.smartnowbar.core.CurrentAppSnapshot
import dev.curtana.smartnowbar.core.MediaSnapshot
import dev.curtana.smartnowbar.core.NotificationPeek
import dev.curtana.smartnowbar.core.NowBarConfig
import dev.curtana.smartnowbar.core.RecentAppEntry
import dev.curtana.smartnowbar.core.LrclibFetcher
import dev.curtana.smartnowbar.core.LyricLine
import dev.curtana.smartnowbar.core.SmartNowBarRuntime
import dev.curtana.smartnowbar.root.RootRecentAppsReader
import dev.curtana.smartnowbar.core.SystemToastEvent
import dev.curtana.smartnowbar.root.RootShell
import dev.curtana.smartnowbar.ui.SmartNowBarView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Renders the single unified Smart Now Bar over LineageOS 15 via TYPE_ACCESSIBILITY_OVERLAY:
 *  - Unlocked: compact pill right of the clock (clamped left of curtana's centered cutout).
 *  - Locked: compact bottom-centered Now Bar pill by default (never stuck fully open!).
 *    Tapping either pill expands the themed swipeable tab deck, which auto-closes back to
 *    the pill on timeout, outside tap, app launch, lock/unlock transition, or screen off.
 */
class NowBarAccessibilityService : AccessibilityService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var windowManager: WindowManager
    private lateinit var keyguardManager: KeyguardManager

    private var compactView: SmartNowBarView? = null
    private var expandedView: SmartNowBarView? = null
    private var compactAdded = false
    private var expandedAdded = false

    private var screenReceiverRegistered = false
    private var keyguardListenerRegistered = false
    private var isScreenOn = true
    private var isLocked = false
    private var isPeekOpen = false
    private var isShadeOpen = false
    private var isGameForeground = false
    private var isLandscape = false
    private var shadeProbeJob: Job? = null
    private var autoCycleJob: Job? = null
    private var lastShadeProbeMs = 0L
    private var lastSlotSignature: String = ""
    private var tickJob: Job? = null

    private var lastLyricTrackKey: String = ""
    private var lastRenderedCurrentApp: CurrentAppSnapshot? = null
    private var lastRenderedMedia: MediaSnapshot? = null
    private var lastRenderedBt: BluetoothSnapshot? = null
    private var lastBtTick: Any? = null
    private var poppedBtAddress: String? = null
    private var lastRenderedChg: ChargingSnapshot? = null
    private var lastRenderedActivities: List<ActivityCard> = emptyList()
    private var lastRenderedRecents: List<RecentAppEntry> = emptyList()
    private var lastRenderedPeek: NotificationPeek? = null
    private var lastRenderedSysEv: SystemToastEvent? = null
    private var lastRenderedTorch: Boolean = false
    private var lastRenderedArt: Bitmap? = null
    private var lastRenderedCfg: NowBarConfig? = null
    private var lastRenderedLocked: Boolean = false

    private val keyguardLockedListener = KeyguardManager.KeyguardLockedStateListener { locked ->
        mainHandler.post { handleLockStateChanged(locked) }
    }

    private val autoCloseRunnable = Runnable {
        val cfg = SmartNowBarRuntime.config.value
        val allowAutoClose = isPeekOpen && (!isLocked || !cfg.lockScreenExpandedByDefault)
        if (allowAutoClose) {
            SmartNowBarRuntime.logEvent("Auto-closed after ${cfg.autoCloseSeconds}s")
            closePeekAnimated()
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    isScreenOn = false
                    cancelAutoClose()
                    isPeekOpen = false
                    isShadeOpen = false
                    SmartNowBarRuntime.setScreenOn(false)
                    updateVisibilityAndParams(SmartNowBarRuntime.config.value)
                }
                Intent.ACTION_SCREEN_ON -> {
                    isScreenOn = true
                    isLocked = keyguardManager.isKeyguardLocked
                    isPeekOpen = false
                    isShadeOpen = false
                    cancelAutoClose()
                    SmartNowBarRuntime.setScreenOn(true)
                    val cfg = SmartNowBarRuntime.config.value
                    refreshCutoutBudget(cfg)
                    rerender(cfg)
                    updateVisibilityAndParams(cfg)
                }
                Intent.ACTION_USER_PRESENT -> {
                    handleLockStateChanged(false)
                }
            }
        }
    }

    private fun handleLockStateChanged(nowLocked: Boolean) {
        if (nowLocked == isLocked) return
        isLocked = nowLocked
        cancelAutoClose()
        isPeekOpen = false
        isShadeOpen = false
        val cfg = SmartNowBarRuntime.config.value
        refreshCutoutBudget(cfg)
        rerender(cfg)
        updateVisibilityAndParams(cfg)
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        windowManager = getSystemService(WindowManager::class.java)
        keyguardManager = getSystemService(KeyguardManager::class.java)

        val powerManager = getSystemService(PowerManager::class.java)
        isScreenOn = powerManager?.isInteractive ?: true
        isLocked = keyguardManager.isKeyguardLocked
        isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

        SmartNowBarRuntime.loadConfig(this)
        SmartNowBarRuntime.setScreenOn(isScreenOn)
        SmartNowBarRuntime.setOverlayConnected(true)

        buildViews()
        registerScreenReceiver()
        runCatching {
            keyguardManager.addKeyguardLockedStateListener(mainExecutor, keyguardLockedListener)
            keyguardListenerRegistered = true
        }
        refreshCutoutBudget(SmartNowBarRuntime.config.value)

        scope.launch {
            combine(
                SmartNowBarRuntime.engine.state,
                SmartNowBarRuntime.artwork,
                SmartNowBarRuntime.config,
                SmartNowBarRuntime.btArtworkTick
            ) { state, art, cfg, _ -> Triple(state, art, cfg) }
                .collect { (state, art, cfg) ->
                    val btTick = SmartNowBarRuntime.btArtworkTick.value
                    refreshCutoutBudget(cfg)
                    val showCountdown = isPeekOpen && (!isLocked || !cfg.lockScreenExpandedByDefault)
                    compactView?.render(state, art, cfg, showCountdownBar = false, isLockScreen = isLocked)

                    // Avoid tearing down expandedView mid-animation if user just swiped tabs inside it.
                    val skipExpandedRebuild = expandedView?.visibility == View.VISIBLE &&
                        expandedView?.matchesTabSelection(state, cfg) == true &&
                        state.currentApp == lastRenderedCurrentApp &&
                        state.media == lastRenderedMedia &&
                        state.bluetooth == lastRenderedBt &&
                        btTick == lastBtTick &&
                        state.charging == lastRenderedChg &&
                        state.activities == lastRenderedActivities &&
                        state.recentApps == lastRenderedRecents &&
                        state.activePeek == lastRenderedPeek &&
                        state.systemEvent == lastRenderedSysEv &&
                        state.torchOn == lastRenderedTorch &&
                        art === lastRenderedArt &&
                        cfg == lastRenderedCfg &&
                        isLocked == lastRenderedLocked

                    if (!skipExpandedRebuild) {
                        lastRenderedCurrentApp = state.currentApp
                        lastRenderedMedia = state.media
                        lastRenderedBt = state.bluetooth
                        lastBtTick = btTick
                        lastRenderedChg = state.charging
                        lastRenderedActivities = state.activities
                        lastRenderedRecents = state.recentApps
                        lastRenderedPeek = state.activePeek
                        lastRenderedSysEv = state.systemEvent
                        lastRenderedTorch = state.torchOn
                        lastRenderedArt = art
                        lastRenderedCfg = cfg
                        lastRenderedLocked = isLocked
                        expandedView?.render(state, art, cfg, showCountdownBar = showCountdown, isLockScreen = isLocked)
                        if (showCountdown) {
                            expandedView?.startAutoCloseBar(cfg.autoCloseSeconds * 1000L)
                        }
                    } else {
                        expandedView?.updateLiveTicks()
                    }
                    animateCompactIfChanged(compactView?.getCurrentCompactSlot())
                    updateVisibilityAndParams(cfg)

                    // Island-style pop-up when a new audio device connects.
                    val address = state.bluetooth?.address
                    if (address != poppedBtAddress) {
                        poppedBtAddress = address
                        if (address != null) {
                            SmartNowBarRuntime.engine.selectTab("bt:$address")
                            val allowAutoPop = !isPeekOpen && !isLandscape && !(isGameForeground && cfg.gameModeHideDuringPlay)
                            if (allowAutoPop) openPeekAnimated()
                        }
                    }
                }
        }

        startTickLoop()
        startShadeWatchLoop()
        startAutoCycleLoop()
    }

    private fun startTickLoop() {
        tickJob?.cancel()
        tickJob = scope.launch {
            while (isActive) {
                if (isScreenOn) {
                    val cfg = SmartNowBarRuntime.config.value
                    val curState = SmartNowBarRuntime.engine.state.value
                    val media = curState.media
                    val hasMedia = media?.isPlaying == true
                    val expandedVisible = isPeekOpen || (isLocked && cfg.lockScreenExpandedByDefault)

                    if (media == null || media.title.isBlank()) {
                        if (lastLyricTrackKey.isNotEmpty()) {
                            lastLyricTrackKey = ""
                            if (curState.lyric != null) {
                                SmartNowBarRuntime.engine.updateLyric(null)
                            }
                        }
                    } else {
                        val key = LrclibFetcher.trackKey(media.title, media.artist)
                        if (key != lastLyricTrackKey) {
                            lastLyricTrackKey = key
                            SmartNowBarRuntime.engine.updateLyric(null)
                        }
                        if (LrclibFetcher.shouldAttemptFetch(media.title, media.artist)) {
                            val reqTitle = media.title
                            val reqArtist = media.artist
                            val reqDur = media.durationMs
                            val reqPkg = media.packageName
                            scope.launch {
                                val loaded = LrclibFetcher.ensureLoaded(reqTitle, reqArtist, reqDur)
                                if (loaded) {
                                    val latest = SmartNowBarRuntime.engine.state.value.media
                                    if (latest != null && LrclibFetcher.trackKey(latest.title, latest.artist) == key) {
                                        val pair = LrclibFetcher.linesForPosition(latest.title, latest.artist, latest.estimatedPositionMs())
                                        if (pair != null) {
                                            SmartNowBarRuntime.engine.updateLyric(
                                                LyricLine(pair.first, reqPkg, System.currentTimeMillis(), pair.second)
                                            )
                                        }
                                    }
                                }
                            }
                        } else if (LrclibFetcher.isCurrentlyCached(media.title, media.artist)) {
                            val pair = LrclibFetcher.linesForPosition(media.title, media.artist, media.estimatedPositionMs())
                            if (pair != null && (pair.first != curState.lyric?.text || pair.second != curState.lyric?.nextText)) {
                                SmartNowBarRuntime.engine.updateLyric(
                                    LyricLine(pair.first, media.packageName, System.currentTimeMillis(), pair.second)
                                )
                            }
                        }
                    }

                    if (hasMedia || expandedVisible) {
                        compactView?.updateLiveTicks()
                        expandedView?.updateLiveTicks()
                    }
                    delay(if (hasMedia && expandedVisible) 600L else 1_000L)
                } else {
                    delay(2_500L)
                }
            }
        }
    }

    /**
     * Checks focused window via the persistent su shell to hide the overlay whenever
     * the notification shade or Quick Settings control panel holds window focus.
     * Uses mCurrentFocus / mFocusedWindow (more reliable than NotificationShade isVisible).
     */

    /**
     * Flows the compact pill smoothly across active background items (Music / BT / Charging /
     * Progress / Ongoing) unless the user just swiped manually or the expanded deck is open.
     */
    private fun startAutoCycleLoop() {
        autoCycleJob?.cancel()
        autoCycleJob = scope.launch {
            while (isActive) {
                val cfg = SmartNowBarRuntime.config.value
                val waitMs = cfg.autoCycleSeconds.coerceIn(2, 10) * 1000L
                delay(waitMs)
                if (!isScreenOn || !cfg.overlayEnabled || !cfg.autoCycleCompactPill || isPeekOpen) continue
                if ((isLandscape || (isGameForeground && cfg.gameModeHideDuringPlay)) && !isShadeOpen) continue
                val sinceSwipe = android.os.SystemClock.elapsedRealtime() - SmartNowBarRuntime.lastManualSwipeElapsedMs
                if (sinceSwipe < 12_000L) continue
                val state = SmartNowBarRuntime.engine.state.value
                if (SmartNowBarRuntime.engine.buildActiveTabs(state, cfg).size > 1) {
                    SmartNowBarRuntime.engine.cycleTab(cfg, 1)
                }
            }
        }
    }

    private fun startShadeWatchLoop() {
        shadeProbeJob?.cancel()
        shadeProbeJob = scope.launch {
            while (isActive) {
                val cfg = SmartNowBarRuntime.config.value
                val needsShadeWatch = cfg.hideWhenShadeOpen || isLandscape || (cfg.gameModeHideDuringPlay && isGameForeground)
                if (cfg.overlayEnabled && needsShadeWatch && isScreenOn && !isLocked &&
                    SmartNowBarRuntime.rootGranted.value == true
                ) {
                    probeShadeFocus()
                    delay(if (isShadeOpen) 250L else if (isLandscape) 400L else 650L)
                } else {
                    if (isShadeOpen && (isLocked || !needsShadeWatch || !isScreenOn)) {
                        applyShadeState(false)
                    }
                    delay(900L)
                }
            }
        }
    }

    private suspend fun probeShadeFocus() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastShadeProbeMs < 160L) return
        lastShadeProbeMs = now
        val cmd = if (isLandscape) {
            "dumpsys window displays | grep -E 'mCurrentFocus=|mFocusedWindow=|showingTransientTypes=|mShowingTransientTypes=|mTransientTypes='"
        } else {
            "dumpsys window displays | grep -m2 -E 'mCurrentFocus=|mFocusedWindow='"
        }
        val out = RootShell.exec(cmd, timeoutMs = 1_500L).getOrNull() ?: return
        val shadeFocused = out.lineSequence().any { line ->
            (line.contains("mCurrentFocus=") || line.contains("mFocusedWindow=")) && (
                line.contains("NotificationShade", ignoreCase = true) ||
                    line.contains("StatusBarExpanded", ignoreCase = true) ||
                    line.contains("QuickSettings", ignoreCase = true)
                )
        }
        val transientStatusPeek = isLandscape && out.lineSequence().any { line ->
            (line.contains("showingTransientTypes=", ignoreCase = true) ||
                line.contains("mShowingTransientTypes=", ignoreCase = true) ||
                line.contains("mTransientTypes=", ignoreCase = true)) &&
                line.contains("statusBars", ignoreCase = true)
        }
        applyShadeState(shadeFocused || transientStatusPeek)
    }

    private fun triggerImmediateShadeProbe() {
        val cfg = SmartNowBarRuntime.config.value
        val needsShadeWatch = cfg.hideWhenShadeOpen || isLandscape || (cfg.gameModeHideDuringPlay && isGameForeground)
        if (!cfg.overlayEnabled || !needsShadeWatch || !isScreenOn || isLocked) return
        if (SmartNowBarRuntime.rootGranted.value != true) return
        scope.launch { probeShadeFocus() }
    }

    private fun applyShadeState(open: Boolean) {
        if (open == isShadeOpen) return
        isShadeOpen = open
        if (isShadeOpen && !isGameForeground && !isLandscape) {
            cancelAutoClose()
            isPeekOpen = false
            expandedView?.stopAutoCloseBar()
        }
        if (!isShadeOpen && isLandscape && isPeekOpen) {
            cancelAutoClose()
            isPeekOpen = false
            expandedView?.stopAutoCloseBar()
        }
        val cfg = SmartNowBarRuntime.config.value
        refreshCutoutBudget(cfg)
        updateVisibilityAndParams(cfg)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val nowLocked = keyguardManager.isKeyguardLocked
        if (nowLocked != isLocked) {
            handleLockStateChanged(nowLocked)
        }

        val eventType = event?.eventType ?: return
        if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED
        ) {
            val pkg = event.packageName?.toString().orEmpty()
            val cfg = SmartNowBarRuntime.config.value
            val needsShadeWatch = cfg.hideWhenShadeOpen || isLandscape || (cfg.gameModeHideDuringPlay && isGameForeground)
            if (!isLocked && needsShadeWatch && pkg == "com.android.systemui") {
                val cls = event.className?.toString().orEmpty()
                val textJoined = event.text?.joinToString(" ").orEmpty()
                val looksLikeShade = textJoined.contains("notification shade", ignoreCase = true) ||
                    textJoined.contains("quick settings", ignoreCase = true) ||
                    cls.contains("NotificationShade", ignoreCase = true) ||
                    cls.contains("StatusBarExpanded", ignoreCase = true) ||
                    cls.contains("QuickSettings", ignoreCase = true)
                if (looksLikeShade) {
                    applyShadeState(true)
                }
                triggerImmediateShadeProbe()
            } else if (!isLocked && needsShadeWatch &&
                eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
                pkg.isNotBlank() && pkg != packageName && pkg != "android"
            ) {
                if (isShadeOpen && !isLandscape) {
                    applyShadeState(false)
                }
                triggerImmediateShadeProbe()
            }

            if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
                pkg.isNotBlank() && !AppInfoCache.shouldIgnoreForRecents(this, pkg)
            ) {
                val nowGame = AppInfoCache.isGameApp(this, pkg, cfg.customGamePackages)
                if (nowGame != isGameForeground) {
                    isGameForeground = nowGame
                    if (isGameForeground) {
                        cancelAutoClose()
                        isPeekOpen = false
                    }
                    refreshCutoutBudget(cfg)
                    updateVisibilityAndParams(cfg)
                }
                val prevPkg = SmartNowBarRuntime.engine.state.value.currentApp?.packageName
                if (pkg != prevPkg) {
                    SmartNowBarRuntime.recordAppOpened(this, pkg)
                }
            }
        }
    }

    override fun onInterrupt() = Unit

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        isLandscape = newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE
        val cfg = SmartNowBarRuntime.config.value
        refreshCutoutBudget(cfg)
        updateVisibilityAndParams(cfg)
    }

    override fun onDestroy() {
        cancelAutoClose()
        autoCycleJob?.cancel()
        shadeProbeJob?.cancel()
        tickJob?.cancel()
        scope.cancel()
        if (keyguardListenerRegistered) {
            runCatching { keyguardManager.removeKeyguardLockedStateListener(keyguardLockedListener) }
            keyguardListenerRegistered = false
        }
        if (screenReceiverRegistered) {
            runCatching { unregisterReceiver(screenReceiver) }
            screenReceiverRegistered = false
        }
        removeOverlays()
        SmartNowBarRuntime.setOverlayConnected(false)
        super.onDestroy()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildViews() {
        compactView = SmartNowBarView(
            context = this,
            mode = SmartNowBarView.Mode.COMPACT_STATUS_BAR,
            engine = SmartNowBarRuntime.engine,
            onCompactTap = {
                if (isPeekOpen) closePeekAnimated() else openPeekAnimated()
            },
            onCompactSwipe = { delta ->
                SmartNowBarRuntime.lastManualSwipeElapsedMs = android.os.SystemClock.elapsedRealtime()
                SmartNowBarRuntime.engine.cycleTab(SmartNowBarRuntime.config.value, delta)
            },
            onInteraction = { }
        )

        expandedView = SmartNowBarView(
            context = this,
            mode = SmartNowBarView.Mode.EXPANDED_LOCK_SCREEN,
            engine = SmartNowBarRuntime.engine,
            onCompactSwipe = { delta ->
                SmartNowBarRuntime.lastManualSwipeElapsedMs = android.os.SystemClock.elapsedRealtime()
                SmartNowBarRuntime.engine.cycleTab(SmartNowBarRuntime.config.value, delta)
            },
            onInteraction = {
                val cfg = SmartNowBarRuntime.config.value
                if (isPeekOpen && (!isLocked || !cfg.lockScreenExpandedByDefault)) {
                    scheduleAutoClose()
                }
            },
            onAppOpened = {
                if (isPeekOpen) closePeekAnimated()
            }
        ).apply {
            setOnTouchListener { _, motionEvent ->
                val cfg = SmartNowBarRuntime.config.value
                val canCollapse = isPeekOpen && (!isLocked || !cfg.lockScreenExpandedByDefault)
                if (motionEvent.action == MotionEvent.ACTION_OUTSIDE && canCollapse) {
                    SmartNowBarRuntime.logEvent("Auto-closed (tap outside)")
                    closePeekAnimated()
                    true
                } else {
                    if (canCollapse && motionEvent.action == MotionEvent.ACTION_DOWN) {
                        scheduleAutoClose()
                    }
                    false
                }
            }
        }

        val cfg = SmartNowBarRuntime.config.value
        runCatching {
            windowManager.addView(compactView, compactLayoutParams(cfg))
            compactAdded = true
        }
        runCatching {
            windowManager.addView(expandedView, expandedLayoutParams(cfg))
            expandedAdded = true
        }
    }

    private fun openPeekAnimated() {
        val cfg = SmartNowBarRuntime.config.value
        isPeekOpen = true
        scope.launch {
            val alive = RootRecentAppsReader.queryActiveRecentPackages()
            if (alive.isNotEmpty()) {
                SmartNowBarRuntime.pruneRecentApps(alive)
            }
        }
        rerender(cfg)
        updateVisibilityAndParams(cfg)
        expandedView?.let { v ->
            v.animate().cancel()
            v.alpha = 0f
            val targetW = if (v.width > 0) v.width.toFloat() else expandedLayoutParams(cfg).width.toFloat()
            v.pivotX = targetW / 2f
            v.pivotY = 0f
            v.scaleX = 0.45f
            v.scaleY = 0.25f
            v.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(420L)
                .setInterpolator(OvershootInterpolator(1.3f))
                .start()
        }
        if (!isLocked || !cfg.lockScreenExpandedByDefault) {
            scheduleAutoClose()
        }
    }

    private fun closePeekAnimated() {
        cancelAutoClose()
        isPeekOpen = false
        expandedView?.stopAutoCloseBar()
        val cfg = SmartNowBarRuntime.config.value
        val v = expandedView
        if (v == null || (isLocked && cfg.lockScreenExpandedByDefault)) {
            updateVisibilityAndParams(cfg)
            return
        }
        v.animate().cancel()
        v.animate()
            .alpha(0f)
            .scaleX(0.95f)
            .scaleY(0.93f)
            .setDuration(160L)
            .withEndAction {
                v.alpha = 1f
                v.scaleX = 1f
                v.scaleY = 1f
                if (!isPeekOpen) {
                    updateVisibilityAndParams(SmartNowBarRuntime.config.value)
                }
            }
            .start()
    }

    private fun scheduleAutoClose() {
        cancelAutoClose()
        val ms = SmartNowBarRuntime.config.value.autoCloseSeconds.coerceIn(3, 15) * 1000L
        mainHandler.postDelayed(autoCloseRunnable, ms)
        expandedView?.startAutoCloseBar(ms)
    }

    private fun cancelAutoClose() {
        mainHandler.removeCallbacks(autoCloseRunnable)
    }

    private fun animateCompactIfChanged(slot: CompactSlot?) {
        val sig = when (slot) {
            is CompactSlot.PeekNotification -> "peek:${slot.packageName}:${slot.title}"
            is CompactSlot.SystemEvent -> "sys:${slot.kind}:${slot.label}"
            is CompactSlot.Call -> "call:${slot.packageName}"
            is CompactSlot.Progress -> "prog:${slot.packageName}"
            is CompactSlot.Torch -> "torch:${slot.isOn}"
            is CompactSlot.Lyric -> "lyric:${slot.packageName}"
            is CompactSlot.Media -> "media:${slot.packageName}:${slot.title}"
            is CompactSlot.Activity -> "act:${slot.packageName}"
            is CompactSlot.Bluetooth -> "bt:${slot.name}"
            is CompactSlot.Charging -> "chg:${slot.percent}"
            is CompactSlot.CurrentApp -> "app:${slot.packageName}"
            CompactSlot.Hidden, null -> "hidden"
        }
        if (sig != lastSlotSignature) {
            lastSlotSignature = sig
            if (sig != "hidden") {
                compactView?.let { v ->
                    v.animate().cancel()
                    v.scaleX = 0.88f
                    v.scaleY = 0.88f
                    v.alpha = 0.72f
                    v.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .alpha(1f)
                        .setDuration(240L)
                        .setInterpolator(OvershootInterpolator(1.15f))
                        .start()
                }
            }
        }
    }

    private fun rerender(cfg: NowBarConfig) {
        val state = SmartNowBarRuntime.engine.state.value
        val art = SmartNowBarRuntime.artwork.value
        val showCountdown = isPeekOpen && (!isLocked || !cfg.lockScreenExpandedByDefault)
        lastRenderedMedia = state.media
        lastRenderedBt = state.bluetooth
        lastRenderedChg = state.charging
        lastRenderedActivities = state.activities
        lastRenderedRecents = state.recentApps
        lastRenderedPeek = state.activePeek
        lastRenderedSysEv = state.systemEvent
        lastRenderedTorch = state.torchOn
        lastRenderedArt = art
        lastRenderedCfg = cfg
        lastRenderedLocked = isLocked
        compactView?.render(state, art, cfg, showCountdownBar = false, isLockScreen = isLocked)
        expandedView?.render(state, art, cfg, showCountdownBar = showCountdown, isLockScreen = isLocked)
    }

    private fun compactLayoutParams(cfg: NowBarConfig): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            if (isLocked) {
                // Bottom-centered compact Now Bar pill on lock screen (expands only when tapped!)
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                x = 0
                y = dp(cfg.expandedBottomMarginDp)
            } else if ((isLandscape || (isGameForeground && cfg.gameModeHideDuringPlay)) && isShadeOpen) {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                x = 0
                y = dp(cfg.compactOffsetYDp + 2)
            } else {
                // Top-left beside clock up to center cutout on unlocked screen
                gravity = Gravity.TOP or Gravity.START
                x = dp(cfg.compactOffsetXDp)
                y = dp(cfg.compactOffsetYDp)
            }
        }

    private fun expandedLayoutParams(cfg: NowBarConfig): WindowManager.LayoutParams {
        val screenWidth = runCatching { windowManager.currentWindowMetrics.bounds.width() }
            .getOrDefault(resources.displayMetrics.widthPixels)
        val pct = cfg.expandedWidthPercent.coerceIn(50, 96) / 100f
        val rawWidth = (screenWidth * pct).toInt()
        val width = if (isLandscape) {
            minOf(rawWidth, dp(420)).coerceAtLeast(dp(240))
        } else {
            rawWidth.coerceAtLeast(dp(220))
        }
        val watchOutside = isPeekOpen && (!isLocked || !cfg.lockScreenExpandedByDefault)
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            if (watchOutside) WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH else 0

        return WindowManager.LayoutParams(
            width,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            if (isPeekOpen && !isLocked) {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                x = 0
                y = dp(cfg.compactOffsetYDp + cfg.compactHeightDp + 14)
            } else {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                x = 0
                y = dp(cfg.expandedBottomMarginDp)
            }
        }
    }

    private fun refreshCutoutBudget(cfg: NowBarConfig) {
        val metrics = runCatching { windowManager.currentWindowMetrics }.getOrNull() ?: return
        val bounds = metrics.bounds
        val screenW = bounds.width()
        isLandscape = bounds.width() > bounds.height()
        val showLandscapePeek = !isLocked && isLandscape && isShadeOpen
        val inGameShade = !isLocked && isGameForeground && cfg.gameModeHideDuringPlay && isShadeOpen
        val budget = when {
            isLocked -> {
                val maxPct = cfg.lockPillMaxWidthPercent.coerceIn(35, 85) / 100f
                (screenW * maxPct).toInt().coerceAtLeast(dp(130))
            }
            showLandscapePeek -> {
                (screenW * 0.44f).toInt().coerceAtLeast(dp(140))
            }
            inGameShade -> {
                (screenW * 0.56f).toInt().coerceAtLeast(dp(140))
            }
            else -> {
                val cutoutLeft = metrics.windowInsets.displayCutout?.boundingRects
                    ?.firstOrNull { it.top < dp(80) }
                    ?.left
                    ?: (screenW / 2)
                val offsetPx = dp(cfg.compactOffsetXDp)
                (cutoutLeft - offsetPx - dp(4)).coerceAtLeast(0)
            }
        }
        val hideForGame = !isLocked && isGameForeground && cfg.gameModeHideDuringPlay && !isShadeOpen
        val hideForShade = !isLocked && !isLandscape && !isGameForeground && cfg.hideWhenShadeOpen && isShadeOpen
        val hideForLandscape = !isLocked && isLandscape && !isShadeOpen
        SmartNowBarRuntime.engine.updateLayoutConstraints(
            shadeExpanded = hideForLandscape || hideForGame || hideForShade,
            availableWidthPx = budget
        )
    }

    private fun updateVisibilityAndParams(cfg: NowBarConfig) {
        val state = SmartNowBarRuntime.engine.state.value
        val hasCompactSlot = SmartNowBarRuntime.engine.selectCompactSlot(state, cfg) !is CompactSlot.Hidden
        val hasTabs = SmartNowBarRuntime.engine.buildActiveTabs(state, cfg).isNotEmpty()
        val hasRecentsUnlocked = !isLocked && SmartNowBarRuntime.engine.filteredRecentApps(state, cfg).isNotEmpty()
        val hasRecentsLocked = isLocked && cfg.showRecentsOnLockScreen && SmartNowBarRuntime.engine.filteredRecentApps(state, cfg).isNotEmpty()
        val hasExpandedContent = hasTabs || hasRecentsUnlocked || hasRecentsLocked

        val lockExpanded = isLocked && cfg.showOnLockScreen && (isPeekOpen || cfg.lockScreenExpandedByDefault)
        val unlockExpanded = !isLocked && isPeekOpen

        val showLandscapePeek = !isLocked && isLandscape && isShadeOpen
        val inGameShade = !isLocked && isGameForeground && cfg.gameModeHideDuringPlay && isShadeOpen
        val hideForGame = !isLocked && isGameForeground && cfg.gameModeHideDuringPlay && !isShadeOpen
        val hideForShade = !isLocked && !isLandscape && !isGameForeground && cfg.hideWhenShadeOpen && isShadeOpen
        val hideForLandscape = !isLocked && isLandscape && !isShadeOpen
        val showExpanded = cfg.overlayEnabled && isScreenOn && !hideForGame && !hideForShade && !hideForLandscape && hasExpandedContent && (lockExpanded || unlockExpanded)
        val showCompact = cfg.overlayEnabled && isScreenOn && (!isLandscape || showLandscapePeek) && !hideForGame && !hideForShade && hasCompactSlot && (
            when {
                isLocked -> cfg.showOnLockScreen && !showExpanded
                showLandscapePeek || inGameShade -> true
                else -> cfg.showCompactStatusBar
            }
        )

        compactView?.let { v ->
            v.visibility = if (showCompact) View.VISIBLE else View.GONE
            if (compactAdded) {
                runCatching { windowManager.updateViewLayout(v, compactLayoutParams(cfg)) }
            }
        }
        expandedView?.let { v ->
            v.visibility = if (showExpanded) View.VISIBLE else View.GONE
            if (expandedAdded) {
                runCatching { windowManager.updateViewLayout(v, expandedLayoutParams(cfg)) }
            }
        }
    }

    private fun registerScreenReceiver() {
        if (screenReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        ContextCompat.registerReceiver(this, screenReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        screenReceiverRegistered = true
    }

    private fun removeOverlays() {
        if (compactAdded) {
            runCatching { windowManager.removeViewImmediate(compactView) }
            compactAdded = false
        }
        if (expandedAdded) {
            runCatching { windowManager.removeViewImmediate(expandedView) }
            expandedAdded = false
        }
        compactView = null
        expandedView = null
    }
}

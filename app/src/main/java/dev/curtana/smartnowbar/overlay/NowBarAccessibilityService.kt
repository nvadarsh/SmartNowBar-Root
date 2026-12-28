package dev.curtana.smartnowbar.overlay

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.PowerManager
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import androidx.core.content.ContextCompat
import dev.curtana.smartnowbar.core.CompactSlot
import dev.curtana.smartnowbar.core.NowBarConfig
import dev.curtana.smartnowbar.core.SmartNowBarRuntime
import dev.curtana.smartnowbar.ui.SmartNowBarView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Renders the single Smart Now Bar in two synchronized contexts above SystemUI
 * using TYPE_ACCESSIBILITY_OVERLAY (zero SystemUI / LSPosed modifications):
 *  1) Compact capsule beside the clock, clamped before curtana's centered DisplayCutout.
 *  2) Expanded card anchored on the lock screen (or as a tap-to-peek panel while unlocked).
 */
class NowBarAccessibilityService : AccessibilityService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var windowManager: WindowManager
    private lateinit var keyguardManager: KeyguardManager

    private var compactView: SmartNowBarView? = null
    private var expandedView: SmartNowBarView? = null
    private var compactAdded = false
    private var expandedAdded = false

    private var screenReceiverRegistered = false
    private var isScreenOn = true
    private var isLocked = false
    private var isPeekOpen = false
    private var isLandscape = false

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    isScreenOn = false
                    isPeekOpen = false
                    SmartNowBarRuntime.setScreenOn(false)
                    updateVisibilityAndParams(SmartNowBarRuntime.config.value)
                }
                Intent.ACTION_SCREEN_ON -> {
                    isScreenOn = true
                    isLocked = keyguardManager.isKeyguardLocked
                    SmartNowBarRuntime.setScreenOn(true)
                    val cfg = SmartNowBarRuntime.config.value
                    refreshCutoutBudget(cfg)
                    compactView?.render(SmartNowBarRuntime.engine.state.value, SmartNowBarRuntime.artwork.value, cfg)
                    expandedView?.render(SmartNowBarRuntime.engine.state.value, SmartNowBarRuntime.artwork.value, cfg)
                    updateVisibilityAndParams(cfg)
                }
                Intent.ACTION_USER_PRESENT -> {
                    isLocked = false
                    isPeekOpen = false
                    updateVisibilityAndParams(SmartNowBarRuntime.config.value)
                }
            }
        }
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
        refreshCutoutBudget(SmartNowBarRuntime.config.value)

        scope.launch {
            combine(
                SmartNowBarRuntime.engine.state,
                SmartNowBarRuntime.artwork,
                SmartNowBarRuntime.config
            ) { state, art, cfg -> Triple(state, art, cfg) }
                .collect { (state, art, cfg) ->
                    refreshCutoutBudget(cfg)
                    compactView?.render(state, art, cfg)
                    expandedView?.render(state, art, cfg)
                    updateVisibilityAndParams(cfg)
                }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Window content retrieval is disabled; only re-sync lock state cheaply.
        val nowLocked = keyguardManager.isKeyguardLocked
        if (nowLocked != isLocked) {
            isLocked = nowLocked
            if (!isLocked) isPeekOpen = false
            updateVisibilityAndParams(SmartNowBarRuntime.config.value)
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
        scope.cancel()
        if (screenReceiverRegistered) {
            runCatching { unregisterReceiver(screenReceiver) }
            screenReceiverRegistered = false
        }
        removeOverlays()
        SmartNowBarRuntime.setOverlayConnected(false)
        super.onDestroy()
    }

    private fun buildViews() {
        compactView = SmartNowBarView(
            context = this,
            mode = SmartNowBarView.Mode.COMPACT_STATUS_BAR,
            engine = SmartNowBarRuntime.engine,
            onDismissAction = { act, name -> SmartNowBarRuntime.dispatchCardAction(act, name) },
            onCompactTap = {
                isPeekOpen = !isPeekOpen
                updateVisibilityAndParams(SmartNowBarRuntime.config.value)
            }
        )

        expandedView = SmartNowBarView(
            context = this,
            mode = SmartNowBarView.Mode.EXPANDED_LOCK_SCREEN,
            engine = SmartNowBarRuntime.engine,
            onDismissAction = { act, name -> SmartNowBarRuntime.dispatchCardAction(act, name) },
            onClosePeek = {
                isPeekOpen = false
                updateVisibilityAndParams(SmartNowBarRuntime.config.value)
            }
        )

        runCatching {
            windowManager.addView(compactView, compactLayoutParams(SmartNowBarRuntime.config.value))
            compactAdded = true
        }
        runCatching {
            windowManager.addView(expandedView, expandedLayoutParams(SmartNowBarRuntime.config.value))
            expandedAdded = true
        }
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
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            x = dp(cfg.compactOffsetXDp)
            y = dp(cfg.compactOffsetYDp)
        }

    private fun expandedLayoutParams(cfg: NowBarConfig): WindowManager.LayoutParams {
        val screenWidth = runCatching { windowManager.currentWindowMetrics.bounds.width() }
            .getOrDefault(resources.displayMetrics.widthPixels)
        val width = (screenWidth - dp(24)).coerceAtLeast(dp(240))
        return WindowManager.LayoutParams(
            width,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            if (isPeekOpen && !isLocked) {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = dp(cfg.compactOffsetYDp + cfg.compactHeightDp + 10)
            } else {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = dp(cfg.expandedBottomMarginDp)
            }
        }
    }

    private fun refreshCutoutBudget(cfg: NowBarConfig) {
        val metrics = runCatching { windowManager.currentWindowMetrics }.getOrNull() ?: return
        val screenW = metrics.bounds.width()
        val cutoutLeft = metrics.windowInsets.displayCutout?.boundingRects
            ?.firstOrNull { it.top < dp(80) }
            ?.left
            ?: (screenW / 2)
        val offsetPx = dp(cfg.compactOffsetXDp)
        val budget = (cutoutLeft - offsetPx - dp(6)).coerceAtLeast(0)
        SmartNowBarRuntime.engine.updateLayoutConstraints(
            shadeExpanded = isLandscape,
            availableWidthPx = budget
        )
    }

    private fun updateVisibilityAndParams(cfg: NowBarConfig) {
        val showCompact = cfg.overlayEnabled && cfg.showCompactStatusBar && isScreenOn && !isLandscape && !isLocked
        val showExpanded = cfg.overlayEnabled && isScreenOn && (
            (isLocked && cfg.showOnLockScreen) || (isPeekOpen && !isLocked)
        )

        val hasCompactSlot = SmartNowBarRuntime.engine.selectCompactSlot(
            SmartNowBarRuntime.engine.state.value
        ) !is CompactSlot.Hidden
        compactView?.let { v ->
            v.visibility = if (showCompact && hasCompactSlot) View.VISIBLE else View.GONE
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

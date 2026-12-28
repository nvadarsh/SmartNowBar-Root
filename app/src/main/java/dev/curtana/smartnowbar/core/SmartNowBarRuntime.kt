package dev.curtana.smartnowbar.core

import android.content.Context
import android.graphics.Bitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

object SmartNowBarRuntime {
    private const val PREFS_NAME = "smart_now_bar_prefs"
    private const val KEY_CURRENT_DIVISOR = "current_divisor_to_ma"
    private const val KEY_INVERT_SIGN = "invert_current_sign"

    private const val KEY_OVERLAY_ENABLED = "cfg_overlay_enabled"
    private const val KEY_SHOW_COMPACT = "cfg_show_compact"
    private const val KEY_SHOW_LOCKSCREEN = "cfg_show_lockscreen"
    private const val KEY_COMPACT_X_DP = "cfg_compact_x_dp"
    private const val KEY_COMPACT_Y_DP = "cfg_compact_y_dp"
    private const val KEY_COMPACT_H_DP = "cfg_compact_h_dp"
    private const val KEY_EXPANDED_BOTTOM_DP = "cfg_expanded_bottom_dp"
    private const val KEY_BG_COLOR = "cfg_bg_color"
    private const val KEY_ACCENT_COLOR = "cfg_accent_color"
    private const val KEY_BG_ALPHA = "cfg_bg_alpha"
    private const val KEY_CORNER_RADIUS = "cfg_corner_radius"
    private const val KEY_ENABLE_BLUR = "cfg_enable_blur"
    private const val KEY_USE_ROOT_SYSFS = "cfg_use_root_sysfs"
    private const val KEY_USE_ROOT_BT = "cfg_use_root_bt"
    private const val KEY_NATIVE_MEDIA_KEY = "cfg_native_media_key"
    private const val KEY_HIDE_NATIVE_MEDIA = "cfg_hide_native_media"

    val engine = SmartNowBarEngine()

    private val _artwork = MutableStateFlow<Bitmap?>(null)
    val artwork: StateFlow<Bitmap?> = _artwork.asStateFlow()

    private val _listenerConnected = MutableStateFlow(false)
    val listenerConnected: StateFlow<Boolean> = _listenerConnected.asStateFlow()

    private val _overlayConnected = MutableStateFlow(false)
    val overlayConnected: StateFlow<Boolean> = _overlayConnected.asStateFlow()

    private val _rootGranted = MutableStateFlow<Boolean?>(null)
    val rootGranted: StateFlow<Boolean?> = _rootGranted.asStateFlow()

    private val _screenOn = MutableStateFlow(true)
    val screenOn: StateFlow<Boolean> = _screenOn.asStateFlow()

    private val _lastActionLog = MutableStateFlow("No card action dispatched yet")
    val lastActionLog: StateFlow<String> = _lastActionLog.asStateFlow()

    private val _lastSysfsNote = MutableStateFlow("Sysfs reader idle")
    val lastSysfsNote: StateFlow<String> = _lastSysfsNote.asStateFlow()

    private val _calibration = MutableStateFlow(ChargingCalibration())
    val calibration: StateFlow<ChargingCalibration> = _calibration.asStateFlow()

    private val _config = MutableStateFlow(NowBarConfig())
    val config: StateFlow<NowBarConfig> = _config.asStateFlow()

    @Volatile
    var dispatcher: CardActionDispatcher? = null

    fun loadCalibration(context: Context): ChargingCalibration {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val divisor = prefs.getString(KEY_CURRENT_DIVISOR, "1000.0")?.toDoubleOrNull() ?: 1000.0
        val invert = prefs.getBoolean(KEY_INVERT_SIGN, false)
        return ChargingCalibration(divisor, invert).also { _calibration.value = it }
    }

    fun saveCalibration(context: Context, updated: ChargingCalibration) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_CURRENT_DIVISOR, updated.currentDivisorToMa.toString())
            .putBoolean(KEY_INVERT_SIGN, updated.invertSign)
            .apply()
        _calibration.value = updated
    }

    fun loadConfig(context: Context): NowBarConfig {
        val p = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val cfg = NowBarConfig(
            overlayEnabled = p.getBoolean(KEY_OVERLAY_ENABLED, true),
            showCompactStatusBar = p.getBoolean(KEY_SHOW_COMPACT, true),
            showOnLockScreen = p.getBoolean(KEY_SHOW_LOCKSCREEN, true),
            compactOffsetXDp = p.getInt(KEY_COMPACT_X_DP, 72),
            compactOffsetYDp = p.getInt(KEY_COMPACT_Y_DP, 4),
            compactHeightDp = p.getInt(KEY_COMPACT_H_DP, 26),
            expandedBottomMarginDp = p.getInt(KEY_EXPANDED_BOTTOM_DP, 36),
            bgColorHex = p.getString(KEY_BG_COLOR, "#141820") ?: "#141820",
            accentColorHex = p.getString(KEY_ACCENT_COLOR, "#7FB7FF") ?: "#7FB7FF",
            bgAlphaPercent = p.getInt(KEY_BG_ALPHA, 88),
            cornerRadiusDp = p.getInt(KEY_CORNER_RADIUS, 18),
            enableArtBlur = p.getBoolean(KEY_ENABLE_BLUR, true),
            useRootSysfs = p.getBoolean(KEY_USE_ROOT_SYSFS, true),
            useRootBtDumpsys = p.getBoolean(KEY_USE_ROOT_BT, true),
            nativeLockMediaKey = p.getString(KEY_NATIVE_MEDIA_KEY, "") ?: "",
            hideNativeLockMedia = p.getBoolean(KEY_HIDE_NATIVE_MEDIA, false)
        )
        _config.value = cfg
        return cfg
    }

    fun saveConfig(context: Context, updated: NowBarConfig) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_OVERLAY_ENABLED, updated.overlayEnabled)
            .putBoolean(KEY_SHOW_COMPACT, updated.showCompactStatusBar)
            .putBoolean(KEY_SHOW_LOCKSCREEN, updated.showOnLockScreen)
            .putInt(KEY_COMPACT_X_DP, updated.compactOffsetXDp)
            .putInt(KEY_COMPACT_Y_DP, updated.compactOffsetYDp)
            .putInt(KEY_COMPACT_H_DP, updated.compactHeightDp)
            .putInt(KEY_EXPANDED_BOTTOM_DP, updated.expandedBottomMarginDp)
            .putString(KEY_BG_COLOR, updated.bgColorHex)
            .putString(KEY_ACCENT_COLOR, updated.accentColorHex)
            .putInt(KEY_BG_ALPHA, updated.bgAlphaPercent)
            .putInt(KEY_CORNER_RADIUS, updated.cornerRadiusDp)
            .putBoolean(KEY_ENABLE_BLUR, updated.enableArtBlur)
            .putBoolean(KEY_USE_ROOT_SYSFS, updated.useRootSysfs)
            .putBoolean(KEY_USE_ROOT_BT, updated.useRootBtDumpsys)
            .putString(KEY_NATIVE_MEDIA_KEY, updated.nativeLockMediaKey)
            .putBoolean(KEY_HIDE_NATIVE_MEDIA, updated.hideNativeLockMedia)
            .apply()
        _config.value = updated
    }

    fun setArtwork(bitmap: Bitmap?) { _artwork.value = bitmap }
    fun setListenerConnected(connected: Boolean) { _listenerConnected.value = connected }
    fun setOverlayConnected(connected: Boolean) { _overlayConnected.value = connected }
    fun setRootGranted(granted: Boolean) { _rootGranted.value = granted }
    fun setScreenOn(on: Boolean) { _screenOn.value = on }
    fun setLastSysfsNote(note: String) { _lastSysfsNote.value = note }

    fun dispatchCardAction(action: CardDismissAction?, label: String): DispatchResult {
        val activeDispatcher = dispatcher
            ?: return DispatchResult.Failed("Notification service not connected").also {
                _lastActionLog.value = "$label -> Failed: ${it.reason}"
            }

        val result = activeDispatcher.dispatch(action)
        _lastActionLog.value = when (result) {
            DispatchResult.Dispatched -> "$label -> Dispatched (${action?.javaClass?.simpleName})"
            is DispatchResult.Failed -> "$label -> Failed: ${result.reason}"
        }
        return result
    }
}

package dev.curtana.smartnowbar.core

import android.app.PendingIntent
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

object SmartNowBarRuntime {
    private const val PREFS_NAME = "smart_now_bar_prefs"
    private const val KEY_CURRENT_DIVISOR = "current_divisor_to_ma"
    private const val KEY_INVERT_SIGN = "invert_current_sign"

    private const val KEY_THEME_PRESET = "cfg_theme_preset_v9"
    private const val KEY_COMPACT_FIXED_W = "cfg_compact_fixed_w_v9"
    private const val KEY_EXPANDED_W_PCT = "cfg_expanded_w_pct_v10"
    private const val KEY_OVERLAY_ENABLED = "cfg_overlay_enabled"
    private const val KEY_SHOW_COMPACT = "cfg_show_compact"
    private const val KEY_SHOW_LOCKSCREEN = "cfg_show_lockscreen"
    private const val KEY_LOCK_EXPANDED_DEFAULT = "cfg_lock_expanded_default_v5"
    private const val KEY_LOCK_SHOW_RECENTS = "cfg_lock_show_recents_v5"
    private const val KEY_HIDE_ON_SHADE = "cfg_hide_on_shade_v6"
    private const val KEY_SHOW_CURRENT_APP = "cfg_show_current_app_v7"
    private const val KEY_AUTO_CYCLE_PILL = "cfg_auto_cycle_pill_v7"
    private const val KEY_AUTO_CYCLE_SEC = "cfg_auto_cycle_sec_v7"
    private const val KEY_GAME_MODE_HIDE = "cfg_game_mode_hide_v7"
    private const val KEY_CUSTOM_GAMES = "cfg_custom_games_v7"
    private const val KEY_COMPACT_ICON_IDLE = "cfg_compact_icon_idle"
    private const val KEY_SHOW_RECENTS = "cfg_show_recents"
    private const val KEY_SHOW_APP_STATUS_MEM = "cfg_show_app_status_mem"
    private const val KEY_MAX_RECENTS = "cfg_max_recents"
    private const val KEY_AUTO_CLEAR_INACTIVE = "cfg_auto_clear_inactive"
    private const val KEY_BLACKLIST = "cfg_blacklist_pkgs"
    private const val KEY_AUTO_CLOSE_SEC = "cfg_auto_close_sec_v4"
    private const val KEY_SHOW_PEEK = "cfg_show_notif_peek"
    private const val KEY_SHOW_SYS_EVENTS = "cfg_show_sys_events"
    private const val KEY_SHOW_TORCH = "cfg_show_torch"
    private const val KEY_SHOW_WAVEFORM = "cfg_show_waveform"
    private const val KEY_GLOW_BORDER = "cfg_glow_border"
    private const val KEY_ENABLE_BLUR = "cfg_enable_blur_v9"
    private const val KEY_COMPACT_X_DP = "cfg_compact_x_dp"
    private const val KEY_COMPACT_Y_DP = "cfg_compact_y_dp"
    private const val KEY_COMPACT_H_DP = "cfg_compact_h_dp_v7"
    private const val KEY_LOCK_PILL_MAX_PCT = "cfg_lock_pill_max_pct_v7"
    private const val KEY_EXPANDED_BOTTOM_DP = "cfg_expanded_bottom_dp"
    private const val KEY_BG_COLOR = "cfg_bg_color_v9"
    private const val KEY_ACCENT_COLOR = "cfg_accent_color_v9"
    private const val KEY_BG_ALPHA = "cfg_bg_alpha_v9"
    private const val KEY_CORNER_RADIUS = "cfg_corner_radius_v9"
    private const val KEY_USE_ROOT_SYSFS = "cfg_use_root_sysfs"
    private const val KEY_USE_ROOT_BT = "cfg_use_root_bt"
    private const val KEY_USE_ROOT_MEM = "cfg_use_root_mem"
    private const val KEY_NATIVE_MEDIA_KEY = "cfg_native_media_key"
    private const val KEY_HIDE_NATIVE_MEDIA = "cfg_hide_native_media"

    val engine = SmartNowBarEngine()

    private val eventIdGen = AtomicLong(1L)
    private val recentHistory = ConcurrentHashMap<String, RecentAppEntry>()
    private val btArtCache = ConcurrentHashMap<String, Bitmap>()

    private val _artwork = MutableStateFlow<Bitmap?>(null)
    val artwork: StateFlow<Bitmap?> = _artwork.asStateFlow()

    private val _btArtworkTick = MutableStateFlow(0)
    val btArtworkTick: StateFlow<Int> = _btArtworkTick.asStateFlow()

    private val _listenerConnected = MutableStateFlow(false)
    val listenerConnected: StateFlow<Boolean> = _listenerConnected.asStateFlow()

    private val _overlayConnected = MutableStateFlow(false)
    val overlayConnected: StateFlow<Boolean> = _overlayConnected.asStateFlow()

    private val _rootGranted = MutableStateFlow<Boolean?>(null)
    val rootGranted: StateFlow<Boolean?> = _rootGranted.asStateFlow()

    private val _screenOn = MutableStateFlow(true)
    val screenOn: StateFlow<Boolean> = _screenOn.asStateFlow()

    private val _lastEventLog = MutableStateFlow("Ready — v15 aurora, karaoke lyrics & hardened BT metadata")
    val lastEventLog: StateFlow<String> = _lastEventLog.asStateFlow()

    private val _lastSysfsNote = MutableStateFlow("Sysfs reader idle")
    val lastSysfsNote: StateFlow<String> = _lastSysfsNote.asStateFlow()

    private val _calibration = MutableStateFlow(ChargingCalibration())
    val calibration: StateFlow<ChargingCalibration> = _calibration.asStateFlow()

    private val _config = MutableStateFlow(NowBarConfig())
    val config: StateFlow<NowBarConfig> = _config.asStateFlow()

    @Volatile
    var mediaBridge: MediaControlBridge? = null

    @Volatile
    var torchToggle: (() -> Unit)? = null

    @Volatile
    var lastManualSwipeElapsedMs: Long = 0L

    fun logEvent(msg: String) {
        _lastEventLog.value = msg
    }

    fun themePresetColors(preset: String): Pair<String, String> = when (preset) {
        "amoled" -> "#050608" to "#7FB7FF"
        "slate" -> "#141923" to "#93C5FD"
        "midnight" -> "#0A1324" to "#38BDF8"
        "bamboo" -> "#091611" to "#34D399"
        else -> "#050608" to "#7FB7FF"
    }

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
        val blacklist = p.getStringSet(KEY_BLACKLIST, emptySet())?.toSet() ?: emptySet()
        val preset = p.getString(KEY_THEME_PRESET, "amoled") ?: "amoled"
        val (defaultBg, defaultAcc) = themePresetColors(preset)
        val cfg = NowBarConfig(
            themePreset = preset,
            compactFixedWidthDp = p.getInt(KEY_COMPACT_FIXED_W, 148).coerceIn(104, 220),
            expandedWidthPercent = p.getInt(KEY_EXPANDED_W_PCT, 94).coerceIn(50, 96),
            overlayEnabled = p.getBoolean(KEY_OVERLAY_ENABLED, true),
            showCompactStatusBar = p.getBoolean(KEY_SHOW_COMPACT, true),
            showOnLockScreen = p.getBoolean(KEY_SHOW_LOCKSCREEN, true),
            lockScreenExpandedByDefault = p.getBoolean(KEY_LOCK_EXPANDED_DEFAULT, false),
            showRecentsOnLockScreen = p.getBoolean(KEY_LOCK_SHOW_RECENTS, false),
            hideWhenShadeOpen = p.getBoolean(KEY_HIDE_ON_SHADE, true),
            showCurrentAppInPill = p.getBoolean(KEY_SHOW_CURRENT_APP, false),
            autoCycleCompactPill = p.getBoolean(KEY_AUTO_CYCLE_PILL, true),
            autoCycleSeconds = p.getInt(KEY_AUTO_CYCLE_SEC, 4).coerceIn(2, 10),
            gameModeHideDuringPlay = p.getBoolean(KEY_GAME_MODE_HIDE, true),
            customGamePackages = p.getStringSet(KEY_CUSTOM_GAMES, emptySet())?.toSet() ?: emptySet(),
            compactIconOnlyIdle = p.getBoolean(KEY_COMPACT_ICON_IDLE, false),
            showRecentAppsRow = p.getBoolean(KEY_SHOW_RECENTS, true),
            showAppStatusAndMemory = p.getBoolean(KEY_SHOW_APP_STATUS_MEM, false),
            maxRecentApps = p.getInt(KEY_MAX_RECENTS, 6).coerceIn(3, 9),
            autoClearInactiveTasks = p.getBoolean(KEY_AUTO_CLEAR_INACTIVE, true),
            blacklistedPackages = blacklist,
            autoCloseSeconds = p.getInt(KEY_AUTO_CLOSE_SEC, 8).coerceIn(3, 15),
            showNotificationPeek = p.getBoolean(KEY_SHOW_PEEK, true),
            showSystemEvents = p.getBoolean(KEY_SHOW_SYS_EVENTS, true),
            showTorchIndicator = p.getBoolean(KEY_SHOW_TORCH, true),
            showMediaWaveform = p.getBoolean(KEY_SHOW_WAVEFORM, true),
            enableGlowBorder = p.getBoolean(KEY_GLOW_BORDER, true),
            enableArtBlur = p.getBoolean(KEY_ENABLE_BLUR, false),
            compactOffsetXDp = p.getInt(KEY_COMPACT_X_DP, 72),
            compactOffsetYDp = p.getInt(KEY_COMPACT_Y_DP, 4),
            compactHeightDp = p.getInt(KEY_COMPACT_H_DP, 30),
            lockPillMaxWidthPercent = p.getInt(KEY_LOCK_PILL_MAX_PCT, 56).coerceIn(35, 85),
            expandedBottomMarginDp = p.getInt(KEY_EXPANDED_BOTTOM_DP, 36),
            bgColorHex = p.getString(KEY_BG_COLOR, defaultBg) ?: defaultBg,
            accentColorHex = p.getString(KEY_ACCENT_COLOR, defaultAcc) ?: defaultAcc,
            bgAlphaPercent = p.getInt(KEY_BG_ALPHA, 100),
            cornerRadiusDp = p.getInt(KEY_CORNER_RADIUS, 20),
            useRootSysfs = p.getBoolean(KEY_USE_ROOT_SYSFS, true),
            useRootBtDumpsys = p.getBoolean(KEY_USE_ROOT_BT, true),
            useRootMemoryStats = p.getBoolean(KEY_USE_ROOT_MEM, false),
            nativeLockMediaKey = p.getString(KEY_NATIVE_MEDIA_KEY, "") ?: "",
            hideNativeLockMedia = p.getBoolean(KEY_HIDE_NATIVE_MEDIA, false)
        )
        _config.value = cfg
        return cfg
    }

    fun saveConfig(context: Context, updated: NowBarConfig) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_THEME_PRESET, updated.themePreset)
            .putInt(KEY_COMPACT_FIXED_W, updated.compactFixedWidthDp)
            .putInt(KEY_EXPANDED_W_PCT, updated.expandedWidthPercent)
            .putBoolean(KEY_OVERLAY_ENABLED, updated.overlayEnabled)
            .putBoolean(KEY_SHOW_COMPACT, updated.showCompactStatusBar)
            .putBoolean(KEY_SHOW_LOCKSCREEN, updated.showOnLockScreen)
            .putBoolean(KEY_LOCK_EXPANDED_DEFAULT, updated.lockScreenExpandedByDefault)
            .putBoolean(KEY_LOCK_SHOW_RECENTS, updated.showRecentsOnLockScreen)
            .putBoolean(KEY_HIDE_ON_SHADE, updated.hideWhenShadeOpen)
            .putBoolean(KEY_SHOW_CURRENT_APP, updated.showCurrentAppInPill)
            .putBoolean(KEY_AUTO_CYCLE_PILL, updated.autoCycleCompactPill)
            .putInt(KEY_AUTO_CYCLE_SEC, updated.autoCycleSeconds)
            .putBoolean(KEY_GAME_MODE_HIDE, updated.gameModeHideDuringPlay)
            .putStringSet(KEY_CUSTOM_GAMES, updated.customGamePackages.toSet())
            .putBoolean(KEY_COMPACT_ICON_IDLE, updated.compactIconOnlyIdle)
            .putBoolean(KEY_SHOW_RECENTS, updated.showRecentAppsRow)
            .putBoolean(KEY_SHOW_APP_STATUS_MEM, updated.showAppStatusAndMemory)
            .putInt(KEY_MAX_RECENTS, updated.maxRecentApps)
            .putBoolean(KEY_AUTO_CLEAR_INACTIVE, updated.autoClearInactiveTasks)
            .putStringSet(KEY_BLACKLIST, updated.blacklistedPackages.toSet())
            .putInt(KEY_AUTO_CLOSE_SEC, updated.autoCloseSeconds)
            .putBoolean(KEY_SHOW_PEEK, updated.showNotificationPeek)
            .putBoolean(KEY_SHOW_SYS_EVENTS, updated.showSystemEvents)
            .putBoolean(KEY_SHOW_TORCH, updated.showTorchIndicator)
            .putBoolean(KEY_SHOW_WAVEFORM, updated.showMediaWaveform)
            .putBoolean(KEY_GLOW_BORDER, updated.enableGlowBorder)
            .putBoolean(KEY_ENABLE_BLUR, updated.enableArtBlur)
            .putInt(KEY_COMPACT_X_DP, updated.compactOffsetXDp)
            .putInt(KEY_COMPACT_Y_DP, updated.compactOffsetYDp)
            .putInt(KEY_COMPACT_H_DP, updated.compactHeightDp)
            .putInt(KEY_LOCK_PILL_MAX_PCT, updated.lockPillMaxWidthPercent)
            .putInt(KEY_EXPANDED_BOTTOM_DP, updated.expandedBottomMarginDp)
            .putString(KEY_BG_COLOR, updated.bgColorHex)
            .putString(KEY_ACCENT_COLOR, updated.accentColorHex)
            .putInt(KEY_BG_ALPHA, updated.bgAlphaPercent)
            .putInt(KEY_CORNER_RADIUS, updated.cornerRadiusDp)
            .putBoolean(KEY_USE_ROOT_SYSFS, updated.useRootSysfs)
            .putBoolean(KEY_USE_ROOT_BT, updated.useRootBtDumpsys)
            .putBoolean(KEY_USE_ROOT_MEM, updated.useRootMemoryStats)
            .putString(KEY_NATIVE_MEDIA_KEY, updated.nativeLockMediaKey)
            .putBoolean(KEY_HIDE_NATIVE_MEDIA, updated.hideNativeLockMedia)
            .apply()
        _config.value = updated
    }

    private fun btArtDir(context: Context): File =
        File(context.filesDir, "bt_device_icon").apply { mkdirs() }

    private fun sanitizeMacKey(address: String): String =
        address.uppercase().replace(Regex("[^0-9A-F]"), "")

    fun saveBluetoothArtwork(context: Context, address: String, source: Bitmap): Boolean = runCatching {
        val key = sanitizeMacKey(address)
        if (key.isEmpty()) return false
        val scaled = Bitmap.createScaledBitmap(source, 256, 256, true)
        val out = File(btArtDir(context), "$key.png")
        FileOutputStream(out).use { fos ->
            scaled.compress(Bitmap.CompressFormat.PNG, 95, fos)
        }
        btArtCache[key] = scaled
        _btArtworkTick.value = _btArtworkTick.value + 1
        true
    }.getOrDefault(false)

    fun getBluetoothArtwork(context: Context, address: String?): Bitmap? {
        if (address.isNullOrBlank()) return null
        val key = sanitizeMacKey(address)
        btArtCache[key]?.let { return it }
        val file = File(btArtDir(context), "$key.png")
        if (!file.exists()) return null
        val decoded = runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull() ?: return null
        btArtCache[key] = decoded
        return decoded
    }

    fun clearBluetoothArtwork(context: Context, address: String) {
        val key = sanitizeMacKey(address)
        btArtCache.remove(key)
        runCatching { File(btArtDir(context), "$key.png").delete() }
        _btArtworkTick.value = _btArtworkTick.value + 1
    }

    fun recordAppOpened(context: Context, packageName: String) {
        if (!AppInfoCache.isRealLaunchableApp(context, packageName)) return
        val now = System.currentTimeMillis()
        val label = AppInfoCache.getLabel(context, packageName)
        engine.updateCurrentApp(CurrentAppSnapshot(packageName, label, now))

        val prev = recentHistory[packageName]
        recentHistory[packageName] = RecentAppEntry(
            packageName = packageName,
            label = label,
            lastActiveMs = now,
            isCurrent = true,
            unreadCount = prev?.unreadCount ?: 0,
            isPlayingMedia = prev?.isPlayingMedia ?: false,
            memoryMb = prev?.memoryMb
        )
        publishRecentsSnapshot()
    }

    fun removeRecentApp(packageName: String) {
        recentHistory.remove(packageName)
        if (engine.state.value.currentApp?.packageName == packageName) {
            engine.updateCurrentApp(null)
        }
        publishRecentsSnapshot()
    }

    fun clearRecentApps() {
        recentHistory.clear()
        publishRecentsSnapshot()
    }

    fun pruneRecentApps(alivePackages: Set<String>) {
        if (alivePackages.isEmpty()) return
        val currentPkg = engine.state.value.currentApp?.packageName
        var changed = false
        recentHistory.keys.toList().forEach { pkg ->
            if (pkg !in alivePackages && pkg != currentPkg) {
                recentHistory.remove(pkg)
                changed = true
            }
        }
        if (changed) publishRecentsSnapshot()
    }

    fun updateRecentMemoryMap(memMapMb: Map<String, Int>) {
        var changed = false
        recentHistory.keys.toList().forEach { pkg ->
            val mem = memMapMb[pkg]
            val prev = recentHistory[pkg]
            if (prev != null && prev.memoryMb != mem) {
                recentHistory[pkg] = prev.copy(memoryMb = mem)
                changed = true
            }
        }
        if (changed) publishRecentsSnapshot()
    }

    fun recentPackageNames(): List<String> = recentHistory.keys.toList()

    private fun publishRecentsSnapshot() {
        val list = recentHistory.values.sortedByDescending { it.lastActiveMs }.take(20)
        engine.updateRecentApps(list)
    }

    fun emitSystemEvent(kind: SystemEventKind, label: String, detail: String = "", accentHex: String = "#7FB7FF", durationMs: Long = 3_500L) {
        if (!_config.value.showSystemEvents) return
        val ev = SystemToastEvent(
            id = eventIdGen.incrementAndGet(),
            kind = kind,
            label = label,
            detail = detail,
            accentHex = accentHex,
            expiresAtMs = System.currentTimeMillis() + durationMs
        )
        engine.updateSystemEvent(ev)
        logEvent("Event: $label")
    }

    fun openPendingIntentOrApp(context: Context, intent: PendingIntent?, packageName: String) {
        val sent = if (intent != null) {
            runCatching {
                intent.send()
                true
            }.getOrDefault(false)
        } else false

        if (!sent && packageName.isNotBlank()) {
            AppInfoCache.launchApp(context, packageName)
            logEvent("Opened ${AppInfoCache.getLabel(context, packageName)}")
        } else if (sent) {
            logEvent("Opened ${AppInfoCache.getLabel(context, packageName)} activity")
        }
    }

    fun setArtwork(bitmap: Bitmap?) { _artwork.value = bitmap }
    fun setListenerConnected(connected: Boolean) { _listenerConnected.value = connected }
    fun setOverlayConnected(connected: Boolean) { _overlayConnected.value = connected }
    fun setRootGranted(granted: Boolean) { _rootGranted.value = granted }
    fun setScreenOn(on: Boolean) { _screenOn.value = on }
    fun setLastSysfsNote(note: String) { _lastSysfsNote.value = note }
}

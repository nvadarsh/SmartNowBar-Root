package dev.curtana.smartnowbar.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

class SmartNowBarEngine {
    companion object {
        const val TWO_HOURS_MS = 2L * 60L * 60L * 1000L
    }

    private val _state = MutableStateFlow(SmartNowBarState())
    val state: StateFlow<SmartNowBarState> = _state.asStateFlow()

    fun updateMedia(media: MediaSnapshot?) = _state.update { it.copy(media = media) }
    fun updateLyric(lyric: LyricLine?) = _state.update { it.copy(lyric = lyric) }
    fun updateSyncedLyrics(bundle: SyncedLyricsBundle?) = _state.update { it.copy(syncedLyrics = bundle) }
    fun updateBluetooth(bt: BluetoothSnapshot?) = _state.update { it.copy(bluetooth = bt) }
    fun updateCharging(charging: ChargingSnapshot?) = _state.update { it.copy(charging = charging) }
    fun updateCurrentApp(app: CurrentAppSnapshot?) = _state.update { prev ->
        if (prev.currentApp?.packageName == app?.packageName) prev
        else prev.copy(currentApp = app, selectedTabId = null)
    }
    fun updateRecentApps(apps: List<RecentAppEntry>) = _state.update { it.copy(recentApps = apps) }
    fun updateUnreadCounts(counts: Map<String, Int>) = _state.update { it.copy(unreadCounts = counts) }
    fun updateActivities(cards: List<ActivityCard>) = _state.update { it.copy(activities = cards) }
    fun updatePeek(peek: NotificationPeek?) = _state.update { it.copy(activePeek = peek) }
    fun updateSystemEvent(ev: SystemToastEvent?) = _state.update { it.copy(systemEvent = ev) }
    fun updateTorch(on: Boolean) = _state.update { it.copy(torchOn = on) }
    fun selectTab(tabId: String?) = _state.update { it.copy(selectedTabId = tabId) }

    fun updateLayoutConstraints(shadeExpanded: Boolean, availableWidthPx: Int) = _state.update {
        it.copy(shadeExpanded = shadeExpanded, availableWidthPx = availableWidthPx)
    }

    fun clearExpiredTransients(nowWallMs: Long = System.currentTimeMillis()) = _state.update { s ->
        val peek = s.activePeek?.takeIf { it.expiresAtMs > nowWallMs }
        val sys = s.systemEvent?.takeIf { it.expiresAtMs > nowWallMs }
        if (peek === s.activePeek && sys === s.systemEvent) s
        else s.copy(activePeek = peek, systemEvent = sys)
    }

    /**
     * Builds the ordered list of active swipeable tabs.
     * Both the compact pill swipe gesture and the expanded tab pager read this SAME list.
     */
    fun buildActiveTabs(
        snapshot: SmartNowBarState,
        cfg: NowBarConfig,
        nowWallMs: Long = System.currentTimeMillis()
    ): List<NowBarTab> {
        val tabs = ArrayList<NowBarTab>()

        val peek = snapshot.activePeek
        if (cfg.showNotificationPeek && peek != null && peek.expiresAtMs > nowWallMs) {
            tabs.add(NowBarTab.Peek(peek))
        }

        val sys = snapshot.systemEvent
        if (cfg.showSystemEvents && sys != null && sys.expiresAtMs > nowWallMs) {
            tabs.add(NowBarTab.SystemEv(sys))
        }

        // Priority ongoing calls come early
        sortedActivities(snapshot).filter { it.isCall }.forEach {
            tabs.add(NowBarTab.Activity(it))
        }

        // Foreground app tab takes priority over background media/BT/charging when enabled,
        // EXCEPT when the user is viewing the media player itself (then Music + Lyrics wins).
        val fgApp = snapshot.currentApp?.takeIf { it.packageName !in cfg.blacklistedPackages }
        val fgIsMediaApp = fgApp != null && fgApp.packageName == snapshot.media?.packageName
        if (cfg.showCurrentAppInPill && cfg.prioritizeCurrentAppInPill && fgApp != null && !fgIsMediaApp) {
            tabs.add(NowBarTab.CurrentApp(fgApp))
        }

        // Music tab
        snapshot.media?.let { media ->
            tabs.add(NowBarTab.Media(media, snapshot.lyric?.takeIf { it.text.isNotBlank() }))
        }

        // Bluetooth device tab (distinct blue theme!)
        snapshot.bluetooth?.let { bt ->
            tabs.add(NowBarTab.Bluetooth(bt))
        }

        // Charging telemetry tab (distinct emerald theme!)
        snapshot.charging?.takeIf { it.isPlugged }?.let { ch ->
            tabs.add(NowBarTab.Charging(ch))
        }

        // Torch tab (warm amber theme!)
        if (cfg.showTorchIndicator && snapshot.torchOn) {
            tabs.add(NowBarTab.Torch(true))
        }

        // Non-call ongoing progress & activity cards (indigo theme, capped at 3 tabs to keep swipe snappy)
        sortedActivities(snapshot)
            .filterNot { it.isCall }
            .take(3)
            .forEach { tabs.add(NowBarTab.Activity(it)) }

        // Current app fallback tab if nothing else is active
        if (tabs.isEmpty() && cfg.showCurrentAppInPill && fgApp != null) {
            tabs.add(NowBarTab.CurrentApp(fgApp))
        }

        return tabs
    }

    fun resolveSelectedTabIndex(
        tabs: List<NowBarTab>,
        snapshot: SmartNowBarState,
        nowWallMs: Long = System.currentTimeMillis()
    ): Int {
        if (tabs.isEmpty()) return 0
        // Transient notification peek / system toast temporarily takes focus at index 0.
        if (tabs.first() is NowBarTab.Peek && (tabs.first() as NowBarTab.Peek).peek.expiresAtMs > nowWallMs) {
            return 0
        }
        if (tabs.first() is NowBarTab.SystemEv && (tabs.first() as NowBarTab.SystemEv).event.expiresAtMs > nowWallMs) {
            return 0
        }
        val wanted = snapshot.selectedTabId ?: return 0
        val idx = tabs.indexOfFirst { it.tabId == wanted }
        return if (idx >= 0) idx else 0
    }

    fun cycleTab(cfg: NowBarConfig, delta: Int): Boolean {
        val snap = _state.value
        val tabs = buildActiveTabs(snap, cfg)
        if (tabs.size <= 1) return false
        val cur = resolveSelectedTabIndex(tabs, snap)
        val next = ((cur + delta) % tabs.size + tabs.size) % tabs.size
        _state.update { it.copy(selectedTabId = tabs[next].tabId) }
        return true
    }

    fun filteredRecentApps(
        snapshot: SmartNowBarState,
        cfg: NowBarConfig,
        nowWallMs: Long = System.currentTimeMillis()
    ): List<RecentAppEntry> {
        if (!cfg.showRecentAppsRow) return emptyList()
        return snapshot.recentApps
            .asSequence()
            .filterNot { it.packageName in cfg.blacklistedPackages }
            .filter { entry ->
                !cfg.autoClearInactiveTasks ||
                    entry.isCurrent ||
                    entry.isPlayingMedia ||
                    (nowWallMs - entry.lastActiveMs) <= TWO_HOURS_MS
            }
            .map { entry ->
                val unread = snapshot.unreadCounts[entry.packageName] ?: entry.unreadCount
                val playing = snapshot.media?.let { it.packageName == entry.packageName && it.isPlaying } ?: false
                entry.copy(
                    isCurrent = snapshot.currentApp?.packageName == entry.packageName,
                    unreadCount = unread,
                    isPlayingMedia = playing
                )
            }
            .sortedWith(
                compareByDescending<RecentAppEntry> { it.isCurrent }
                    .thenByDescending { it.isPlayingMedia }
                    .thenByDescending { it.lastActiveMs }
            )
            .take(cfg.maxRecentApps.coerceIn(1, 10))
            .toList()
    }

    fun sortedActivities(snapshot: SmartNowBarState): List<ActivityCard> =
        snapshot.activities.sortedByDescending { it.priority }

    fun hasExpandedContent(
        snapshot: SmartNowBarState,
        cfg: NowBarConfig,
        nowWallMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (buildActiveTabs(snapshot, cfg, nowWallMs).isNotEmpty()) return true
        if (filteredRecentApps(snapshot, cfg, nowWallMs).isNotEmpty()) return true
        return false
    }

    fun selectCompactSlot(
        snapshot: SmartNowBarState,
        cfg: NowBarConfig,
        nowWallMs: Long = System.currentTimeMillis()
    ): CompactSlot {
        if (snapshot.shadeExpanded || snapshot.availableWidthPx < snapshot.minReadableWidthPx) {
            return CompactSlot.Hidden
        }
        val tabs = buildActiveTabs(snapshot, cfg, nowWallMs)
        if (tabs.isEmpty()) return CompactSlot.Hidden
        val idx = resolveSelectedTabIndex(tabs, snapshot, nowWallMs)
        return tabToCompactSlot(tabs[idx])
    }

    fun tabToCompactSlot(tab: NowBarTab): CompactSlot = when (tab) {
        is NowBarTab.Peek -> CompactSlot.PeekNotification(tab.peek.packageName, tab.peek.title, tab.peek.text, tab.accentHex)
        is NowBarTab.SystemEv -> CompactSlot.SystemEvent(tab.event.kind, tab.event.label, tab.accentHex)
        is NowBarTab.Media -> {
            if (tab.media.isPlaying && tab.lyric != null && tab.lyric.text.isNotBlank()) {
                CompactSlot.Lyric(tab.media.packageName, tab.lyric.text)
            } else {
                CompactSlot.Media(tab.media.packageName, tab.media.title, tab.media.isPlaying)
            }
        }
        is NowBarTab.Bluetooth -> CompactSlot.Bluetooth(
            tab.bt.deviceName,
            tab.bt.batteryPercent,
            tab.bt.leftPercent,
            tab.bt.rightPercent
        )
        is NowBarTab.Charging -> CompactSlot.Charging(tab.charging.watts, tab.charging.percent)
        is NowBarTab.Torch -> CompactSlot.Torch(tab.isOn)
        is NowBarTab.Activity -> {
            val c = tab.card
            when {
                c.isCall -> CompactSlot.Call(c.packageName, c.title, c.chronometerBaseMs)
                c.indeterminate || (c.progressMax != null && c.progressMax > 0) -> {
                    val frac = if (!c.indeterminate && c.progressMax != null && c.progressMax > 0) {
                        ((c.progress ?: 0).toFloat() / c.progressMax.toFloat()).coerceIn(0f, 1f)
                    } else null
                    CompactSlot.Progress(c.packageName, c.title, frac, c.indeterminate)
                }
                else -> CompactSlot.Activity(c.packageName, c.title, c.chronometerBaseMs)
            }
        }
        is NowBarTab.CurrentApp -> CompactSlot.CurrentApp(tab.app.packageName, tab.app.label)
    }
}

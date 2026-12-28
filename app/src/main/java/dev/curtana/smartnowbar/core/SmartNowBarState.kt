package dev.curtana.smartnowbar.core

import android.app.PendingIntent
import android.media.session.PlaybackState
import android.os.SystemClock

data class MediaSnapshot(
    val packageName: String,
    val title: String,
    val artist: String,
    val isPlaying: Boolean,
    val playbackState: Int = PlaybackState.STATE_NONE,
    val durationMs: Long = 0L,
    val positionMs: Long = 0L,
    val playbackSpeed: Float = 1f,
    val lastPositionUpdateTimeMs: Long = SystemClock.elapsedRealtime(),
    val canSkipPrevious: Boolean = true,
    val canSkipNext: Boolean = true,
    val canSeek: Boolean = true,
    val hasArtwork: Boolean = false
) {
    fun estimatedPositionMs(nowElapsedMs: Long = SystemClock.elapsedRealtime()): Long {
        val base = positionMs.coerceAtLeast(0L)
        val raw = if (isPlaying && lastPositionUpdateTimeMs > 0L) {
            val delta = (nowElapsedMs - lastPositionUpdateTimeMs).coerceAtLeast(0L)
            base + (delta * playbackSpeed.coerceAtLeast(0.5f)).toLong()
        } else {
            base
        }
        return if (durationMs > 0L) raw.coerceIn(0L, durationMs) else raw
    }
}

data class LyricLine(
    val text: String,
    val sourcePackage: String,
    val timestampMs: Long
)

data class TimedLyricLine(
    val timeMs: Long,
    val text: String
)

data class SyncedLyricsBundle(
    val trackKey: String,
    val lines: List<TimedLyricLine>,
    val isSynced: Boolean,
    val source: String
) {
    fun findIndexAt(positionMs: Long): Int {
        if (lines.isEmpty()) return -1
        if (!isSynced) return 0
        var active = -1
        for (i in lines.indices) {
            if (positionMs >= lines[i].timeMs) {
                active = i
            } else {
                break
            }
        }
        return active
    }
}

data class BluetoothSnapshot(
    val deviceName: String,
    val address: String,
    val batteryPercent: Int?,
    val leftPercent: Int? = null,
    val rightPercent: Int? = null,
    val casePercent: Int? = null
)

data class ChargingSnapshot(
    val isPlugged: Boolean,
    val isCharging: Boolean,
    val percent: Int,
    val voltageV: Double,
    val currentMa: Double,
    val rawCurrentNow: Long,
    val watts: Double,
    val tempC: Double,
    val usbType: String? = null
)

data class CurrentAppSnapshot(
    val packageName: String,
    val label: String,
    val sinceMs: Long
)

data class RecentAppEntry(
    val packageName: String,
    val label: String,
    val lastActiveMs: Long,
    val isCurrent: Boolean = false,
    val unreadCount: Int = 0,
    val isPlayingMedia: Boolean = false,
    val memoryMb: Int? = null
)

data class NotificationPeek(
    val key: String,
    val packageName: String,
    val appLabel: String,
    val title: String,
    val text: String,
    val timestampMs: Long,
    val expiresAtMs: Long,
    val contentIntent: PendingIntent? = null
)

enum class SystemEventKind {
    CHARGING,
    BLUETOOTH,
    RINGER,
    DND,
    LOW_BATTERY,
    TORCH
}

data class SystemToastEvent(
    val id: Long,
    val kind: SystemEventKind,
    val label: String,
    val detail: String = "",
    val accentHex: String = "#7FB7FF",
    val expiresAtMs: Long
)

data class ActivityCard(
    val id: String,
    val packageName: String,
    val title: String,
    val subtitle: String,
    val isOngoing: Boolean,
    val isCall: Boolean = false,
    val progress: Int? = null,
    val progressMax: Int? = null,
    val indeterminate: Boolean = false,
    val chronometerBaseMs: Long? = null,
    val contentIntent: PendingIntent? = null,
    val priority: Int = 50
)

/** One swipeable page/tab inside the unified Smart Now Bar (each has its own theme & icon). */
sealed interface NowBarTab {
    val tabId: String
    val chipLabel: String
    val accentHex: String

    data class Peek(val peek: NotificationPeek) : NowBarTab {
        override val tabId = "peek:${peek.key}"
        override val chipLabel = peek.appLabel
        override val accentHex = "#22D3EE"
    }

    data class SystemEv(val event: SystemToastEvent) : NowBarTab {
        override val tabId = "sys:${event.id}"
        override val chipLabel = when (event.kind) {
            SystemEventKind.CHARGING -> "Power"
            SystemEventKind.BLUETOOTH -> "BT"
            SystemEventKind.RINGER -> "Sound"
            SystemEventKind.DND -> "DND"
            SystemEventKind.LOW_BATTERY -> "Battery"
            SystemEventKind.TORCH -> "Torch"
        }
        override val accentHex = event.accentHex
    }

    data class Media(val media: MediaSnapshot, val lyric: LyricLine?) : NowBarTab {
        override val tabId = "media"
        override val chipLabel = "Music"
        override val accentHex = "#F472B6"
    }

    data class Bluetooth(val bt: BluetoothSnapshot) : NowBarTab {
        override val tabId = "bt:${bt.address}"
        override val chipLabel = bt.deviceName.substringBefore(' ').ifBlank { "BT" }
        override val accentHex = "#38BDF8"
    }

    data class Charging(val charging: ChargingSnapshot) : NowBarTab {
        override val tabId = "charging"
        override val chipLabel = "${charging.percent}%"
        override val accentHex = "#34D399"
    }

    data class Activity(val card: ActivityCard) : NowBarTab {
        override val tabId = card.id
        override val chipLabel = card.title.take(10)
        override val accentHex = if (card.isCall) "#4ADE80" else "#818CF8"
    }

    data class Torch(val isOn: Boolean) : NowBarTab {
        override val tabId = "torch"
        override val chipLabel = "Torch"
        override val accentHex = "#FACC15"
    }

    data class CurrentApp(val app: CurrentAppSnapshot) : NowBarTab {
        override val tabId = "app:${app.packageName}"
        override val chipLabel = app.label.take(10)
        override val accentHex = "#94A3B8"
    }
}

data class NowBarConfig(
    val overlayEnabled: Boolean = true,
    val showCompactStatusBar: Boolean = true,
    val showOnLockScreen: Boolean = true,
    val lockScreenExpandedByDefault: Boolean = false,
    val showRecentsOnLockScreen: Boolean = false,
    val hideWhenShadeOpen: Boolean = true,
    val showCurrentAppInPill: Boolean = true,
    val prioritizeCurrentAppInPill: Boolean = true,
    val showLyricsStrip: Boolean = true,
    val autoFetchLyrics: Boolean = true,
    val autoCycleCompactPill: Boolean = true,
    val autoCycleSeconds: Int = 4,
    val gameModeHideDuringPlay: Boolean = true,
    val customGamePackages: Set<String> = emptySet(),
    val compactIconOnlyIdle: Boolean = false,
    val showRecentAppsRow: Boolean = true,
    val showAppStatusAndMemory: Boolean = true,
    val maxRecentApps: Int = 5,
    val autoClearInactiveTasks: Boolean = true,
    val blacklistedPackages: Set<String> = emptySet(),
    val autoCloseSeconds: Int = 8,
    val showNotificationPeek: Boolean = true,
    val showSystemEvents: Boolean = true,
    val showTorchIndicator: Boolean = true,
    val showMediaWaveform: Boolean = true,
    val enableGlowBorder: Boolean = true,
    val enableArtBlur: Boolean = true,
    val compactOffsetXDp: Int = 72,
    val compactOffsetYDp: Int = 4,
    val compactHeightDp: Int = 30,
    val lockPillMaxWidthPercent: Int = 56,
    val expandedBottomMarginDp: Int = 36,
    val bgColorHex: String = "#0F141F",
    val accentColorHex: String = "#7FB7FF",
    val bgAlphaPercent: Int = 97,
    val cornerRadiusDp: Int = 22,
    val useRootSysfs: Boolean = true,
    val useRootBtDumpsys: Boolean = true,
    val useRootMemoryStats: Boolean = true,
    val nativeLockMediaKey: String = "",
    val hideNativeLockMedia: Boolean = false
)

sealed interface CompactSlot {
    data object Hidden : CompactSlot
    data class PeekNotification(val packageName: String, val title: String, val subtitle: String, val accentHex: String) : CompactSlot
    data class SystemEvent(val kind: SystemEventKind, val label: String, val accentHex: String) : CompactSlot
    data class Call(val packageName: String, val label: String, val startElapsedMs: Long?) : CompactSlot
    data class Progress(val packageName: String, val label: String, val fraction: Float?, val indeterminate: Boolean) : CompactSlot
    data class Torch(val isOn: Boolean) : CompactSlot
    data class Lyric(val packageName: String, val text: String) : CompactSlot
    data class Media(val packageName: String, val title: String, val isPlaying: Boolean) : CompactSlot
    data class Activity(val packageName: String, val label: String, val chronometerBaseMs: Long?) : CompactSlot
    data class Bluetooth(val name: String, val batteryPercent: Int?, val leftPercent: Int?, val rightPercent: Int?) : CompactSlot
    data class Charging(val watts: Double, val percent: Int) : CompactSlot
    data class CurrentApp(val packageName: String, val label: String) : CompactSlot
}

data class SmartNowBarState(
    val media: MediaSnapshot? = null,
    val lyric: LyricLine? = null,
    val syncedLyrics: SyncedLyricsBundle? = null,
    val bluetooth: BluetoothSnapshot? = null,
    val charging: ChargingSnapshot? = null,
    val currentApp: CurrentAppSnapshot? = null,
    val recentApps: List<RecentAppEntry> = emptyList(),
    val unreadCounts: Map<String, Int> = emptyMap(),
    val activities: List<ActivityCard> = emptyList(),
    val activePeek: NotificationPeek? = null,
    val systemEvent: SystemToastEvent? = null,
    val torchOn: Boolean = false,
    val selectedTabId: String? = null,
    val shadeExpanded: Boolean = false,
    val availableWidthPx: Int = 360,
    val minReadableWidthPx: Int = 52
)

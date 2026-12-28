package dev.curtana.smartnowbar.core

import android.app.PendingIntent

data class MediaSnapshot(
    val packageName: String,
    val title: String,
    val artist: String,
    val isPlaying: Boolean,
    val durationMs: Long,
    val positionMs: Long,
    val hasArtwork: Boolean
)

data class LyricLine(
    val text: String,
    val sourcePackage: String,
    val timestampMs: Long
)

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

data class NowBarConfig(
    val overlayEnabled: Boolean = true,
    val showCompactStatusBar: Boolean = true,
    val showOnLockScreen: Boolean = true,
    val compactOffsetXDp: Int = 72,
    val compactOffsetYDp: Int = 4,
    val compactHeightDp: Int = 26,
    val expandedBottomMarginDp: Int = 36,
    val bgColorHex: String = "#141820",
    val accentColorHex: String = "#7FB7FF",
    val bgAlphaPercent: Int = 88,
    val cornerRadiusDp: Int = 18,
    val enableArtBlur: Boolean = true,
    val useRootSysfs: Boolean = true,
    val useRootBtDumpsys: Boolean = true,
    val nativeLockMediaKey: String = "",
    val hideNativeLockMedia: Boolean = false
)

sealed interface CardDismissAction {
    /** Fires an explicit app-provided cancel/stop PendingIntent (e.g., download or timer). */
    data class CancelIntent(val intent: PendingIntent, val label: String) : CardDismissAction

    /** Dismisses only the Android notification via NotificationListenerService.cancelNotification. */
    data class DismissNotification(val notificationKey: String) : CardDismissAction

    /** Stops/pauses the active media session without removing the app task. */
    data class StopMedia(val packageName: String) : CardDismissAction

    /** Hides a local-only transient badge inside SmartNowBarEngine without touching system state. */
    data class HideLocalCard(val localId: String) : CardDismissAction
}

data class ActivityCard(
    val id: String,
    val packageName: String,
    val title: String,
    val subtitle: String,
    val isOngoing: Boolean,
    val progress: Int?,
    val progressMax: Int?,
    val indeterminate: Boolean,
    val priority: Int,
    val dismissAction: CardDismissAction?
)

/** Single compact item shown right of the clock so curtana's center cutout is never overlapped. */
sealed interface CompactSlot {
    data object Hidden : CompactSlot
    data class Progress(val label: String, val fraction: Float?, val indeterminate: Boolean) : CompactSlot
    data class Lyric(val text: String) : CompactSlot
    data class Media(val title: String, val isPlaying: Boolean) : CompactSlot
    data class Bluetooth(val name: String, val batteryPercent: Int?) : CompactSlot
    data class Charging(val watts: Double, val percent: Int) : CompactSlot
    data class Activity(val label: String) : CompactSlot
}

data class SmartNowBarState(
    val media: MediaSnapshot? = null,
    val lyric: LyricLine? = null,
    val bluetooth: BluetoothSnapshot? = null,
    val charging: ChargingSnapshot? = null,
    val activities: List<ActivityCard> = emptyList(),
    val hiddenLocalIds: Set<String> = emptySet(),
    val shadeExpanded: Boolean = false,
    val availableWidthPx: Int = 360,
    val minReadableWidthPx: Int = 110
)

package dev.curtana.smartnowbar.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

class SmartNowBarEngine {
    private val _state = MutableStateFlow(SmartNowBarState())
    val state: StateFlow<SmartNowBarState> = _state.asStateFlow()

    fun updateMedia(media: MediaSnapshot?) = _state.update { it.copy(media = media) }
    fun updateLyric(lyric: LyricLine?) = _state.update { it.copy(lyric = lyric) }
    fun updateBluetooth(bt: BluetoothSnapshot?) = _state.update { it.copy(bluetooth = bt) }
    fun updateCharging(charging: ChargingSnapshot?) = _state.update { it.copy(charging = charging) }
    fun updateActivities(cards: List<ActivityCard>) = _state.update { it.copy(activities = cards) }

    fun updateLayoutConstraints(shadeExpanded: Boolean, availableWidthPx: Int) = _state.update {
        it.copy(shadeExpanded = shadeExpanded, availableWidthPx = availableWidthPx)
    }

    fun hideLocalCard(id: String) = _state.update {
        it.copy(hiddenLocalIds = it.hiddenLocalIds + id)
    }

    fun clearHiddenLocalCards() = _state.update {
        it.copy(hiddenLocalIds = emptySet())
    }

    fun visibleActivities(snapshot: SmartNowBarState): List<ActivityCard> =
        snapshot.activities
            .filterNot { it.id in snapshot.hiddenLocalIds }
            .sortedByDescending { it.priority }

    fun selectCompactSlot(snapshot: SmartNowBarState): CompactSlot {
        if (snapshot.shadeExpanded || snapshot.availableWidthPx < snapshot.minReadableWidthPx) {
            return CompactSlot.Hidden
        }

        val activeProgress = visibleActivities(snapshot).firstOrNull {
            it.indeterminate || (it.progress != null && it.progressMax != null && it.progressMax > 0)
        }
        if (activeProgress != null) {
            val fraction = if (
                !activeProgress.indeterminate &&
                activeProgress.progressMax != null &&
                activeProgress.progressMax > 0
            ) {
                (activeProgress.progress ?: 0).toFloat() / activeProgress.progressMax.toFloat()
            } else null
            return CompactSlot.Progress(
                label = activeProgress.title,
                fraction = fraction?.coerceIn(0f, 1f),
                indeterminate = activeProgress.indeterminate
            )
        }

        val topActivity = visibleActivities(snapshot).firstOrNull { it.isOngoing }
        if (topActivity != null) {
            return CompactSlot.Activity(topActivity.title)
        }

        val media = snapshot.media
        val lyric = snapshot.lyric
        if (media?.isPlaying == true && lyric != null && lyric.text.isNotBlank()) {
            return CompactSlot.Lyric(lyric.text)
        }
        if (media != null && media.isPlaying) {
            return CompactSlot.Media(media.title, isPlaying = true)
        }

        val bt = snapshot.bluetooth
        if (bt != null && "bt:${bt.address}" !in snapshot.hiddenLocalIds) {
            return CompactSlot.Bluetooth(bt.deviceName, bt.batteryPercent)
        }

        val ch = snapshot.charging
        if (ch != null && ch.isCharging && "chg:active" !in snapshot.hiddenLocalIds) {
            return CompactSlot.Charging(ch.watts, ch.percent)
        }

        return CompactSlot.Hidden
    }
}

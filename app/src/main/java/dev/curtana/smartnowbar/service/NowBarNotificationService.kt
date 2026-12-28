package dev.curtana.smartnowbar.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.content.ContextCompat
import dev.curtana.smartnowbar.core.ActivityCard
import dev.curtana.smartnowbar.core.BluetoothSnapshot
import dev.curtana.smartnowbar.core.BroadcastLyricSource
import dev.curtana.smartnowbar.core.CardActionDispatcher
import dev.curtana.smartnowbar.core.CardDismissAction
import dev.curtana.smartnowbar.core.ChargingMonitor
import dev.curtana.smartnowbar.core.MediaSnapshot
import dev.curtana.smartnowbar.core.SmartNowBarRuntime
import dev.curtana.smartnowbar.root.BluetoothDumpsysParser
import dev.curtana.smartnowbar.root.CurtanaSysfsReader
import dev.curtana.smartnowbar.root.RootShell
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.max

class NowBarNotificationService : NotificationListenerService() {

    private companion object {
        const val ACTION_BT_BATTERY_LEVEL = "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED"
        const val EXTRA_BT_BATTERY_LEVEL = "android.bluetooth.device.extra.BATTERY_LEVEL"
        const val ACTION_LYRIC_BRIDGE = "dev.curtana.smartnowbar.ACTION_LYRIC_UPDATE"
        const val MAX_ARTWORK_PX = 256
        const val SYSFS_POLL_MS = 1_500L
        const val BT_DUMPSYS_POLL_MS = 20_000L
        val CANCEL_KEYWORDS = listOf("cancel", "stop", "end")
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val lyricSource = BroadcastLyricSource(ACTION_LYRIC_BRIDGE)

    private var chargingMonitor: ChargingMonitor? = null
    private var mediaSessionManager: MediaSessionManager? = null
    private var activeController: MediaController? = null
    private var listenersRegistered = false
    private var activeMediaPackage: String? = null
    private var connectedBtAddress: String? = null
    private var connectedBtName: String? = null
    private var isPlugged = false

    private var sysfsJob: Job? = null
    private var btPollJob: Job? = null

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
        bindPrimaryMediaController(controllers.orEmpty())
    }

    private val mediaCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            pushMediaSnapshot(activeController)
        }

        override fun onPlaybackStateChanged(state: PlaybackState?) {
            pushMediaSnapshot(activeController)
            if (state?.state != PlaybackState.STATE_PLAYING) {
                SmartNowBarRuntime.engine.updateLyric(null)
            }
        }

        override fun onSessionDestroyed() {
            activeController = null
            activeMediaPackage = null
            SmartNowBarRuntime.engine.updateMedia(null)
            SmartNowBarRuntime.engine.updateLyric(null)
            SmartNowBarRuntime.setArtwork(null)
        }
    }

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                BluetoothDevice.ACTION_ACL_CONNECTED -> handleBluetoothEvent(intent, connected = true)
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> handleBluetoothEvent(intent, connected = false)
                ACTION_BT_BATTERY_LEVEL -> handleBluetoothBattery(intent)
                ACTION_LYRIC_BRIDGE -> lyricSource.fromIntent(intent)?.let {
                    SmartNowBarRuntime.engine.updateLyric(it)
                }
            }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        SmartNowBarRuntime.setListenerConnected(true)
        SmartNowBarRuntime.loadConfig(this)

        val initialCalibration = SmartNowBarRuntime.loadCalibration(this)
        chargingMonitor = ChargingMonitor(this) { snapshot ->
            isPlugged = snapshot.isPlugged
            if (!SmartNowBarRuntime.config.value.useRootSysfs || SmartNowBarRuntime.rootGranted.value != true) {
                SmartNowBarRuntime.engine.updateCharging(snapshot)
            } else if (!snapshot.isPlugged) {
                SmartNowBarRuntime.engine.updateCharging(snapshot)
            }
        }.apply {
            updateCalibration(initialCalibration)
            start()
        }

        serviceScope.launch {
            val hasRoot = RootShell.hasRoot()
            SmartNowBarRuntime.setRootGranted(hasRoot)
            startAdaptiveRootLoops()
        }

        serviceScope.launch {
            SmartNowBarRuntime.calibration.collectLatest { cal ->
                chargingMonitor?.let {
                    it.updateCalibration(cal)
                    it.stop()
                    it.start()
                }
            }
        }

        SmartNowBarRuntime.dispatcher = CardActionDispatcher(
            cancelNotification = { key -> cancelNotification(key) },
            stopMediaSession = { pkg -> stopMediaForPackage(pkg) },
            hideLocalCard = { id -> SmartNowBarRuntime.engine.hideLocalCard(id) }
        )

        registerSystemReceivers()
        attachMediaSessions()
        seedConnectedBluetoothFallback()
        refreshNotifications()
    }

    private fun startAdaptiveRootLoops() {
        // Sysfs charging loop: active ONLY when screen is on, plugged in, and root enabled.
        sysfsJob?.cancel()
        sysfsJob = serviceScope.launch {
            combine(
                SmartNowBarRuntime.config,
                SmartNowBarRuntime.screenOn,
                SmartNowBarRuntime.rootGranted
            ) { cfg, screen, root -> Triple(cfg.useRootSysfs, screen, root == true) }
                .collectLatest { (useSysfs, screenOn, hasRoot) ->
                    if (!useSysfs || !hasRoot) {
                        SmartNowBarRuntime.setLastSysfsNote(
                            if (!hasRoot) "Root unavailable (using BatteryManager)" else "Sysfs polling disabled"
                        )
                        return@collectLatest
                    }
                    if (!screenOn) {
                        SmartNowBarRuntime.setLastSysfsNote("Paused (screen off)")
                        return@collectLatest
                    }
                    while (isActive) {
                        if (isPlugged) {
                            CurtanaSysfsReader.read(SmartNowBarRuntime.calibration.value)
                                .onSuccess { details ->
                                    SmartNowBarRuntime.engine.updateCharging(details.snapshot)
                                    SmartNowBarRuntime.setLastSysfsNote(
                                        String.format(
                                            Locale.US,
                                            "usb=%s (%.2fV) · raw=%d",
                                            details.snapshot.usbType ?: "n/a",
                                            details.chargerVoltageV,
                                            details.snapshot.rawCurrentNow
                                        )
                                    )
                                }
                                .onFailure { err ->
                                    SmartNowBarRuntime.setLastSysfsNote("Sysfs error: ${err.message}")
                                }
                            delay(SYSFS_POLL_MS)
                        } else {
                            SmartNowBarRuntime.setLastSysfsNote("Idle (unplugged)")
                            delay(4_000L)
                        }
                    }
                }
        }

        // Bluetooth dumpsys fallback: runs slowly only while screen is on.
        btPollJob?.cancel()
        btPollJob = serviceScope.launch {
            combine(
                SmartNowBarRuntime.config,
                SmartNowBarRuntime.screenOn,
                SmartNowBarRuntime.rootGranted
            ) { cfg, screen, root -> Triple(cfg.useRootBtDumpsys, screen, root == true) }
                .collectLatest { (useBt, screenOn, hasRoot) ->
                    if (!useBt || !hasRoot || !screenOn) return@collectLatest
                    while (isActive) {
                        if (hasBluetoothConnect() && connectedBtAddress != null) {
                            refreshBluetoothViaDumpsys()
                        }
                        delay(BT_DUMPSYS_POLL_MS)
                    }
                }
        }
    }

    private fun refreshBluetoothViaDumpsys() {
        serviceScope.launch {
            val hint = BluetoothDumpsysParser.queryConnectedHint(connectedBtName, connectedBtAddress)
            if (hint != null) {
                val prev = SmartNowBarRuntime.engine.state.value.bluetooth?.takeIf { it.address == hint.address }
                SmartNowBarRuntime.engine.updateBluetooth(
                    hint.copy(
                        batteryPercent = hint.batteryPercent ?: prev?.batteryPercent,
                        leftPercent = hint.leftPercent ?: prev?.leftPercent,
                        rightPercent = hint.rightPercent ?: prev?.rightPercent,
                        casePercent = hint.casePercent ?: prev?.casePercent
                    )
                )
            }
        }
    }

    override fun onListenerDisconnected() {
        cleanup()
        SmartNowBarRuntime.setListenerConnected(false)
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        cleanup()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        refreshNotifications()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        refreshNotifications()
    }

    private fun registerSystemReceivers() {
        if (listenersRegistered) return
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(ACTION_BT_BATTERY_LEVEL)
            addAction(ACTION_LYRIC_BRIDGE)
        }
        ContextCompat.registerReceiver(this, systemReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
        listenersRegistered = true
    }

    private fun attachMediaSessions() {
        runCatching {
            val mgr = getSystemService(MediaSessionManager::class.java) ?: return
            mediaSessionManager = mgr
            val listenerComponent = ComponentName(this, NowBarNotificationService::class.java)
            mgr.addOnActiveSessionsChangedListener(sessionsListener, listenerComponent, mainHandler)
            bindPrimaryMediaController(mgr.getActiveSessions(listenerComponent))
        }
    }

    private fun bindPrimaryMediaController(controllers: List<MediaController>) {
        val chosen = controllers.firstOrNull {
            it.playbackState?.state == PlaybackState.STATE_PLAYING
        } ?: controllers.firstOrNull()

        if (chosen?.sessionToken == activeController?.sessionToken) {
            pushMediaSnapshot(activeController)
            return
        }

        activeController?.unregisterCallback(mediaCallback)
        activeController = chosen
        activeMediaPackage = chosen?.packageName

        if (chosen != null) {
            chosen.registerCallback(mediaCallback, mainHandler)
            pushMediaSnapshot(chosen)
        } else {
            SmartNowBarRuntime.engine.updateMedia(null)
            SmartNowBarRuntime.engine.updateLyric(null)
            SmartNowBarRuntime.setArtwork(null)
        }
    }

    private fun pushMediaSnapshot(controller: MediaController?) {
        if (controller == null) {
            SmartNowBarRuntime.engine.updateMedia(null)
            SmartNowBarRuntime.setArtwork(null)
            return
        }

        val meta = controller.metadata
        val state = controller.playbackState
        val title = meta?.getCharSequence(MediaMetadata.METADATA_KEY_TITLE)?.toString()?.trim().orEmpty()
        val artist = meta?.getCharSequence(MediaMetadata.METADATA_KEY_ARTIST)?.toString()?.trim().orEmpty()
        if (title.isEmpty() && artist.isEmpty()) {
            SmartNowBarRuntime.engine.updateMedia(null)
            SmartNowBarRuntime.setArtwork(null)
            return
        }

        val rawArt = meta?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        val scaledArt = rawArt?.let(::downscaleBitmap)
        SmartNowBarRuntime.setArtwork(scaledArt)

        SmartNowBarRuntime.engine.updateMedia(
            MediaSnapshot(
                packageName = controller.packageName,
                title = title.ifEmpty { controller.packageName },
                artist = artist,
                isPlaying = state?.state == PlaybackState.STATE_PLAYING,
                durationMs = meta?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.coerceAtLeast(0L) ?: 0L,
                positionMs = state?.position?.coerceAtLeast(0L) ?: 0L,
                hasArtwork = scaledArt != null
            )
        )
    }

    private fun downscaleBitmap(src: Bitmap): Bitmap {
        val longest = max(src.width, src.height)
        if (longest <= MAX_ARTWORK_PX) return src
        val ratio = MAX_ARTWORK_PX.toFloat() / longest.toFloat()
        val w = (src.width * ratio).toInt().coerceAtLeast(1)
        val h = (src.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, w, h, true)
    }

    private fun stopMediaForPackage(pkg: String) {
        val target = activeController?.takeIf { it.packageName == pkg }
            ?: runCatching {
                val component = ComponentName(this, NowBarNotificationService::class.java)
                mediaSessionManager?.getActiveSessions(component)?.firstOrNull { it.packageName == pkg }
            }.getOrNull()
        target?.transportControls?.stop()
    }

    private fun hasBluetoothConnect(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    private fun handleBluetoothEvent(intent: Intent, connected: Boolean) {
        if (!hasBluetoothConnect()) return
        val device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) ?: return
        val addr = device.address ?: return
        if (connected) {
            connectedBtAddress = addr
            connectedBtName = device.name ?: "Bluetooth Audio"
            val existing = SmartNowBarRuntime.engine.state.value.bluetooth
            SmartNowBarRuntime.engine.updateBluetooth(
                BluetoothSnapshot(
                    deviceName = connectedBtName ?: "Bluetooth Audio",
                    address = addr,
                    batteryPercent = existing?.takeIf { it.address == addr }?.batteryPercent,
                    leftPercent = existing?.takeIf { it.address == addr }?.leftPercent,
                    rightPercent = existing?.takeIf { it.address == addr }?.rightPercent,
                    casePercent = existing?.takeIf { it.address == addr }?.casePercent
                )
            )
            if (SmartNowBarRuntime.config.value.useRootBtDumpsys && SmartNowBarRuntime.rootGranted.value == true) {
                refreshBluetoothViaDumpsys()
            }
        } else if (connectedBtAddress == addr) {
            connectedBtAddress = null
            connectedBtName = null
            SmartNowBarRuntime.engine.updateBluetooth(null)
        }
    }

    @SuppressLint("MissingPermission")
    private fun handleBluetoothBattery(intent: Intent) {
        if (!hasBluetoothConnect()) return
        val device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) ?: return
        val level = intent.getIntExtra(EXTRA_BT_BATTERY_LEVEL, -1).takeIf { it in 0..100 }
        val addr = device.address ?: return
        connectedBtAddress = addr
        connectedBtName = device.name ?: "Bluetooth Device"
        SmartNowBarRuntime.engine.updateBluetooth(
            BluetoothSnapshot(
                deviceName = connectedBtName ?: "Bluetooth Device",
                address = addr,
                batteryPercent = level
            )
        )
        if (SmartNowBarRuntime.config.value.useRootBtDumpsys && SmartNowBarRuntime.rootGranted.value == true) {
            refreshBluetoothViaDumpsys()
        }
    }

    @SuppressLint("MissingPermission")
    private fun seedConnectedBluetoothFallback() {
        if (!hasBluetoothConnect()) return
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null || !adapter.isEnabled) {
            SmartNowBarRuntime.engine.updateBluetooth(null)
        }
    }

    private fun refreshNotifications() {
        val current = runCatching { activeNotifications }.getOrNull().orEmpty()
        val cards = current.mapNotNull(::mapToActivityCard)
        SmartNowBarRuntime.engine.updateActivities(cards)
    }

    private fun mapToActivityCard(sbn: StatusBarNotification): ActivityCard? {
        if (sbn.packageName == packageName) return null
        val n = sbn.notification ?: return null
        val extras = n.extras ?: return null
        if (sbn.packageName == activeMediaPackage && extras.containsKey(Notification.EXTRA_MEDIA_SESSION)) {
            return null
        }
        val isOngoing = (n.flags and Notification.FLAG_ONGOING_EVENT) != 0
        val hasProgress = extras.containsKey(Notification.EXTRA_PROGRESS_MAX) &&
            (extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0) > 0 ||
                extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false))

        if (!isOngoing && !hasProgress) return null

        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val subtitle = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        if (title.isEmpty() && !hasProgress) return null

        val progressMax = extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0).takeIf { hasProgress && it > 0 }
        val progress = extras.getInt(Notification.EXTRA_PROGRESS, 0).takeIf { progressMax != null }
        val indeterminate = hasProgress && extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false)

        val cancelAction = n.actions?.firstOrNull { act ->
            val label = act.title?.toString()?.lowercase(Locale.ROOT).orEmpty()
            act.actionIntent != null && CANCEL_KEYWORDS.any { kw -> label.contains(kw) }
        }

        val dismissAction: CardDismissAction? = when {
            cancelAction?.actionIntent != null -> CardDismissAction.CancelIntent(
                intent = cancelAction.actionIntent,
                label = cancelAction.title?.toString()?.ifBlank { "Cancel" } ?: "Cancel"
            )
            sbn.isClearable || isOngoing -> CardDismissAction.DismissNotification(sbn.key)
            else -> null
        }

        return ActivityCard(
            id = "notif:${sbn.key}",
            packageName = sbn.packageName,
            title = title.ifEmpty { sbn.packageName },
            subtitle = subtitle,
            isOngoing = isOngoing,
            progress = progress,
            progressMax = progressMax,
            indeterminate = indeterminate,
            priority = if (hasProgress) 100 else 50,
            dismissAction = dismissAction
        )
    }

    private fun cleanup() {
        sysfsJob?.cancel()
        btPollJob?.cancel()
        chargingMonitor?.stop()
        chargingMonitor = null
        activeController?.unregisterCallback(mediaCallback)
        activeController = null
        mediaSessionManager?.let { mgr ->
            runCatching { mgr.removeOnActiveSessionsChangedListener(sessionsListener) }
        }
        mediaSessionManager = null
        if (listenersRegistered) {
            runCatching { unregisterReceiver(systemReceiver) }
            listenersRegistered = false
        }
        SmartNowBarRuntime.dispatcher = null
    }
}

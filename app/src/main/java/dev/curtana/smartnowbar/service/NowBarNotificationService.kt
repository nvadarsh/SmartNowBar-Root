package dev.curtana.smartnowbar.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationManager
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.content.ContextCompat
import dev.curtana.smartnowbar.core.ActivityCard
import dev.curtana.smartnowbar.core.AppInfoCache
import dev.curtana.smartnowbar.core.BluetoothSnapshot
import dev.curtana.smartnowbar.core.BroadcastLyricSource
import dev.curtana.smartnowbar.core.ChargingMonitor
import dev.curtana.smartnowbar.core.LrclibLyricsFetcher
import dev.curtana.smartnowbar.core.LyricLine
import dev.curtana.smartnowbar.core.MediaControlBridge
import dev.curtana.smartnowbar.core.MediaSnapshot
import dev.curtana.smartnowbar.core.NotificationPeek
import dev.curtana.smartnowbar.core.SmartNowBarRuntime
import dev.curtana.smartnowbar.core.SystemEventKind
import dev.curtana.smartnowbar.root.BluetoothDumpsysParser
import dev.curtana.smartnowbar.root.CurtanaSysfsReader
import dev.curtana.smartnowbar.root.RootAutoSetup
import dev.curtana.smartnowbar.root.RootRecentAppsReader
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
import kotlin.math.max

class NowBarNotificationService : NotificationListenerService() {

    private companion object {
        const val ACTION_BT_BATTERY_LEVEL = "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED"
        const val EXTRA_BT_BATTERY_LEVEL = "android.bluetooth.device.extra.BATTERY_LEVEL"
        const val ACTION_LYRIC_BRIDGE = "dev.curtana.smartnowbar.ACTION_LYRIC_UPDATE"
        const val MAX_ARTWORK_PX = 256
        const val SYSFS_POLL_MS = 1_500L
        const val BT_DUMPSYS_POLL_MS = 10_000L
        const val MEM_POLL_MS = 12_000L
        const val PEEK_DURATION_MS = 4_200L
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
    private var memPollJob: Job? = null
    private var transientJob: Job? = null
    private var lyricFetchJob: Job? = null
    private var lyricSyncJob: Job? = null
    private var lastLyricTrackKey: String = ""
    private var lastBroadcastLyricMs: Long = 0L

    private var cameraManager: CameraManager? = null
    private var torchCameraId: String? = null
    private var torchCallbackRegistered = false
    private var initialRingerSkipped = false
    private var initialDndSkipped = false
    private val seenNotifKeys = HashSet<String>()

    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (cameraId == torchCameraId) {
                SmartNowBarRuntime.engine.updateTorch(enabled)
            }
        }
    }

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
            SmartNowBarRuntime.engine.updateSyncedLyrics(null)
            lastLyricTrackKey = ""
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
                    lastBroadcastLyricMs = System.currentTimeMillis()
                    SmartNowBarRuntime.engine.updateLyric(it)
                }
                AudioManager.RINGER_MODE_CHANGED_ACTION -> handleRingerChanged(intent)
                NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED -> handleDndChanged()
                Intent.ACTION_POWER_CONNECTED -> {
                    isPlugged = true
                    SmartNowBarRuntime.emitSystemEvent(
                        SystemEventKind.CHARGING,
                        "Charging Connected",
                        accentHex = "#4ADE80",
                        durationMs = 3_200L
                    )
                }
                Intent.ACTION_POWER_DISCONNECTED -> {
                    isPlugged = false
                    SmartNowBarRuntime.emitSystemEvent(
                        SystemEventKind.CHARGING,
                        "Charger Unplugged",
                        accentHex = "#94A3B8",
                        durationMs = 2_400L
                    )
                }
                Intent.ACTION_BATTERY_LOW -> {
                    val pct = SmartNowBarRuntime.engine.state.value.charging?.percent
                    SmartNowBarRuntime.emitSystemEvent(
                        SystemEventKind.LOW_BATTERY,
                        if (pct != null) "Low Battery · $pct%" else "Low Battery",
                        accentHex = "#FF6B6B",
                        durationMs = 4_500L
                    )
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
            if (!SmartNowBarRuntime.config.value.useRootSysfs || SmartNowBarRuntime.rootGranted.value != true || !snapshot.isPlugged) {
                SmartNowBarRuntime.engine.updateCharging(snapshot)
            }
        }.apply {
            updateCalibration(initialCalibration)
            start()
        }

        SmartNowBarRuntime.mediaBridge = object : MediaControlBridge {
            override fun skipPrevious() {
                val ctrl = activeController ?: findFallbackController() ?: return
                ctrl.transportControls.skipToPrevious()
                SmartNowBarRuntime.logEvent("Media: Previous track")
            }

            override fun togglePlayPause() {
                val ctrl = activeController ?: findFallbackController() ?: return
                val playing = ctrl.playbackState?.state == PlaybackState.STATE_PLAYING
                if (playing) {
                    ctrl.transportControls.pause()
                    SmartNowBarRuntime.logEvent("Media: Paused")
                } else {
                    ctrl.transportControls.play()
                    SmartNowBarRuntime.logEvent("Media: Playing")
                }
            }

            override fun skipNext() {
                val ctrl = activeController ?: findFallbackController() ?: return
                ctrl.transportControls.skipToNext()
                SmartNowBarRuntime.logEvent("Media: Skipped next track")
            }

            override fun seekTo(positionMs: Long) {
                val ctrl = activeController ?: findFallbackController() ?: return
                ctrl.transportControls.seekTo(positionMs.coerceAtLeast(0L))
            }

            override fun openMediaApp() {
                val ctrl = activeController ?: findFallbackController()
                val pkg = ctrl?.packageName ?: SmartNowBarRuntime.engine.state.value.media?.packageName ?: return
                SmartNowBarRuntime.openPendingIntentOrApp(this@NowBarNotificationService, ctrl?.sessionActivity, pkg)
            }
        }

        setupTorchMonitor()
        registerSystemReceivers()
        attachMediaSessions()
        seedConnectedBluetoothFallback()

        // Seed existing notifications so they do not burst peek popups on bind.
        runCatching { activeNotifications }.getOrNull().orEmpty().forEach { seenNotifKeys.add(it.key) }
        refreshNotifications()
        mainHandler.postDelayed({ refreshNotifications() }, 1_500L)

        serviceScope.launch {
            val hasRoot = RootShell.hasRoot()
            SmartNowBarRuntime.setRootGranted(hasRoot)
            if (hasRoot) {
                // Auto-grant BLUETOOTH_CONNECT so connected earbuds & icons work right away.
                if (!hasBluetoothConnect()) {
                    RootAutoSetup.grantRuntimePermission(packageName, Manifest.permission.BLUETOOTH_CONNECT)
                }
                if (SmartNowBarRuntime.config.value.useRootBtDumpsys) {
                    refreshBluetoothViaDumpsys()
                }
            }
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

        SmartNowBarRuntime.triggerBluetoothRefresh = {
            if (SmartNowBarRuntime.config.value.useRootBtDumpsys && SmartNowBarRuntime.rootGranted.value == true) {
                refreshBluetoothViaDumpsys()
            }
        }
        startTransientExpiryLoop()
        startLyricSyncLoop()
    }

    private fun setupTorchMonitor() {
        runCatching {
            val cm = getSystemService(CameraManager::class.java) ?: return
            cameraManager = cm
            torchCameraId = cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
            val camId = torchCameraId ?: return
            cm.registerTorchCallback(torchCallback, mainHandler)
            torchCallbackRegistered = true
            SmartNowBarRuntime.torchToggle = {
                runCatching {
                    val next = !SmartNowBarRuntime.engine.state.value.torchOn
                    cm.setTorchMode(camId, next)
                    SmartNowBarRuntime.logEvent(if (next) "Torch ON" else "Torch OFF")
                }
            }
        }
    }

    private fun startTransientExpiryLoop() {
        transientJob?.cancel()
        transientJob = serviceScope.launch {
            while (isActive) {
                val s = SmartNowBarRuntime.engine.state.value
                if (s.activePeek != null || s.systemEvent != null) {
                    SmartNowBarRuntime.engine.clearExpiredTransients()
                }
                delay(500L)
            }
        }
    }

    private fun startLyricSyncLoop() {
        lyricSyncJob?.cancel()
        lyricSyncJob = serviceScope.launch {
            while (isActive) {
                val cfg = SmartNowBarRuntime.config.value
                val state = SmartNowBarRuntime.engine.state.value
                val media = state.media
                val bundle = state.syncedLyrics
                val broadcastActive = (System.currentTimeMillis() - lastBroadcastLyricMs) < 10_000L

                if (cfg.autoFetchLyrics && media != null && media.isPlaying && bundle != null && bundle.isSynced && !broadcastActive) {
                    val idx = bundle.findIndexAt(media.estimatedPositionMs())
                    val text = if (idx in bundle.lines.indices) bundle.lines[idx].text else ""
                    val prevText = state.lyric?.text.orEmpty()
                    if (text != prevText) {
                        SmartNowBarRuntime.engine.updateLyric(
                            if (text.isNotBlank()) LyricLine(text, media.packageName, System.currentTimeMillis()) else null
                        )
                    }
                    delay(400L)
                } else {
                    delay(900L)
                }
            }
        }
    }

    private fun requestLyricsIfNeeded(pkg: String, title: String, artist: String, durationMs: Long) {
        if (!SmartNowBarRuntime.config.value.autoFetchLyrics || title.isBlank()) {
            SmartNowBarRuntime.engine.updateSyncedLyrics(null)
            return
        }
        val trackKey = LrclibLyricsFetcher.buildTrackKey(pkg, title, artist, durationMs)
        if (trackKey == lastLyricTrackKey) return
        lastLyricTrackKey = trackKey

        lyricFetchJob?.cancel()
        SmartNowBarRuntime.engine.updateSyncedLyrics(null)
        if ((System.currentTimeMillis() - lastBroadcastLyricMs) >= 10_000L) {
            SmartNowBarRuntime.engine.updateLyric(null)
        }
        lyricFetchJob = serviceScope.launch {
            val bundle = LrclibLyricsFetcher.fetchForTrack(trackKey, title, artist, durationMs)
            if (trackKey == lastLyricTrackKey) {
                SmartNowBarRuntime.engine.updateSyncedLyrics(bundle)
                if (bundle != null && bundle.isSynced) {
                    SmartNowBarRuntime.logEvent("Lyrics synced (${bundle.lines.size} lines): $title")
                }
            }
        }
    }

    private fun startAdaptiveRootLoops() {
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
                            if (!hasRoot) "Root unavailable (BatteryManager)" else "Sysfs polling disabled"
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
                                            java.util.Locale.US,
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
                        refreshBluetoothViaDumpsys()
                        delay(BT_DUMPSYS_POLL_MS)
                    }
                }
        }

        memPollJob?.cancel()
        memPollJob = serviceScope.launch {
            combine(
                SmartNowBarRuntime.config,
                SmartNowBarRuntime.screenOn,
                SmartNowBarRuntime.rootGranted
            ) { cfg, screen, root -> Triple(cfg.useRootMemoryStats && cfg.showRecentAppsRow && cfg.showAppStatusAndMemory, screen, root == true) }
                .collectLatest { (enabled, screenOn, hasRoot) ->
                    if (!enabled || !hasRoot || !screenOn) return@collectLatest
                    while (isActive) {
                        val targets = SmartNowBarRuntime.recentPackageNames().toSet()
                        if (targets.isNotEmpty()) {
                            val mem = RootRecentAppsReader.queryMemoryMbByPackage(targets)
                            SmartNowBarRuntime.updateRecentMemoryMap(mem)
                        }
                        delay(MEM_POLL_MS)
                    }
                }
        }
    }

    private fun refreshBluetoothViaDumpsys() {
        serviceScope.launch {
            val adapter = getSystemService(BluetoothManager::class.java)?.adapter
            if (adapter != null && !adapter.isEnabled) {
                connectedBtAddress = null
                connectedBtName = null
                SmartNowBarRuntime.engine.updateBluetooth(null)
                return@launch
            }
            val hint = BluetoothDumpsysParser.queryConnectedHint(connectedBtName, connectedBtAddress)
            if (hint != null) {
                connectedBtAddress = hint.address
                connectedBtName = hint.deviceName
                val prev = SmartNowBarRuntime.engine.state.value.bluetooth?.takeIf { it.address == hint.address }
                SmartNowBarRuntime.engine.updateBluetooth(
                    hint.copy(
                        batteryPercent = hint.batteryPercent ?: prev?.batteryPercent,
                        leftPercent = hint.leftPercent ?: prev?.leftPercent,
                        rightPercent = hint.rightPercent ?: prev?.rightPercent,
                        casePercent = hint.casePercent ?: prev?.casePercent
                    )
                )
            } else {
                // If dumpsys confirmed no active/connected device, clear stale chip.
                val prev = SmartNowBarRuntime.engine.state.value.bluetooth
                if (prev != null && connectedBtAddress == null) {
                    SmartNowBarRuntime.engine.updateBluetooth(null)
                }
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
        val isNew = seenNotifKeys.add(sbn.key)
        if (isNew && SmartNowBarRuntime.config.value.showNotificationPeek) {
            maybeEmitPeek(sbn)
        }
        refreshNotifications()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        seenNotifKeys.remove(sbn.key)
        refreshNotifications()
    }

    private fun maybeEmitPeek(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName) return
        if (sbn.packageName in SmartNowBarRuntime.config.value.blacklistedPackages) return
        val n = sbn.notification ?: return
        val isSummary = (n.flags and Notification.FLAG_GROUP_SUMMARY) != 0
        val isOngoing = (n.flags and Notification.FLAG_ONGOING_EVENT) != 0
        if (isSummary || isOngoing || !sbn.isClearable) return
        val extras = n.extras ?: return
        if (extras.containsKey(Notification.EXTRA_MEDIA_SESSION)) return

        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        if (title.isEmpty() && text.isEmpty()) return

        val now = System.currentTimeMillis()
        SmartNowBarRuntime.engine.updatePeek(
            NotificationPeek(
                key = sbn.key,
                packageName = sbn.packageName,
                appLabel = AppInfoCache.getLabel(this, sbn.packageName),
                title = title.ifEmpty { AppInfoCache.getLabel(this, sbn.packageName) },
                text = text,
                timestampMs = now,
                expiresAtMs = now + PEEK_DURATION_MS,
                contentIntent = n.contentIntent
            )
        )
    }

    private fun handleRingerChanged(intent: Intent) {
        if (!initialRingerSkipped) {
            initialRingerSkipped = true
            return
        }
        val mode = intent.getIntExtra(AudioManager.EXTRA_RINGER_MODE, -1)
        when (mode) {
            AudioManager.RINGER_MODE_NORMAL ->
                SmartNowBarRuntime.emitSystemEvent(SystemEventKind.RINGER, "Ring Mode", accentHex = "#7FB7FF", durationMs = 2_600L)
            AudioManager.RINGER_MODE_VIBRATE ->
                SmartNowBarRuntime.emitSystemEvent(SystemEventKind.RINGER, "Vibrate Mode", accentHex = "#FBBF24", durationMs = 2_600L)
            AudioManager.RINGER_MODE_SILENT ->
                SmartNowBarRuntime.emitSystemEvent(SystemEventKind.RINGER, "Silent Mode", accentHex = "#F87171", durationMs = 2_600L)
        }
    }

    private fun handleDndChanged() {
        if (!initialDndSkipped) {
            initialDndSkipped = true
            return
        }
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val filter = nm.currentInterruptionFilter
        if (filter == NotificationManager.INTERRUPTION_FILTER_ALL) {
            SmartNowBarRuntime.emitSystemEvent(SystemEventKind.DND, "DND Off", accentHex = "#94A3B8", durationMs = 2_400L)
        } else {
            SmartNowBarRuntime.emitSystemEvent(SystemEventKind.DND, "DND Active", accentHex = "#A78BFA", durationMs = 3_000L)
        }
    }

    private fun registerSystemReceivers() {
        if (listenersRegistered) return
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(ACTION_BT_BATTERY_LEVEL)
            addAction(ACTION_LYRIC_BRIDGE)
            addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
            addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(Intent.ACTION_BATTERY_LOW)
        }
        ContextCompat.registerReceiver(this, systemReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
        listenersRegistered = true
    }

    private fun findFallbackController(): MediaController? = runCatching {
        val component = ComponentName(this, NowBarNotificationService::class.java)
        val list = mediaSessionManager?.getActiveSessions(component).orEmpty()
        list.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: list.firstOrNull()
    }.getOrNull()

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
            SmartNowBarRuntime.engine.updateSyncedLyrics(null)
            lastLyricTrackKey = ""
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
        val title = meta?.getText(MediaMetadata.METADATA_KEY_TITLE)?.toString()?.trim().orEmpty()
        val artist = meta?.getText(MediaMetadata.METADATA_KEY_ARTIST)?.toString()?.trim().orEmpty()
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

        val actions = state?.actions ?: 0L
        val canPrev = actions == 0L || (actions and PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0L
        val canNext = actions == 0L || (actions and PlaybackState.ACTION_SKIP_TO_NEXT) != 0L
        val canSeek = actions == 0L || (actions and PlaybackState.ACTION_SEEK_TO) != 0L

        SmartNowBarRuntime.engine.updateMedia(
            MediaSnapshot(
                packageName = controller.packageName,
                title = title.ifEmpty { AppInfoCache.getLabel(this, controller.packageName) },
                artist = artist,
                isPlaying = state?.state == PlaybackState.STATE_PLAYING,
                playbackState = state?.state ?: PlaybackState.STATE_NONE,
                durationMs = meta?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.coerceAtLeast(0L) ?: 0L,
                positionMs = state?.position?.coerceAtLeast(0L) ?: 0L,
                playbackSpeed = state?.playbackSpeed ?: 1f,
                lastPositionUpdateTimeMs = state?.lastPositionUpdateTime?.takeIf { it > 0L } ?: SystemClock.elapsedRealtime(),
                canSkipPrevious = canPrev,
                canSkipNext = canNext,
                canSeek = canSeek,
                hasArtwork = scaledArt != null
            )
        )
        val durMs = meta?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.coerceAtLeast(0L) ?: 0L
        requestLyricsIfNeeded(controller.packageName, title, artist, durMs)
    }

    private fun downscaleBitmap(src: Bitmap): Bitmap {
        val longest = max(src.width, src.height)
        if (longest <= MAX_ARTWORK_PX) return src
        val ratio = MAX_ARTWORK_PX.toFloat() / longest.toFloat()
        val w = (src.width * ratio).toInt().coerceAtLeast(1)
        val h = (src.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, w, h, true)
    }

    private fun hasBluetoothConnect(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    private fun handleBluetoothEvent(intent: Intent, connected: Boolean) {
        if (!hasBluetoothConnect()) return
        val device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) ?: return
        val addr = device.address ?: return
        val devName = device.name ?: "Bluetooth Audio"
        if (connected) {
            connectedBtAddress = addr
            connectedBtName = devName
            val existing = SmartNowBarRuntime.engine.state.value.bluetooth
            SmartNowBarRuntime.engine.updateBluetooth(
                BluetoothSnapshot(
                    deviceName = devName,
                    address = addr,
                    batteryPercent = existing?.takeIf { it.address == addr }?.batteryPercent,
                    leftPercent = existing?.takeIf { it.address == addr }?.leftPercent,
                    rightPercent = existing?.takeIf { it.address == addr }?.rightPercent,
                    casePercent = existing?.takeIf { it.address == addr }?.casePercent
                )
            )
            SmartNowBarRuntime.emitSystemEvent(
                SystemEventKind.BLUETOOTH,
                "BT · $devName",
                accentHex = "#60A5FA",
                durationMs = 3_200L
            )
            if (SmartNowBarRuntime.config.value.useRootBtDumpsys && SmartNowBarRuntime.rootGranted.value == true) {
                refreshBluetoothViaDumpsys()
            }
        } else if (connectedBtAddress == addr) {
            connectedBtAddress = null
            connectedBtName = null
            SmartNowBarRuntime.engine.updateBluetooth(null)
            SmartNowBarRuntime.emitSystemEvent(
                SystemEventKind.BLUETOOTH,
                "BT Disconnected",
                accentHex = "#94A3B8",
                durationMs = 2_400L
            )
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
        val unread = HashMap<String, Int>()
        val cards = ArrayList<ActivityCard>()

        current.forEach { sbn ->
            if (sbn.packageName == packageName) return@forEach
            val n = sbn.notification ?: return@forEach
            if ((n.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return@forEach
            val extras = n.extras ?: return@forEach
            val isOngoing = (n.flags and Notification.FLAG_ONGOING_EVENT) != 0
            val isForeground = (n.flags and Notification.FLAG_FOREGROUND_SERVICE) != 0

            if (!isOngoing && !isForeground && sbn.isClearable && !extras.containsKey(Notification.EXTRA_MEDIA_SESSION)) {
                unread[sbn.packageName] = (unread[sbn.packageName] ?: 0) + 1
            }

            mapToActivityCard(sbn, n, extras)?.let { cards.add(it) }
        }

        SmartNowBarRuntime.engine.updateUnreadCounts(unread)
        SmartNowBarRuntime.engine.updateActivities(cards)
    }

    private fun mapToActivityCard(
        sbn: StatusBarNotification,
        n: Notification,
        extras: android.os.Bundle
    ): ActivityCard? {
        if (sbn.packageName == activeMediaPackage && extras.containsKey(Notification.EXTRA_MEDIA_SESSION)) {
            return null
        }

        val isOngoing = (n.flags and Notification.FLAG_ONGOING_EVENT) != 0
        val isForeground = (n.flags and Notification.FLAG_FOREGROUND_SERVICE) != 0
        val isCall = n.category == Notification.CATEGORY_CALL
        val usesChronometer = extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false)
        val isAlarmOrTimer = n.category == Notification.CATEGORY_ALARM || n.category == "stopwatch" || usesChronometer
        val hasProgress = extras.containsKey(Notification.EXTRA_PROGRESS_MAX) &&
            (extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0) > 0 ||
                extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false))

        if (!isOngoing && !isForeground && !isCall && !isAlarmOrTimer && !hasProgress) return null

        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val subtitle = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        if (title.isEmpty() && !hasProgress && !isCall) return null

        val progressMax = extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0).takeIf { hasProgress && it > 0 }
        val progress = extras.getInt(Notification.EXTRA_PROGRESS, 0).takeIf { progressMax != null }
        val indeterminate = hasProgress && extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false)

        val whenMs = n.`when`
        val chronoBaseMs = if (usesChronometer && whenMs > 0L) whenMs else null

        val priority = when {
            isCall -> 150
            hasProgress -> 120
            isAlarmOrTimer -> 100
            isForeground -> 70
            else -> 50
        }

        return ActivityCard(
            id = "notif:${sbn.key}",
            packageName = sbn.packageName,
            title = title.ifEmpty { AppInfoCache.getLabel(this, sbn.packageName) },
            subtitle = subtitle,
            isOngoing = isOngoing || isForeground || isCall || isAlarmOrTimer,
            isCall = isCall,
            progress = progress,
            progressMax = progressMax,
            indeterminate = indeterminate,
            chronometerBaseMs = chronoBaseMs,
            contentIntent = n.contentIntent,
            priority = priority
        )
    }

    private fun cleanup() {
        transientJob?.cancel()
        lyricFetchJob?.cancel()
        lyricSyncJob?.cancel()
        sysfsJob?.cancel()
        btPollJob?.cancel()
        memPollJob?.cancel()
        chargingMonitor?.stop()
        chargingMonitor = null
        activeController?.unregisterCallback(mediaCallback)
        activeController = null
        mediaSessionManager?.let { mgr ->
            runCatching { mgr.removeOnActiveSessionsChangedListener(sessionsListener) }
        }
        mediaSessionManager = null
        if (torchCallbackRegistered) {
            runCatching { cameraManager?.unregisterTorchCallback(torchCallback) }
            torchCallbackRegistered = false
        }
        if (listenersRegistered) {
            runCatching { unregisterReceiver(systemReceiver) }
            listenersRegistered = false
        }
        SmartNowBarRuntime.mediaBridge = null
        SmartNowBarRuntime.torchToggle = null
        SmartNowBarRuntime.triggerBluetoothRefresh = null
        RootShell.close()
    }
}

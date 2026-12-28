package dev.curtana.smartnowbar.ui

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import android.text.InputType
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import dev.curtana.smartnowbar.core.AppInfoCache
import dev.curtana.smartnowbar.core.NowBarConfig
import dev.curtana.smartnowbar.core.SmartNowBarRuntime
import dev.curtana.smartnowbar.overlay.NowBarAccessibilityService
import dev.curtana.smartnowbar.root.RootAutoSetup
import dev.curtana.smartnowbar.root.RootShell
import dev.curtana.smartnowbar.service.NowBarNotificationService
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private val btPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        refreshStatusLabels()
        if (granted) {
            setupMessageText.text = "BLUETOOTH_CONNECT granted — refreshing earbuds..."
            SmartNowBarRuntime.triggerBluetoothRefresh?.invoke()
            Toast.makeText(this, "Bluetooth permission granted", Toast.LENGTH_SHORT).show()
        } else {
            val permanentlyDenied = !shouldShowRequestPermissionRationale(Manifest.permission.BLUETOOTH_CONNECT)
            if (permanentlyDenied) {
                setupMessageText.text = "Android blocked the Bluetooth popup (denied twice). Opening App Permissions -> Nearby devices -> Allow."
                Toast.makeText(this, "Enable Nearby devices -> Allow", Toast.LENGTH_LONG).show()
                openAppPermissionsSettings()
            } else {
                setupMessageText.text = "Bluetooth permission was denied. Tap again or allow Nearby devices in App Info."
            }
        }
    }

    private lateinit var rootStatusText: TextView
    private lateinit var listenerStatusText: TextView
    private lateinit var overlayStatusText: TextView
    private lateinit var btStatusText: TextView
    private lateinit var sysfsStatusText: TextView
    private lateinit var setupMessageText: TextView
    private lateinit var diagnosticsText: TextView
    private lateinit var eventLogText: TextView
    private lateinit var blacklistSummaryText: TextView
    private lateinit var compactPreview: SmartNowBarView
    private lateinit var expandedPreview: SmartNowBarView

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        val currentCal = SmartNowBarRuntime.loadCalibration(this)
        val initialCfg = SmartNowBarRuntime.loadConfig(this)

        val root = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0D1016"))
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(28))
        }
        root.addView(content)
        setContentView(root)

        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        content.addView(header("Smart Now Bar · v4.2 Lyrics & App (Curtana)", 20f))
        content.addView(caption("Auto-flowing background pill, fixed BT auto-grant & media card height, foreground-only Recent Apps with close X, and Game Mode shade peek."))

        // --- Card 1: Root & Permissions ---
        val statusCard = card()
        rootStatusText = caption("Root: Checking...")
        listenerStatusText = caption("Notification Listener: Checking...")
        overlayStatusText = caption("Accessibility Overlay: Checking...")
        btStatusText = caption("BLUETOOTH_CONNECT: Checking...")
        setupMessageText = caption("")
        statusCard.addView(sectionTitle("1. Root & Permissions"))
        statusCard.addView(rootStatusText)
        statusCard.addView(listenerStatusText)
        statusCard.addView(overlayStatusText)
        statusCard.addView(btStatusText)
        statusCard.addView(setupMessageText)
        statusCard.addView(caption("Tip: Persistent root shell stops repeated su toasts. To hide even the 1st startup toast: Magisk → Superuser → Smart Now Bar → disable Notifications."))

        statusCard.addView(button("Auto-Enable Listener & Overlay via Root") {
            lifecycleScope.launch {
                val hasRoot = RootShell.hasRoot()
                SmartNowBarRuntime.setRootGranted(hasRoot)
                if (!hasRoot) {
                    setupMessageText.text = "Root denied. Grant su in Magisk or use manual settings below."
                    return@launch
                }
                val listenerComp = ComponentName(this@MainActivity, NowBarNotificationService::class.java).flattenToString()
                val accComp = ComponentName(this@MainActivity, NowBarAccessibilityService::class.java).flattenToString()
                val r1 = RootAutoSetup.enableNotificationListener(listenerComp)
                val r2 = RootAutoSetup.enableAccessibilityService(accComp)
                val r3 = RootAutoSetup.grantRuntimePermission(packageName, Manifest.permission.BLUETOOTH_CONNECT)
                refreshStatusLabels()
                setupMessageText.text = when {
                    r1.isSuccess && r2.isSuccess && r3.isSuccess -> "Enabled Listener, Accessibility Overlay & Bluetooth Connect."
                    else -> "Listener=${r1.exceptionOrNull()?.message ?: "OK"} | Overlay=${r2.exceptionOrNull()?.message ?: "OK"} | BT=${r3.exceptionOrNull()?.message ?: "OK"}"
                }
            }
        })
        statusCard.addView(button("Grant Bluetooth Connect Permission") {
            handleGrantBluetoothClick()
        })
        statusCard.addView(button("Manual: App Permissions (Nearby devices)") {
            openAppPermissionsSettings()
        })
        statusCard.addView(button("Manual: Notification Access Settings") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        })
        statusCard.addView(button("Manual: Accessibility Settings") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        content.addView(statusCard)

        // --- Card 2: Live Unified Preview ---
        val previewCard = card()
        previewCard.addView(sectionTitle("2. Live Unified Preview"))
        previewCard.addView(caption("Compact capsule (left of curtana center cutout):"))
        compactPreview = SmartNowBarView(
            context = this,
            mode = SmartNowBarView.Mode.COMPACT_STATUS_BAR,
            engine = SmartNowBarRuntime.engine,
            onCompactSwipe = { delta ->
                SmartNowBarRuntime.lastManualSwipeElapsedMs = android.os.SystemClock.elapsedRealtime()
                SmartNowBarRuntime.engine.cycleTab(SmartNowBarRuntime.config.value, delta)
            }
        )
        previewCard.addView(compactPreview, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6); bottomMargin = dp(12) })

        previewCard.addView(caption("Expanded panel preview (scroll carousel / test skip & seek):"))
        expandedPreview = SmartNowBarView(
            context = this,
            mode = SmartNowBarView.Mode.EXPANDED_LOCK_SCREEN,
            engine = SmartNowBarRuntime.engine
        )
        previewCard.addView(expandedPreview, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        content.addView(previewCard)

        // --- Card 3: Recent Apps Category (matches mockup) ---
        val recentCard = card(glow = true)
        recentCard.addView(sectionTitle("3. Recent Apps Category"))
        recentCard.addView(switchRow("Enable Recent Apps Row", initialCfg.showRecentAppsRow) {
            updateCfg { copy(showRecentAppsRow = it) }
        })
        recentCard.addView(switchRow("Show App Status / Memory Info", initialCfg.showAppStatusAndMemory) {
            updateCfg { copy(showAppStatusAndMemory = it) }
        })
        recentCard.addView(sliderRow("Max Recent Apps Shown", initialCfg.maxRecentApps, 3, 10) {
            updateCfg { copy(maxRecentApps = it) }
        })
        recentCard.addView(switchRow("Auto-clear inactive tasks (>2h)", initialCfg.autoClearInactiveTasks) {
            updateCfg { copy(autoClearInactiveTasks = it) }
        })
        recentCard.addView(switchRow("Show Current Opened App in Pill", initialCfg.showCurrentAppInPill) {
            updateCfg { copy(showCurrentAppInPill = it) }
        })
        recentCard.addView(switchRow("Prioritize Active App Over BG Music", initialCfg.prioritizeCurrentAppInPill) {
            updateCfg { copy(prioritizeCurrentAppInPill = it) }
        })
        blacklistSummaryText = caption(blacklistLabel(initialCfg.blacklistedPackages.size))
        recentCard.addView(blacklistSummaryText)
        recentCard.addView(button("Manage App Blacklist / Filter") {
            openBlacklistDialog()
        })
        recentCard.addView(button("Clear Recent Apps List") {
            SmartNowBarRuntime.clearRecentApps()
        })
        recentCard.addView(caption("Only apps you actually open appear here (no random background apps). Each tile has a small × button to close it; activity/media tabs auto-close."))
        content.addView(recentCard)

        // --- Card 4: Dynamic Island Features & Auto-Close ---
        val islandCard = card()
        islandCard.addView(sectionTitle("4. Auto-Flow, Game Mode & Dynamic Island"))
        islandCard.addView(switchRow("Auto-Flow Pill Between Active Items", initialCfg.autoCycleCompactPill) {
            updateCfg { copy(autoCycleCompactPill = it) }
        })
        islandCard.addView(sliderRow("Auto-Flow Interval (seconds)", initialCfg.autoCycleSeconds, 2, 10) {
            updateCfg { copy(autoCycleSeconds = it) }
        })
        islandCard.addView(switchRow("Game Mode: Show Only When Shade Opens", initialCfg.gameModeHideDuringPlay) {
            updateCfg { copy(gameModeHideDuringPlay = it) }
        })
        islandCard.addView(button("Manage Custom Games List") {
            openCustomGamesDialog()
        })
        islandCard.addView(sliderRow("Auto-Close Timeout (seconds)", initialCfg.autoCloseSeconds, 3, 15) {
            updateCfg { copy(autoCloseSeconds = it) }
        })
        islandCard.addView(switchRow("New Notification Peek Popups", initialCfg.showNotificationPeek) {
            updateCfg { copy(showNotificationPeek = it) }
        })
        islandCard.addView(switchRow("System Flashes (Ringer / DND / BT / Batt)", initialCfg.showSystemEvents) {
            updateCfg { copy(showSystemEvents = it) }
        })
        islandCard.addView(switchRow("Flashlight / Torch Indicator & Toggle", initialCfg.showTorchIndicator) {
            updateCfg { copy(showTorchIndicator = it) }
        })
        islandCard.addView(switchRow("Live Media Waveform Animation", initialCfg.showMediaWaveform) {
            updateCfg { copy(showMediaWaveform = it) }
        })
        islandCard.addView(switchRow("Animated Lyrics + Thumbnail Strip Below", initialCfg.showLyricsStrip) {
            updateCfg { copy(showLyricsStrip = it) }
        })
        islandCard.addView(switchRow("Auto-Fetch Synced Lyrics (LRCLIB)", initialCfg.autoFetchLyrics) {
            updateCfg { copy(autoFetchLyrics = it) }
        })
        islandCard.addView(switchRow("Icon-Only Pill When Showing Current App", initialCfg.compactIconOnlyIdle) {
            updateCfg { copy(compactIconOnlyIdle = it) }
        })
        content.addView(islandCard)

        // --- Card 5: Layout, Blur & Colors ---
        val styleCard = card()
        styleCard.addView(sectionTitle("5. Layout, Blur & Colors"))
        styleCard.addView(switchRow("Enable Overlay Master Switch", initialCfg.overlayEnabled) {
            updateCfg { copy(overlayEnabled = it) }
        })
        styleCard.addView(switchRow("Show Compact Bar Right of Clock", initialCfg.showCompactStatusBar) {
            updateCfg { copy(showCompactStatusBar = it) }
        })
        styleCard.addView(switchRow("Show Now Bar Pill on Lock Screen", initialCfg.showOnLockScreen) {
            updateCfg { copy(showOnLockScreen = it) }
        })
        styleCard.addView(switchRow("Keep Lock Screen Expanded (Off = Pill Only)", initialCfg.lockScreenExpandedByDefault) {
            updateCfg { copy(lockScreenExpandedByDefault = it) }
        })
        styleCard.addView(switchRow("Show Recent Apps on Lock Screen", initialCfg.showRecentsOnLockScreen) {
            updateCfg { copy(showRecentsOnLockScreen = it) }
        })
        styleCard.addView(switchRow("Hide Bar When Notification Shade / QS Opens", initialCfg.hideWhenShadeOpen) {
            updateCfg { copy(hideWhenShadeOpen = it) }
        })
        styleCard.addView(switchRow("Accent Glow Border", initialCfg.enableGlowBorder) {
            updateCfg { copy(enableGlowBorder = it) }
        })
        styleCard.addView(switchRow("Hardware Blurred Artwork Backdrop", initialCfg.enableArtBlur) {
            updateCfg { copy(enableArtBlur = it) }
        })
        styleCard.addView(sliderRow("Clock X Offset (dp)", initialCfg.compactOffsetXDp, 20, 160) {
            updateCfg { copy(compactOffsetXDp = it) }
        })
        styleCard.addView(sliderRow("Status-Bar Top Y Offset (dp)", initialCfg.compactOffsetYDp, 0, 24) {
            updateCfg { copy(compactOffsetYDp = it) }
        })
        styleCard.addView(sliderRow("Compact Capsule Height (dp)", initialCfg.compactHeightDp, 22, 40) {
            updateCfg { copy(compactHeightDp = it) }
        })
        styleCard.addView(sliderRow("Lock Pill Max Width (%)", initialCfg.lockPillMaxWidthPercent, 35, 85) {
            updateCfg { copy(lockPillMaxWidthPercent = it) }
        })
        styleCard.addView(sliderRow("Lock-Screen Bottom Margin (dp)", initialCfg.expandedBottomMarginDp, 12, 160) {
            updateCfg { copy(expandedBottomMarginDp = it) }
        })
        styleCard.addView(sliderRow("Background Opacity (%)", initialCfg.bgAlphaPercent, 75, 100) {
            updateCfg { copy(bgAlphaPercent = it) }
        })
        styleCard.addView(sliderRow("Corner Radius (dp)", initialCfg.cornerRadiusDp, 10, 28) {
            updateCfg { copy(cornerRadiusDp = it) }
        })

        val accentInput = EditText(this).apply {
            setText(initialCfg.accentColorHex)
            hint = "#7FB7FF"
            setTextColor(Color.parseColor("#EEF2F7"))
            setHintTextColor(Color.parseColor("#6B778D"))
            inputType = InputType.TYPE_CLASS_TEXT
        }
        val bgInput = EditText(this).apply {
            setText(initialCfg.bgColorHex)
            hint = "#0F141F"
            setTextColor(Color.parseColor("#EEF2F7"))
            setHintTextColor(Color.parseColor("#6B778D"))
            inputType = InputType.TYPE_CLASS_TEXT
        }
        styleCard.addView(caption("Accent Hex (e.g. #7FB7FF or #4ADE80):"))
        styleCard.addView(accentInput)
        styleCard.addView(caption("Background Hex (e.g. #141923 or #0A0D12):"))
        styleCard.addView(bgInput)
        styleCard.addView(button("Apply Colors") {
            val acc = accentInput.text.toString().trim().ifEmpty { "#7FB7FF" }
            val bg = bgInput.text.toString().trim().ifEmpty { "#0F141F" }
            updateCfg { copy(accentColorHex = acc, bgColorHex = bg) }
        })
        content.addView(styleCard)

        // --- Card 6: Root Polling, Calibration & Native Media ---
        val rootCard = card()
        rootCard.addView(sectionTitle("6. Root Polling, Calibration & Native Media"))
        diagnosticsText = caption("Waiting for charging telemetry...")
        sysfsStatusText = caption("Sysfs: idle")
        rootCard.addView(diagnosticsText)
        rootCard.addView(sysfsStatusText)

        rootCard.addView(switchRow("Use Root /sys/class/power_supply Polling", initialCfg.useRootSysfs) {
            updateCfg { copy(useRootSysfs = it) }
        })
        rootCard.addView(switchRow("Use Root Bluetooth dumpsys Fallback", initialCfg.useRootBtDumpsys) {
            updateCfg { copy(useRootBtDumpsys = it) }
        })
        rootCard.addView(switchRow("Sample Recent App RAM (MB) via Root ps", initialCfg.useRootMemoryStats) {
            updateCfg { copy(useRootMemoryStats = it) }
        })
        rootCard.addView(switchRow("Kernel reports µA (divide by 1000)", currentCal.currentDivisorToMa >= 500.0) { checked ->
            val prev = SmartNowBarRuntime.calibration.value
            SmartNowBarRuntime.saveCalibration(
                this,
                prev.copy(currentDivisorToMa = if (checked) 1000.0 else 1.0)
            )
        })
        rootCard.addView(switchRow("Invert current sign", currentCal.invertSign) { checked ->
            val prev = SmartNowBarRuntime.calibration.value
            SmartNowBarRuntime.saveCalibration(this, prev.copy(invertSign = checked))
        })

        val mediaKeyInput = EditText(this).apply {
            setText(initialCfg.nativeLockMediaKey)
            hint = "Check: settings list secure | grep -i media"
            setTextColor(Color.parseColor("#EEF2F7"))
            setHintTextColor(Color.parseColor("#6B778D"))
            inputType = InputType.TYPE_CLASS_TEXT
        }
        rootCard.addView(caption("Verified LineageOS lock-screen media key (optional):"))
        rootCard.addView(mediaKeyInput)
        rootCard.addView(button("Hide Native Lock-Screen Media") {
            val key = mediaKeyInput.text.toString().trim()
            updateCfg { copy(nativeLockMediaKey = key, hideNativeLockMedia = true) }
            lifecycleScope.launch {
                val res = RootAutoSetup.setNativeLockScreenMediaHidden(this@MainActivity, key, true)
                setupMessageText.text = res.fold(
                    onSuccess = { "Backed up & hid native lock-screen media ($key=0)." },
                    onFailure = { "Media toggle failed: ${it.message}" }
                )
            }
        })
        rootCard.addView(button("Restore Native Lock-Screen Media") {
            val key = mediaKeyInput.text.toString().trim()
            updateCfg { copy(nativeLockMediaKey = key, hideNativeLockMedia = false) }
            lifecycleScope.launch {
                val res = RootAutoSetup.setNativeLockScreenMediaHidden(this@MainActivity, key, false)
                setupMessageText.text = res.fold(
                    onSuccess = { "Restored original native lock-screen media ($key)." },
                    onFailure = { "Restore failed: ${it.message}" }
                )
            }
        })
        content.addView(rootCard)

        // --- Card 7: Live Event Log ---
        val logCard = card()
        logCard.addView(sectionTitle("7. Live Event Log"))
        eventLogText = caption("")
        logCard.addView(eventLogText)
        content.addView(logCard)

        lifecycleScope.launch {
            SmartNowBarRuntime.setRootGranted(RootShell.hasRoot())
        }
        observeRuntime()
    }

    override fun onResume() {
        super.onResume()
        refreshStatusLabels()
    }

    private fun openBlacklistDialog() {
        val apps = AppInfoCache.listLaunchableApps(this)
        if (apps.isEmpty()) {
            setupMessageText.text = "No launchable apps returned by PackageManager."
            return
        }
        val currentBlacklist = SmartNowBarRuntime.config.value.blacklistedPackages.toMutableSet()
        val labels = apps.map { it.label }.toTypedArray()
        val checked = BooleanArray(apps.size) { i -> apps[i].packageName in currentBlacklist }

        AlertDialog.Builder(this)
            .setTitle("Hide Apps from Smart Now Bar")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                val pkg = apps[which].packageName
                if (isChecked) currentBlacklist.add(pkg) else currentBlacklist.remove(pkg)
            }
            .setPositiveButton("Save") { _, _ ->
                updateCfg { copy(blacklistedPackages = currentBlacklist.toSet()) }
                blacklistSummaryText.text = blacklistLabel(currentBlacklist.size)
                SmartNowBarRuntime.logEvent("Updated blacklist (${currentBlacklist.size} apps hidden)")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }


    private fun openCustomGamesDialog() {
        val apps = AppInfoCache.listLaunchableApps(this)
        if (apps.isEmpty()) {
            setupMessageText.text = "No launchable apps returned by PackageManager."
            return
        }
        val selected = SmartNowBarRuntime.config.value.customGamePackages.toMutableSet()
        val labels = apps.map { it.label }.toTypedArray()
        val checked = BooleanArray(apps.size) { i -> apps[i].packageName in selected }

        AlertDialog.Builder(this)
            .setTitle("Custom Games (Hide Until Shade Opens)")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                val pkg = apps[which].packageName
                if (isChecked) selected.add(pkg) else selected.remove(pkg)
            }
            .setPositiveButton("Save") { _, _ ->
                updateCfg { copy(customGamePackages = selected.toSet()) }
                SmartNowBarRuntime.logEvent("Updated games list (${selected.size} custom)")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun blacklistLabel(count: Int): String =
        if (count == 0) "Filtered apps: none hidden" else "Filtered apps: $count hidden"

    private fun updateCfg(transform: NowBarConfig.() -> NowBarConfig) {
        val next = SmartNowBarRuntime.config.value.transform()
        SmartNowBarRuntime.saveConfig(this, next)
    }


    private fun handleGrantBluetoothClick() {
        val already = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.BLUETOOTH_CONNECT
        ) == PackageManager.PERMISSION_GRANTED
        if (already) {
            refreshStatusLabels()
            SmartNowBarRuntime.triggerBluetoothRefresh?.invoke()
            setupMessageText.text = "BLUETOOTH_CONNECT is already granted — refreshed Bluetooth readout."
            Toast.makeText(this, "Bluetooth already granted", Toast.LENGTH_SHORT).show()
            return
        }

        lifecycleScope.launch {
            val hasRoot = RootShell.hasRoot()
            SmartNowBarRuntime.setRootGranted(hasRoot)
            if (hasRoot) {
                val res = RootAutoSetup.grantRuntimePermission(packageName, Manifest.permission.BLUETOOTH_CONNECT)
                val nowGranted = ContextCompat.checkSelfPermission(
                    this@MainActivity,
                    Manifest.permission.BLUETOOTH_CONNECT
                ) == PackageManager.PERMISSION_GRANTED
                refreshStatusLabels()
                if (nowGranted) {
                    setupMessageText.text = "BLUETOOTH_CONNECT granted via root — refreshing earbuds..."
                    SmartNowBarRuntime.triggerBluetoothRefresh?.invoke()
                    Toast.makeText(this@MainActivity, "Bluetooth granted via root!", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                val flags = RootAutoSetup.inspectPermissionFlags(packageName, Manifest.permission.BLUETOOTH_CONNECT)
                setupMessageText.text = "Root grant result: ${res.exceptionOrNull()?.message ?: "did not apply"} | $flags"
            }
            runCatching {
                btPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
            }.onFailure { err ->
                setupMessageText.text = "Could not launch popup (${err.message}). Opening App Info..."
                openAppPermissionsSettings()
            }
        }
    }

    private fun openAppPermissionsSettings() {
        runCatching {
            val intent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null)
            )
            startActivity(intent)
        }.onFailure {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun refreshStatusLabels() {
        val btGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.BLUETOOTH_CONNECT
        ) == PackageManager.PERMISSION_GRANTED
        btStatusText.text = if (btGranted) "BLUETOOTH_CONNECT: Granted" else "BLUETOOTH_CONNECT: Missing"
    }

    private fun observeRuntime() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    SmartNowBarRuntime.rootGranted.collect { g ->
                        rootStatusText.text = when (g) {
                            true -> "Magisk Root (su): Granted"
                            false -> "Magisk Root (su): Denied / Unavailable"
                            null -> "Magisk Root (su): Checking..."
                        }
                    }
                }
                launch {
                    SmartNowBarRuntime.listenerConnected.collect { ok ->
                        listenerStatusText.text = if (ok) "Notification Listener: Connected" else "Notification Listener: Disconnected"
                    }
                }
                launch {
                    SmartNowBarRuntime.overlayConnected.collect { ok ->
                        overlayStatusText.text = if (ok) "Accessibility Overlay: Connected" else "Accessibility Overlay: Disconnected"
                    }
                }
                launch {
                    SmartNowBarRuntime.lastSysfsNote.collect { note ->
                        sysfsStatusText.text = "Sysfs: $note"
                    }
                }
                launch {
                    SmartNowBarRuntime.lastEventLog.collect { log ->
                        eventLogText.text = log
                    }
                }
                launch {
                    while (isActive) {
                        compactPreview.updateLiveTicks()
                        expandedPreview.updateLiveTicks()
                        delay(1_000L)
                    }
                }
                launch {
                    combine(
                        SmartNowBarRuntime.engine.state,
                        SmartNowBarRuntime.artwork,
                        SmartNowBarRuntime.config
                    ) { state, art, cfg -> Triple(state, art, cfg) }
                        .collect { (state, art, cfg) ->
                            compactPreview.render(state, art, cfg, showCountdownBar = false)
                            expandedPreview.render(state, art, cfg, showCountdownBar = false)
                            blacklistSummaryText.text = blacklistLabel(cfg.blacklistedPackages.size)
                            val ch = state.charging
                            diagnosticsText.text = if (ch == null) {
                                "Waiting for charging telemetry..."
                            } else {
                                String.format(
                                    Locale.US,
                                    "raw=%d | %.1f mA | %.3f V | %.2f W | %.1f°C | usb=%s | charging=%s",
                                    ch.rawCurrentNow,
                                    ch.currentMa,
                                    ch.voltageV,
                                    ch.watts,
                                    ch.tempC,
                                    ch.usbType ?: "n/a",
                                    ch.isCharging
                                )
                            }
                        }
                }
            }
        }
    }

    private fun card(glow: Boolean = false): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            setColor(Color.parseColor("#141923"))
            cornerRadius = dp(18).toFloat()
            setStroke(dp(1), Color.parseColor(if (glow) "#667FB7FF" else "#252F42"))
        }
        setPadding(dp(14), dp(12), dp(14), dp(12))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) }
    }

    private fun header(label: String, sp: Float): TextView = TextView(this).apply {
        text = label
        textSize = sp
        setTextColor(Color.parseColor("#F5F7FA"))
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(4), 0, dp(4))
    }

    private fun sectionTitle(label: String): TextView = TextView(this).apply {
        text = label
        textSize = 14f
        setTextColor(Color.parseColor("#7FB7FF"))
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, 0, 0, dp(6))
    }

    private fun caption(label: String): TextView = TextView(this).apply {
        text = label
        textSize = 12f
        setTextColor(Color.parseColor("#A0ACC0"))
        setPadding(0, dp(2), 0, dp(4))
    }

    private fun button(label: String, onClick: () -> Unit): MaterialButton = MaterialButton(this).apply {
        text = label
        isAllCaps = false
        setOnClickListener { onClick() }
    }

    private fun switchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit): MaterialSwitch =
        MaterialSwitch(this).apply {
            text = label
            isChecked = checked
            setTextColor(Color.parseColor("#E6ECF5"))
            setOnCheckedChangeListener { _, isChecked -> onChange(isChecked) }
        }

    private fun sliderRow(
        label: String,
        initial: Int,
        min: Int,
        max: Int,
        onChange: (Int) -> Unit
    ): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val valueTv = caption("$label: $initial")
        addView(valueTv)
        addView(SeekBar(this@MainActivity).apply {
            this.max = max - min
            progress = (initial - min).coerceIn(0, max - min)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    val v = p + min
                    valueTv.text = "$label: $v"
                    if (fromUser) onChange(v)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                override fun onStopTrackingTouch(sb: SeekBar?) = Unit
            })
        })
    }
}

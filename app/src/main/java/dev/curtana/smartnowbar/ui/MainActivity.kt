package dev.curtana.smartnowbar.ui

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import dev.curtana.smartnowbar.core.NowBarConfig
import dev.curtana.smartnowbar.core.SmartNowBarRuntime
import dev.curtana.smartnowbar.overlay.NowBarAccessibilityService
import dev.curtana.smartnowbar.root.RootAutoSetup
import dev.curtana.smartnowbar.root.RootShell
import dev.curtana.smartnowbar.service.NowBarNotificationService
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private val btPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refreshStatusLabels() }

    private lateinit var rootStatusText: TextView
    private lateinit var listenerStatusText: TextView
    private lateinit var overlayStatusText: TextView
    private lateinit var btStatusText: TextView
    private lateinit var sysfsStatusText: TextView
    private lateinit var setupMessageText: TextView
    private lateinit var diagnosticsText: TextView
    private lateinit var actionLogText: TextView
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

        content.addView(header("Smart Now Bar · Root APK (Curtana)", 20f))
        content.addView(caption("Unified status-bar capsule & lock-screen card over LineageOS 15 via TYPE_ACCESSIBILITY_OVERLAY + Magisk root. No LSPosed or SystemUI APK changes."))

        // --- Section 1: Status & Root Auto-Setup ---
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
                setupMessageText.text = when {
                    r1.isSuccess && r2.isSuccess -> "Enabled Notification Listener & Accessibility Overlay."
                    else -> "Listener=${r1.exceptionOrNull()?.message ?: "OK"} | Overlay=${r2.exceptionOrNull()?.message ?: "OK"}"
                }
            }
        })
        statusCard.addView(button("Grant Bluetooth Connect Permission") {
            btPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
        })
        statusCard.addView(button("Manual: Notification Access Settings") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        })
        statusCard.addView(button("Manual: Accessibility Settings") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        content.addView(statusCard)

        // --- Section 2: Live Unified Previews ---
        val previewCard = card()
        previewCard.addView(sectionTitle("2. Live Unified Preview"))
        previewCard.addView(caption("Compact capsule (left of curtana center cutout):"))
        compactPreview = SmartNowBarView(
            context = this,
            mode = SmartNowBarView.Mode.COMPACT_STATUS_BAR,
            engine = SmartNowBarRuntime.engine,
            onDismissAction = { act, name -> SmartNowBarRuntime.dispatchCardAction(act, name) }
        )
        previewCard.addView(compactPreview, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6); bottomMargin = dp(12) })

        previewCard.addView(caption("Expanded lock-screen card:"))
        expandedPreview = SmartNowBarView(
            context = this,
            mode = SmartNowBarView.Mode.EXPANDED_LOCK_SCREEN,
            engine = SmartNowBarRuntime.engine,
            onDismissAction = { act, name -> SmartNowBarRuntime.dispatchCardAction(act, name) }
        )
        previewCard.addView(expandedPreview, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        previewCard.addView(button("Restore Hidden Local Pills (BT / Charging)") {
            SmartNowBarRuntime.engine.clearHiddenLocalCards()
        })
        content.addView(previewCard)

        // --- Section 3: Layout & Appearance ---
        val styleCard = card()
        styleCard.addView(sectionTitle("3. Layout, Blur & Colors"))
        styleCard.addView(switchRow("Enable Overlay Master Switch", initialCfg.overlayEnabled) {
            updateCfg { copy(overlayEnabled = it) }
        })
        styleCard.addView(switchRow("Show Compact Bar Right of Clock", initialCfg.showCompactStatusBar) {
            updateCfg { copy(showCompactStatusBar = it) }
        })
        styleCard.addView(switchRow("Show Expanded Card on Lock Screen", initialCfg.showOnLockScreen) {
            updateCfg { copy(showOnLockScreen = it) }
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
        styleCard.addView(sliderRow("Compact Capsule Height (dp)", initialCfg.compactHeightDp, 20, 36) {
            updateCfg { copy(compactHeightDp = it) }
        })
        styleCard.addView(sliderRow("Lock-Screen Bottom Margin (dp)", initialCfg.expandedBottomMarginDp, 12, 160) {
            updateCfg { copy(expandedBottomMarginDp = it) }
        })
        styleCard.addView(sliderRow("Background Opacity (%)", initialCfg.bgAlphaPercent, 25, 100) {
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
            hint = "#141820"
            setTextColor(Color.parseColor("#EEF2F7"))
            setHintTextColor(Color.parseColor("#6B778D"))
            inputType = InputType.TYPE_CLASS_TEXT
        }
        styleCard.addView(caption("Accent Hex (e.g. #7FB7FF or #4ADE80):"))
        styleCard.addView(accentInput)
        styleCard.addView(caption("Background Hex (e.g. #141820 or #0A0D12):"))
        styleCard.addView(bgInput)
        styleCard.addView(button("Apply Colors") {
            val acc = accentInput.text.toString().trim().ifEmpty { "#7FB7FF" }
            val bg = bgInput.text.toString().trim().ifEmpty { "#141820" }
            updateCfg { copy(accentColorHex = acc, bgColorHex = bg) }
        })
        content.addView(styleCard)

        // --- Section 4: Root Telemetry & Native Media Key ---
        val rootCard = card()
        rootCard.addView(sectionTitle("4. Root Polling, Calibration & Native Media"))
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
        rootCard.addView(caption("Verified LineageOS lock-screen media key (optional, leave blank if unverified):"))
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
                    onSuccess = { "Restored original native lock-screen media setting ($key)." },
                    onFailure = { "Restore failed: ${it.message}" }
                )
            }
        })
        content.addView(rootCard)

        // --- Section 5: Action Log ---
        val logCard = card()
        logCard.addView(sectionTitle("5. X-Button Dispatch Log"))
        actionLogText = caption("")
        logCard.addView(actionLogText)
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

    private fun updateCfg(transform: NowBarConfig.() -> NowBarConfig) {
        val next = SmartNowBarRuntime.config.value.transform()
        SmartNowBarRuntime.saveConfig(this, next)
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
                    SmartNowBarRuntime.lastActionLog.collect { log ->
                        actionLogText.text = log
                    }
                }
                launch {
                    combine(
                        SmartNowBarRuntime.engine.state,
                        SmartNowBarRuntime.artwork,
                        SmartNowBarRuntime.config
                    ) { state, art, cfg -> Triple(state, art, cfg) }
                        .collect { (state, art, cfg) ->
                            compactPreview.render(state, art, cfg)
                            expandedPreview.render(state, art, cfg)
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

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            setColor(Color.parseColor("#141923"))
            cornerRadius = dp(18).toFloat()
            setStroke(dp(1), Color.parseColor("#252F42"))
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

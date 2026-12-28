package dev.curtana.smartnowbar.core

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import kotlin.math.abs

data class ChargingCalibration(
    val currentDivisorToMa: Double = 1000.0, // 1000.0 if kernel reports uA; 1.0 if mA
    val invertSign: Boolean = false
)

class ChargingMonitor(
    private val context: Context,
    private val onUpdate: (ChargingSnapshot) -> Unit
) {
    private val batteryManager = context.getSystemService(BatteryManager::class.java)
    private var calibration = ChargingCalibration()
    private var registered = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_BATTERY_CHANGED) {
                onUpdate(parseIntent(intent))
            }
        }
    }

    fun updateCalibration(newCalibration: ChargingCalibration) {
        calibration = newCalibration
    }

    fun start() {
        if (registered) return
        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        val sticky = context.registerReceiver(receiver, filter)
        registered = true
        sticky?.let { onUpdate(parseIntent(it)) }
    }

    fun stop() {
        if (!registered) return
        runCatching { context.unregisterReceiver(receiver) }
        registered = false
    }

    private fun parseIntent(intent: Intent): ChargingSnapshot {
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val percent = if (level >= 0) (level * 100) / scale else 0

        val voltageMv = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0)
        val voltageV = voltageMv / 1000.0
        val tempC = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0

        val rawCurrent = batteryManager?.getLongProperty(
            BatteryManager.BATTERY_PROPERTY_CURRENT_NOW
        ) ?: 0L

        val divisor = calibration.currentDivisorToMa.takeIf { it != 0.0 } ?: 1000.0
        val signedMa = (rawCurrent / divisor).let { if (calibration.invertSign) -it else it }
        val watts = voltageV * (abs(signedMa) / 1000.0)

        return ChargingSnapshot(
            isPlugged = plugged,
            isCharging = isCharging && plugged,
            percent = percent,
            voltageV = voltageV,
            currentMa = signedMa,
            rawCurrentNow = rawCurrent,
            watts = watts,
            tempC = tempC,
            usbType = null
        )
    }
}

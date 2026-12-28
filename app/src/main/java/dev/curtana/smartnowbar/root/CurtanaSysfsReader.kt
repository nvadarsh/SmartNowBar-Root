package dev.curtana.smartnowbar.root

import dev.curtana.smartnowbar.core.ChargingCalibration
import dev.curtana.smartnowbar.core.ChargingSnapshot
import kotlin.math.abs

data class SysfsChargingDetails(
    val snapshot: ChargingSnapshot,
    val chargerVoltageV: Double
)

object CurtanaSysfsReader {
    private const val READ_CMD =
        "echo status=$(cat /sys/class/power_supply/battery/status 2>/dev/null); " +
        "echo cap=$(cat /sys/class/power_supply/battery/capacity 2>/dev/null); " +
        "echo vbat=$(cat /sys/class/power_supply/battery/voltage_now 2>/dev/null); " +
        "echo ibat=$(cat /sys/class/power_supply/battery/current_now 2>/dev/null); " +
        "echo temp=$(cat /sys/class/power_supply/battery/temp 2>/dev/null); " +
        "echo \"usb_type=$(cat /sys/class/power_supply/usb/real_type 2>/dev/null || cat /sys/class/power_supply/usb/type 2>/dev/null)\"; " +
        "echo usb_v=$(cat /sys/class/power_supply/usb/voltage_now 2>/dev/null)"

    suspend fun read(calibration: ChargingCalibration): Result<SysfsChargingDetails> =
        RootShell.exec(READ_CMD).map { raw ->
            val map = raw.lineSequence()
                .mapNotNull { line ->
                    val idx = line.indexOf('=')
                    if (idx <= 0) null else line.substring(0, idx) to line.substring(idx + 1).trim()
                }
                .toMap()

            val status = map["status"].orEmpty()
            val isCharging = status.equals("Charging", ignoreCase = true) ||
                status.equals("Full", ignoreCase = true)
            val isPlugged = isCharging || status.equals("Not charging", ignoreCase = true)

            val percent = map["cap"]?.toIntOrNull()?.coerceIn(0, 100) ?: 0

            val rawVbat = map["vbat"]?.toLongOrNull() ?: 0L
            val voltageV = when {
                rawVbat > 100_000L -> rawVbat / 1_000_000.0 // uV -> V
                rawVbat > 100L -> rawVbat / 1_000.0         // mV -> V
                else -> 0.0
            }

            val rawUsbV = map["usb_v"]?.toLongOrNull() ?: 0L
            val usbV = when {
                rawUsbV > 100_000L -> rawUsbV / 1_000_000.0
                rawUsbV > 100L -> rawUsbV / 1_000.0
                else -> 0.0
            }

            val rawCurrent = map["ibat"]?.toLongOrNull() ?: 0L
            val divisor = calibration.currentDivisorToMa.takeIf { it != 0.0 } ?: 1000.0
            val signedMa = (rawCurrent / divisor).let { if (calibration.invertSign) -it else it }
            val watts = voltageV * (abs(signedMa) / 1000.0)
            val tempC = (map["temp"]?.toDoubleOrNull() ?: 0.0) / 10.0
            val usbType = map["usb_type"]?.takeIf { it.isNotBlank() && !it.equals("Unknown", ignoreCase = true) }

            SysfsChargingDetails(
                snapshot = ChargingSnapshot(
                    isPlugged = isPlugged,
                    isCharging = isCharging,
                    percent = percent,
                    voltageV = voltageV,
                    currentMa = signedMa,
                    rawCurrentNow = rawCurrent,
                    watts = watts,
                    tempC = tempC,
                    usbType = usbType
                ),
                chargerVoltageV = usbV
            )
        }
}

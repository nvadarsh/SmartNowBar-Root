package dev.curtana.smartnowbar.root

import dev.curtana.smartnowbar.core.BluetoothSnapshot

/**
 * Queries Android 15 `dumpsys bluetooth_manager` via the persistent root shell so
 * already-connected audio devices (name, MAC, HFP battery, TWS L/R/Case metadata)
 * show up immediately even before a new connect broadcast fires.
 */
object BluetoothDumpsysParser {
    private val macRegex = Regex("""([0-9A-Fa-f]{2}(?::[0-9A-Fa-f]{2}){5})""")
    private val activeDevRegex = Regex("""(?i)mActiveDevice:\s*([0-9A-Fa-f]{2}(?::[0-9A-Fa-f]{2}){5})""")
    private val batteryRegex = Regex("""(?i)(?:mBatteryLevel|battery\s*level|batteryLevel)[^0-9]{0,12}([0-9]{1,3})""")
    private val leftRegex = Regex("""(?i)untethered[_ ]left[_ ]battery[^0-9]{0,8}([0-9]{1,3})""")
    private val rightRegex = Regex("""(?i)untethered[_ ]right[_ ]battery[^0-9]{0,8}([0-9]{1,3})""")
    private val caseRegex = Regex("""(?i)untethered[_ ]case[_ ]battery[^0-9]{0,8}([0-9]{1,3})""")
    private val aliasOrNameRegex = Regex("""(?i)(?:alias|name)[=:\s]+["']?([^"\n,()\[\]]{2,42})""")
    private val bondedLineRegex = Regex("""(?i)([0-9A-Fa-f]{2}(?::[0-9A-Fa-f]{2}){5})\s+[^\n]*?([A-Za-z0-9][A-Za-z0-9 ._-]{1,38})""")

    suspend fun queryConnectedHint(fallbackName: String?, fallbackAddress: String?): BluetoothSnapshot? {
        val output = RootShell.exec(
            "dumpsys bluetooth_manager | grep -iE 'enabled:|mActiveDevice:|Connected devices:|state=Connected|State: Connected|mBatteryLevel|battery\\s*level|untethered|Bonded devices:' -A 3 | head -n 180",
            timeoutMs = 2_500L
        ).getOrNull() ?: return null
        if (output.isBlank()) return null

        // Bail cleanly if Bluetooth adapter is OFF
        if (Regex("""(?im)^\s*enabled:\s*false\b""").containsMatchIn(output)) {
            return null
        }

        val activeMac = fallbackAddress?.takeIf { it.isNotBlank() }
            ?: activeDevRegex.findAll(output).map { it.groupValues[1] }.firstOrNull { !it.equals("00:00:00:00:00:00", true) }
            ?: run {
                // Fall back to a line near Connected devices / state=Connected
                val lines = output.lines()
                lines.firstOrNull {
                    (it.contains("Connected", true) && !it.contains("Disconnected", true)) && macRegex.containsMatchIn(it)
                }?.let { macRegex.find(it)?.groupValues?.getOrNull(1) }
            }

        if (activeMac == null) {
            return null
        }

        // Narrow window around the active MAC if possible so battery/name match the right device.
        val blockOut = RootShell.exec(
            "dumpsys bluetooth_manager | grep -i -C 6 '$activeMac' | head -n 120",
            timeoutMs = 2_000L
        ).getOrNull().orEmpty()
        val scopeText = if (blockOut.isNotBlank()) "$blockOut\n$output" else output

        val level = batteryRegex.findAll(scopeText)
            .mapNotNull { it.groupValues[1].toIntOrNull() }
            .firstOrNull { it in 0..100 }
        val left = leftRegex.find(scopeText)?.groupValues?.getOrNull(1)?.toIntOrNull()?.takeIf { it in 0..100 }
        val right = rightRegex.find(scopeText)?.groupValues?.getOrNull(1)?.toIntOrNull()?.takeIf { it in 0..100 }
        val casePct = caseRegex.find(scopeText)?.groupValues?.getOrNull(1)?.toIntOrNull()?.takeIf { it in 0..100 }

        val resolvedName = fallbackName?.takeIf { it.isNotBlank() }
            ?: findNameNearMac(scopeText, activeMac)
            ?: "Bluetooth Audio"

        return BluetoothSnapshot(
            deviceName = resolvedName,
            address = activeMac,
            batteryPercent = level,
            leftPercent = left,
            rightPercent = right,
            casePercent = casePct
        )
    }

    private fun findNameNearMac(text: String, mac: String): String? {
        val lines = text.lines()
        for (i in lines.indices) {
            if (lines[i].contains(mac, ignoreCase = true)) {
                val window = lines.subList(maxOf(0, i - 1), minOf(lines.size, i + 3)).joinToString("\n")
                aliasOrNameRegex.find(window)?.groupValues?.getOrNull(1)?.trim()
                    ?.takeIf { it.isNotBlank() && !it.equals("null", true) }
                    ?.let { return it }
                // Match pattern like: AA:BB:CC:DD:EE:FF [BR/EDR] Device Name
                val bracketMatch = Regex("""(?i)${Regex.escape(mac)}\s*(?:\[[^\]]+\]\s*)+([A-Za-z0-9][^\n]{1,36})""").find(lines[i])
                bracketMatch?.groupValues?.getOrNull(1)?.trim()
                    ?.takeIf { it.isNotBlank() && !it.equals("null", true) && !it.contains("=") }
                    ?.let { return it }
                bondedLineRegex.find(lines[i])?.groupValues?.getOrNull(2)?.trim()
                    ?.takeIf { it.isNotBlank() && !it.contains("state", true) && !it.contains("addr", true) && !it.equals("BR/EDR", true) }
                    ?.let { return it }
            }
        }
        return null
    }
}

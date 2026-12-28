package dev.curtana.smartnowbar.root

import dev.curtana.smartnowbar.core.BluetoothSnapshot

/**
 * Heuristic fallback parser for `dumpsys bluetooth_manager`.
 * Output layout varies across Android 15 QPR releases, so callers should treat
 * missing fields as null rather than fabricating percentages.
 */
object BluetoothDumpsysParser {
    private val batteryRegex = Regex("""(?i)battery\s*level[^0-9]{0,12}([0-9]{1,3})""")
    private val leftRegex = Regex("""(?i)untethered[_ ]left[_ ]battery[^0-9]{0,8}([0-9]{1,3})""")
    private val rightRegex = Regex("""(?i)untethered[_ ]right[_ ]battery[^0-9]{0,8}([0-9]{1,3})""")
    private val caseRegex = Regex("""(?i)untethered[_ ]case[_ ]battery[^0-9]{0,8}([0-9]{1,3})""")
    private val macRegex = Regex("""([0-9A-Fa-f]{2}(?::[0-9A-Fa-f]{2}){5})""")
    private val nameRegex = Regex("""(?i)(?:name|alias)[=:\s]+([^\n,()]{2,40})""")

    suspend fun queryConnectedHint(fallbackName: String?, fallbackAddress: String?): BluetoothSnapshot? {
        val output = RootShell.exec(
            "dumpsys bluetooth_manager | grep -iE 'battery|ActiveDevice|untethered|State: Connected' | head -n 80"
        ).getOrNull() ?: return null
        if (output.isBlank()) return null

        val level = batteryRegex.find(output)?.groupValues?.getOrNull(1)?.toIntOrNull()?.takeIf { it in 0..100 }
        val left = leftRegex.find(output)?.groupValues?.getOrNull(1)?.toIntOrNull()?.takeIf { it in 0..100 }
        val right = rightRegex.find(output)?.groupValues?.getOrNull(1)?.toIntOrNull()?.takeIf { it in 0..100 }
        val casePct = caseRegex.find(output)?.groupValues?.getOrNull(1)?.toIntOrNull()?.takeIf { it in 0..100 }

        val addr = fallbackAddress ?: macRegex.find(output)?.groupValues?.getOrNull(1) ?: return null
        val name = fallbackName
            ?: nameRegex.find(output)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }
            ?: "Bluetooth Audio"

        if (level == null && left == null && right == null && fallbackAddress == null) return null

        return BluetoothSnapshot(
            deviceName = name,
            address = addr,
            batteryPercent = level,
            leftPercent = left,
            rightPercent = right,
            casePercent = casePct
        )
    }
}

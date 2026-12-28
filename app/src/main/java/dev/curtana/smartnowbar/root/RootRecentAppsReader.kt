package dev.curtana.smartnowbar.root

/**
 * Lightweight root helpers for:
 *  - Seeding recent app package names from Android's ActivityTaskManager recents stack.
 *  - Sampling RSS RAM usage (MB) per package via `ps` (much lighter than dumpsys meminfo).
 */
object RootRecentAppsReader {
    private val pkgRegex = Regex("""([a-zA-Z][a-zA-Z0-9_]*(?:\.[a-zA-Z0-9_]+)+)""")
    private val psLineRegex = Regex("""^\s*([0-9]+)\s+(\S+)""")

    suspend fun queryRecentTaskPackages(maxItems: Int = 15): List<String> {
        val output = RootShell.exec(
            "dumpsys activity recents | grep -E 'A=[0-9]+:|realActivity=|Task[{]' | head -n 60"
        ).getOrNull() ?: return emptyList()

        val result = LinkedHashSet<String>()
        output.lineSequence().forEach { line ->
            // Prefer explicit A=uid:packageName or component packageName/Activity
            val compMatch = Regex("""(?:A=[0-9]+:|realActivity=)([a-zA-Z][a-zA-Z0-9_]*(?:\.[a-zA-Z0-9_]+)+)""").find(line)
            val pkg = compMatch?.groupValues?.getOrNull(1)
                ?: pkgRegex.find(line)?.groupValues?.getOrNull(1)
            if (pkg != null && pkg.contains('.')) {
                result.add(pkg)
                if (result.size >= maxItems) return result.toList()
            }
        }
        return result.toList()
    }

    suspend fun queryMemoryMbByPackage(targetPackages: Set<String>): Map<String, Int> {
        if (targetPackages.isEmpty()) return emptyMap()
        val output = RootShell.exec(
            "ps -A -o RSS,NAME 2>/dev/null"
        ).getOrNull() ?: return emptyMap()

        val totalsKb = HashMap<String, Long>()
        output.lineSequence().drop(1).forEach { line ->
            val m = psLineRegex.find(line) ?: return@forEach
            val rssKb = m.groupValues[1].toLongOrNull() ?: return@forEach
            val procName = m.groupValues[2]
            val basePkg = procName.substringBefore(':')
            if (basePkg in targetPackages) {
                totalsKb[basePkg] = (totalsKb[basePkg] ?: 0L) + rssKb
            }
        }
        return totalsKb.mapValues { (_, kb) -> (kb / 1024L).toInt().coerceAtLeast(1) }
    }
}

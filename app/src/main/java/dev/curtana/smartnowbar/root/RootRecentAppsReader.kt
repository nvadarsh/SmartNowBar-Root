package dev.curtana.smartnowbar.root

/**
 * Root helpers strictly for apps actually alive in Android Recents:
 *  - queryActiveRecentPackages: parses `dumpsys activity recents` so closed/swiped-away apps vanish.
 *  - queryMemoryMbByPackage: lightweight RSS RAM readout via `ps`.
 *  - forceStopApp: closes a recent app when tapping its small X badge.
 */
object RootRecentAppsReader {
    private val psLineRegex = Regex("""^\s*([0-9]+)\s+(\S+)""")
    private val safePkgRegex = Regex("""^[a-zA-Z][a-zA-Z0-9_]*(?:\.[a-zA-Z0-9_]+)+$""")
    private val recentTaskLineRegex = Regex("""(?:A|baseActivity|realActivity|affinity)=\S*?([a-zA-Z][a-zA-Z0-9_]*(?:\.[a-zA-Z0-9_]+)+)(?:/|\s|$)""")

    private val protectedPackages = setOf(
        "android",
        "com.android.systemui",
        "com.android.settings"
    )

    suspend fun forceStopApp(packageName: String, selfPackage: String): Result<Unit> {
        if (!safePkgRegex.matches(packageName)) {
            return Result.failure(IllegalArgumentException("Invalid package name"))
        }
        if (packageName == selfPackage || packageName in protectedPackages) {
            return Result.failure(IllegalArgumentException("Refusing to stop system or self package"))
        }
        return RootShell.exec("am force-stop '$packageName'", timeoutMs = 2_500L).map { }
    }

    suspend fun queryActiveRecentPackages(): Set<String> {
        val output = RootShell.exec("dumpsys activity recents 2>/dev/null | head -n 260", timeoutMs = 2_500L)
            .getOrNull()
            ?: return emptySet()

        val result = LinkedHashSet<String>()
        output.lineSequence().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.startsWith("* Recent #") || trimmed.startsWith("affinity=") ||
                trimmed.contains("baseActivity=") || trimmed.contains("realActivity=") ||
                trimmed.contains(" A=")
            ) {
                recentTaskLineRegex.findAll(trimmed).forEach { m ->
                    val pkg = m.groupValues[1]
                    if (safePkgRegex.matches(pkg)) {
                        result.add(pkg)
                    }
                }
            }
        }
        return result
    }

    suspend fun queryMemoryMbByPackage(targetPackages: Set<String>): Map<String, Int> {
        if (targetPackages.isEmpty()) return emptyMap()
        val output = RootShell.exec("ps -A -o RSS,NAME 2>/dev/null").getOrNull() ?: return emptyMap()

        val totalsKb = HashMap<String, Long>()
        output.lineSequence().drop(1).forEach { line ->
            val m = psLineRegex.find(line) ?: return@forEach
            val rssKb = m.groupValues[1].toLongOrNull() ?: return@forEach
            val basePkg = m.groupValues[2].substringBefore(':')
            if (basePkg in targetPackages) {
                totalsKb[basePkg] = (totalsKb[basePkg] ?: 0L) + rssKb
            }
        }
        return totalsKb.mapValues { (_, kb) -> (kb / 1024L).toInt().coerceAtLeast(1) }
    }
}

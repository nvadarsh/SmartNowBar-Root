package dev.curtana.smartnowbar.core

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.drawable.Drawable
import android.util.LruCache
import java.util.concurrent.ConcurrentHashMap

data class InstalledAppItem(
    val packageName: String,
    val label: String
)

object AppInfoCache {
    private val iconCache = LruCache<String, Drawable>(64)
    private val labelCache = ConcurrentHashMap<String, String>()
    private val launchableCache = ConcurrentHashMap<String, Boolean>()
    private val gameCache = ConcurrentHashMap<String, Boolean>()

    private val knownGamePackages = setOf(
        "com.pubg.imobile",
        "com.tencent.ig",
        "com.pubg.krmobile",
        "com.rekoo.pubgm",
        "com.dts.freefireth",
        "com.dts.freefiremax",
        "com.mojang.minecraftpe",
        "com.activision.callofduty.shooter",
        "com.mobile.legends",
        "com.supercell.clashofclans",
        "com.supercell.clashroyale",
        "com.supercell.brawlstars",
        "com.miHoYo.GenshinImpact",
        "com.HoYoverse.hkrpgoversea",
        "com.riotgames.league.wildrift",
        "com.ea.gp.fifamobile",
        "com.gameloft.android.ANMP.GloftA9HM",
        "com.miniclip.carrom",
        "com.innersloth.spacemafia"
    )

    @Volatile
    private var cachedLauncherPackages: Set<String>? = null

    fun isRealLaunchableApp(context: Context, packageName: String): Boolean {
        if (packageName.isBlank()) return false
        launchableCache[packageName]?.let { return it }
        val ok = runCatching {
            val pm = context.packageManager
            val hasLaunch = pm.getLaunchIntentForPackage(packageName) != null
            val hasIcon = pm.getApplicationIcon(packageName) != null
            hasLaunch && hasIcon
        }.getOrDefault(false)
        launchableCache[packageName] = ok
        return ok
    }

    @Suppress("DEPRECATION")
    fun isGameApp(context: Context, packageName: String, customGames: Set<String>): Boolean {
        if (packageName.isBlank()) return false
        if (packageName in customGames) return true
        if (packageName in knownGamePackages) return true
        gameCache[packageName]?.let { return it }
        val isGame = runCatching {
            val info = context.packageManager.getApplicationInfo(packageName, 0)
            info.category == ApplicationInfo.CATEGORY_GAME ||
                (info.flags and ApplicationInfo.FLAG_IS_GAME) != 0
        }.getOrDefault(false)
        gameCache[packageName] = isGame
        return isGame
    }

    fun getIcon(context: Context, packageName: String): Drawable? {
        iconCache.get(packageName)?.let { return it }
        val loaded = runCatching {
            context.packageManager.getApplicationIcon(packageName)
        }.getOrNull() ?: return null
        iconCache.put(packageName, loaded)
        return loaded
    }

    fun getLabel(context: Context, packageName: String): String {
        labelCache[packageName]?.let { return it }
        val label = runCatching {
            val pm = context.packageManager
            val info = pm.getApplicationInfo(packageName, 0)
            pm.getApplicationLabel(info).toString().trim()
        }.getOrNull()?.takeIf { it.isNotEmpty() }
            ?: packageName.substringAfterLast('.').replaceFirstChar { it.uppercase() }
        labelCache[packageName] = label
        return label
    }

    fun launchApp(context: Context, packageName: String): Boolean = runCatching {
        val intent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        context.startActivity(intent)
        true
    }.getOrDefault(false)

    fun isHomeLauncher(context: Context, packageName: String): Boolean {
        val cached = cachedLauncherPackages ?: runCatching {
            val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            context.packageManager.queryIntentActivities(homeIntent, 0)
                .mapNotNull { it.activityInfo?.packageName }
                .toSet()
        }.getOrDefault(emptySet()).also { cachedLauncherPackages = it }
        return packageName in cached
    }

    fun shouldIgnoreForRecents(context: Context, packageName: String): Boolean {
        if (packageName.isBlank()) return true
        if (packageName == context.packageName) return true
        if (packageName == "android" || packageName == "com.android.systemui") return true
        if (packageName.contains("inputmethod", ignoreCase = true) || packageName.contains("gboard", ignoreCase = true)) {
            return true
        }
        if (packageName == "com.android.permissioncontroller" || packageName == "com.google.android.permissioncontroller") {
            return true
        }
        if (packageName.startsWith("com.google.android.packageinstaller") || packageName == "com.android.packageinstaller") {
            return true
        }
        if (isHomeLauncher(context, packageName)) return true
        return !isRealLaunchableApp(context, packageName)
    }

    fun listLaunchableApps(context: Context): List<InstalledAppItem> = runCatching {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        pm.queryIntentActivities(intent, 0)
            .mapNotNull { ri ->
                val pkg = ri.activityInfo?.packageName ?: return@mapNotNull null
                if (pkg == context.packageName) return@mapNotNull null
                val label = ri.loadLabel(pm).toString().trim().ifEmpty { pkg }
                InstalledAppItem(pkg, label)
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
    }.getOrDefault(emptyList())
}
